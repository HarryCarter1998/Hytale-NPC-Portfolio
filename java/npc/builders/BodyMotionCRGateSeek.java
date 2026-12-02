package npc.builders;

import java.util.UUID;
import java.util.logging.Level;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.movement.BodyMotionFind;
import com.hypixel.hytale.server.npc.corecomponents.movement.builders.BuilderBodyMotionFind;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.movement.Steering;
import com.hypixel.hytale.server.npc.movement.controllers.MotionController;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;

import npc.CaravanCargo;
import npc.ClanUnit;
import npc.UnitTravelOrder;
import service.PluginContext;
import service.RealmInstance;
import service.RealmPerfStats;
import service.BuildingService;
import service.ClanService;
import service.GateDoorService;
import service.NodeService;
import config.ContestedRealmsConfig;
import model.Clan;
import util.layout.NodeFootprintUtil;
import util.pathfinding.ClanUnitGatePathFilter;

public final class BodyMotionCRGateSeek extends BodyMotionFind {
    private static final com.hypixel.hytale.logger.HytaleLogger LOG =
            com.hypixel.hytale.logger.HytaleLogger.forEnclosingClass();
    /** One sampled failure line per order kind per this interval. */
    private static final long FAILURE_SAMPLE_MS = 60_000L;

    /** Cached once per activation; clan never changes for a given NPC. */
    @Nullable
    private UUID ownerClanId;
    /** Realm cost counters for marching units; null outside a realm or before plugin start. */
    @Nullable
    private RealmPerfStats perf;
    /** The search in progress: its order kind, A* time so far, and whether it ended without a path. */
    private String searchLabel = "none";
    private long searchNs;
    private boolean searchFailed;
    /** Back-to-back failed searches toward roughly the same goal, and the backoff they earned. */
    private int consecutiveFailures;
    private long backoffUntilMs;
    private final org.joml.Vector3d backoffGoal = new org.joml.Vector3d();
    /** Where the failed searches started, and where the search in progress started. */
    private final org.joml.Vector3d backoffFrom = new org.joml.Vector3d();
    private final org.joml.Vector3d searchFrom = new org.joml.Vector3d();
    private boolean refusedStart;

    /** Failures tolerated before backing off; the engine's own 3-5 s throttle covers these. */
    static final int BACKOFF_AFTER_FAILURES = 3;
    static final long BACKOFF_BASE_MS = 2_000L;
    static final long BACKOFF_MAX_MS = 60_000L;
    /** A goal that moved this far is a new problem: forget the backoff. */
    static final double BACKOFF_GOAL_MOVE = 8.0;
    /** So is a search starting this far from where the failed ones did (a recovery hop, a walk). */
    static final double BACKOFF_START_MOVE = 4.0;

    public BodyMotionCRGateSeek(@Nonnull BuilderBodyMotionFind builder,
                                       @Nonnull BuilderSupport support) {
        super(builder, support);
    }

    @Override
    public void activate(@Nonnull Ref<EntityStore> ref,
                         @Nonnull ExecutionSupport executionSupport,
                         @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        super.activate(ref, executionSupport, componentAccessor);
        ownerClanId = resolveOwnerClanId(ref, componentAccessor);
        RealmInstance realm = resolveRealm(componentAccessor);
        perf = realm != null ? realm.getPerf() : null;
        // An NPC unit's backoff survives re-activation: every recall re-sent toward the same
        // unreachable goal from the same spot used to buy a fresh run of full searches. A moved
        // goal or start resets it (backingOff / recordOutcome). A player's new order searches at
        // once, since the player may just have cleared the way.
        if (!npcControlled(realm, ownerClanId)) {
            consecutiveFailures = 0;
            backoffUntilMs = 0L;
        }
    }

    /** False for a player clan, and for a unit with no clan or outside a realm. */
    private static boolean npcControlled(@Nullable RealmInstance realm, @Nullable UUID clanId) {
        if (realm == null || clanId == null) return false;
        return ClanService.getClanById(realm, clanId).map(Clan::isNpcControlled).orElse(false);
    }

    @Override
    public boolean computeSteering(@Nonnull Ref<EntityStore> ref,
                                   @Nonnull ExecutionSupport executionSupport,
                                   @Nullable InfoProvider infoProvider,
                                   double dt,
                                   @Nonnull Steering desiredSteering,
                                   @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        RealmPerfStats stats = perf;
        if (stats == null) {
            return super.computeSteering(ref, executionSupport, infoProvider, dt, desiredSteering, componentAccessor);
        }
        long started = System.nanoTime();
        try {
            return super.computeSteering(ref, executionSupport, infoProvider, dt, desiredSteering, componentAccessor);
        } finally {
            stats.recordPhase("orderSeek", System.nanoTime() - started);
        }
    }

    /**
     * Closer than this to its target (horizontally), a walker is on its spot: it neither turns to
     * face the point nor steers at it. The heading towards a point a few hundredths of a block
     * away flips with every jostle, and a siege crowd pressed round its stands at the wall spun
     * several full turns a second while the pathfinder was throttled.
     */
    static final double ON_SPOT = 0.45;

    /**
     * A siege stand never "arrives" (the siege system holds the order), so a walker is on its
     * spot within {@link #ON_SPOT}. Any other order must still reach its own arrival radius
     * (a Unit Selector point is 0.12), so it only counts as on its spot once inside that radius.
     */
    private boolean onSpot(@Nonnull Ref<EntityStore> ref, @Nonnull ComponentAccessor<EntityStore> componentAccessor,
                           @Nonnull org.joml.Vector3d position) {
        var target = getLastTargetPosition();
        if (target == null) return false;
        UnitTravelOrder order = componentAccessor.getComponent(ref, UnitTravelOrder.getComponentType());
        double spot = order == null ? 0.0 : order.getAction() == UnitTravelOrder.Action.SIEGE_SEEK
                ? ON_SPOT : Math.min(ON_SPOT, order.getArrivalRadius());
        return Math.abs(target.y - position.y) <= util.combat.ElevateAwarePathing.VERTICAL_TOLERANCE
                && Math.hypot(target.x - position.x, target.z - position.z) < spot;
    }

    @Override
    protected boolean computeSteering(@Nonnull Ref<EntityStore> ref, @Nonnull ExecutionSupport executionSupport,
                                      @Nonnull org.joml.Vector3d position, @Nonnull Steering desiredSteering,
                                      @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        if (onSpot(ref, componentAccessor, position)) {
            desiredSteering.clear();
            return true;
        }
        return super.computeSteering(ref, executionSupport, position, desiredSteering, componentAccessor);
    }

    @Override
    protected void lookAtTarget(@Nonnull Ref<EntityStore> ref, @Nonnull Steering steering,
                                @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        var transform = componentAccessor.getComponent(ref,
                com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType());
        if (transform != null && onSpot(ref, componentAccessor, transform.getPosition())) return;
        super.lookAtTarget(ref, steering, componentAccessor);
    }

    /** The per-tick A* step budget; split out of {@code orderSeek} to separate search from following. */
    @Override
    protected boolean continuePathFinder(@Nonnull Ref<EntityStore> ref,
                                         @Nonnull MotionController activeMotionController,
                                         @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        RealmPerfStats stats = perf;
        if (stats == null) {
            return super.continuePathFinder(ref, activeMotionController, componentAccessor);
        }
        long started = System.nanoTime();
        boolean computing = super.continuePathFinder(ref, activeMotionController, componentAccessor);
        long elapsed = System.nanoTime() - started;
        stats.recordPhase("orderSeekAStar", elapsed);
        searchNs += elapsed;
        if (!computing) finishSearch(stats, ref, componentAccessor);
        return computing;
    }

    /** One line per order kind and outcome: n = searches, avg = A* time per whole search. */
    private void finishSearch(@Nonnull RealmPerfStats stats, @Nonnull Ref<EntityStore> ref,
                              @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        stats.recordPhase((searchFailed ? "orderSearchFail:" : "orderSearchOk:") + searchLabel, searchNs);
        recordOutcome(searchFailed, System.currentTimeMillis());
        if (searchFailed && stats.allowSample("orderSearchFail:" + searchLabel, FAILURE_SAMPLE_MS)) {
            logFailure(ref, componentAccessor);
        }
        searchNs = 0L;
        searchFailed = false;
    }

    @Override
    public void onNoPathFound(MotionController motionController) {
        super.onNoPathFound(motionController);
        if (refusedStart) {
            refusedStart = false;
            return;
        }
        searchFailed = true;
        RealmPerfStats stats = perf;
        if (stats != null) stats.countEvent("orderNoPath");
    }

    @Override
    public void onBlockedPath() {
        super.onBlockedPath();
        RealmPerfStats stats = perf;
        if (stats != null) stats.countEvent("orderBlockedPath");
    }

    @Override
    public void deactivate(@Nonnull Ref<EntityStore> ref,
                           @Nonnull ExecutionSupport executionSupport,
                           @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        probeMoveData.setBlockCollisionFilter(null);
        super.deactivate(ref, executionSupport, componentAccessor);
    }

    /**
     * Called immediately before aStar.initComputePath — the last safe moment to install
     * the filter before A* begins probing moves with probeMoveData.
     */
    @Override
    protected boolean startPathFinder(@Nonnull Ref<EntityStore> ref,
                                      @Nonnull org.joml.Vector3d position,
                                      @Nonnull ExecutionSupport executionSupport,
                                      @Nonnull MotionController activeMotionController,
                                      @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        long nowMs = System.currentTimeMillis();
        searchFrom.set(position);
        if (backingOff(getLastTargetPosition(), position, nowMs)) {
            // A unit that keeps failing to get anywhere (wedged in water, boxed in) waits out its
            // backoff instead of re-running a full search every few seconds.
            refusedStart = true;
            if (perf != null) perf.countEvent("orderSearchBackoff");
            return false;
        }
        RealmPerfStats stats = perf;
        long started = System.nanoTime();
        installGateFilter(ref, componentAccessor, position);
        aStar.setTotalNodesLimit(nodeBudget(position, getLastTargetPosition()));
        boolean computing = super.startPathFinder(ref, position, executionSupport, activeMotionController, componentAccessor);
        if (stats != null) {
            long elapsed = System.nanoTime() - started;
            stats.recordPhase("orderSeekPathStart", elapsed);
            searchNs = elapsed;
            searchFailed = !computing;
            if (!computing) finishSearch(stats, ref, componentAccessor);
        }
        return computing;
    }

    private void installGateFilter(@Nonnull Ref<EntityStore> ref,
                                   @Nonnull ComponentAccessor<EntityStore> componentAccessor,
                                   @Nonnull org.joml.Vector3d position) {
        PluginContext ctx = PluginContext.get();
        if (ctx == null) {
            return;
        }
        if (ownerClanId == null) {
            ownerClanId = resolveOwnerClanId(ref, componentAccessor);
        }
        if (ownerClanId == null) {
            return;
        }
        UnitTravelOrder order = componentAccessor.getComponent(ref, UnitTravelOrder.getComponentType());
        searchLabel = (componentAccessor.getComponent(ref, CaravanCargo.getComponentType()) != null ? "caravan." : "unit.")
                + (order != null && order.getAction() != null ? order.getAction().name() : "none");
        EntityStore entityStore = componentAccessor.getExternalData();
        RealmInstance realm = entityStore != null ? ctx.getGameState().realmForWorld(entityStore.getWorld()) : null;
        if (realm != null && entityStore != null) {
            var bounds=componentAccessor.getComponent(ref,com.hypixel.hytale.server.core.modules.entity.component.BoundingBox.getComponentType());
            // A caravan's live box is its big cull box (D21); it fits through gates with its own small box.
            var box=npc.CaravanBody.solidBox(componentAccessor.getComponent(ref, CaravanCargo.getComponentType()),
                    bounds!=null?bounds.getBoundingBox():null);
            ctx.getGameState().getFortificationDoors().anticipate(entityStore.getWorld(),realm,ownerClanId,position,getLastTargetPosition(),
                    box!=null?Math.max(box.max.x-box.min.x,box.max.z-box.min.z):.7,box!=null?box.max.y-box.min.y:2.8);
        }
        probeMoveData.setBlockCollisionFilter(
                realm != null
                        ? ClanUnitGatePathFilter.forClan(ctx.getGameState(), realm, ownerClanId, order, position)
                        : null);
    }

    /** The same goal from about the same start as the last failed search. */
    private boolean sameProblem(@Nonnull org.joml.Vector3d goal, @Nonnull org.joml.Vector3d from) {
        return sameProblem(goal, from, backoffGoal, backoffFrom);
    }

    static boolean sameProblem(@Nonnull org.joml.Vector3d goal, @Nonnull org.joml.Vector3d from,
                               @Nonnull org.joml.Vector3d failedGoal, @Nonnull org.joml.Vector3d failedFrom) {
        return Math.hypot(goal.x - failedGoal.x, goal.z - failedGoal.z) < BACKOFF_GOAL_MOVE
                && Math.hypot(from.x - failedFrom.x, from.z - failedFrom.z) < BACKOFF_START_MOVE;
    }

    private boolean backingOff(@Nonnull org.joml.Vector3d goal, @Nonnull org.joml.Vector3d from, long nowMs) {
        if (nowMs >= backoffUntilMs) return false;
        if (!sameProblem(goal, from)) {
            consecutiveFailures = 0;
            backoffUntilMs = 0L;
            return false;
        }
        return true;
    }

    private void recordOutcome(boolean failed, long nowMs) {
        if (!failed) {
            consecutiveFailures = 0;
            backoffUntilMs = 0L;
            return;
        }
        org.joml.Vector3d goal = getLastTargetPosition();
        // Failures toward unrelated goals, or from somewhere else, are not the same problem.
        consecutiveFailures = consecutiveFailures > 0 && sameProblem(goal, searchFrom) ? consecutiveFailures + 1 : 1;
        backoffUntilMs = nowMs + backoffMs(consecutiveFailures);
        backoffGoal.set(goal);
        backoffFrom.set(searchFrom);
    }

    /** 0 until {@link #BACKOFF_AFTER_FAILURES}, then doubling from the base up to the cap. */
    static long backoffMs(int consecutiveFailures) {
        int over = consecutiveFailures - BACKOFF_AFTER_FAILURES;
        if (over < 0) return 0L;
        return Math.min(BACKOFF_MAX_MS, BACKOFF_BASE_MS << Math.min(over, 16));
    }

    /**
     * Short trips get small budgets so an unreachable goal fails fast instead of exhausting the
     * profile's full allowance (and keeping thousands of nodes alive until the next search).
     */
    static int nodeBudget(@Nonnull org.joml.Vector3d from, @Nonnull org.joml.Vector3d to) {
        ContestedRealmsConfig config = ContestedRealmsConfig.get();
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        long budget = config.clanUnitPathNodesBase() + Math.round(config.clanUnitPathNodesPerBlock() * distance);
        return (int) Math.min(config.clanUnitPathfinding().maxTotalNodes, budget);
    }

    /** Where the unit was, what it sought, and the state of its source settlement's gates. */
    private void logFailure(@Nonnull Ref<EntityStore> ref, @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        var transform = componentAccessor.getComponent(ref,
                com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType());
        UnitTravelOrder order = componentAccessor.getComponent(ref, UnitTravelOrder.getComponentType());
        if (transform == null) return;
        org.joml.Vector3d pos = transform.getPosition();
        org.joml.Vector3d sought = getLastTargetPosition();
        StringBuilder gates = new StringBuilder();
        String inside = "-";
        PluginContext ctx = PluginContext.get();
        EntityStore entityStore = componentAccessor.getExternalData();
        RealmInstance realm = ctx != null && entityStore != null ? ctx.getGameState().realmForWorld(entityStore.getWorld()) : null;
        UUID sourceId = order != null ? order.getSourceNodeUuid() : null;
        if (realm != null && sourceId != null) {
            var node = NodeService.getNodeById(realm, sourceId).orElse(null);
            if (node != null) {
                inside = String.valueOf(NodeFootprintUtil.computeExpandedFootprintBounds(node).contains(pos.x, pos.z));
                GateDoorService doors = ctx.getGameState().getGateDoorService();
                for (var gate : BuildingService.getGatePlacements(realm, sourceId)) {
                    gates.append(gates.isEmpty() ? "" : ",").append(gate.getDx()).append(':').append(gate.getDz())
                            .append(doors != null && doors.isGatePassable(sourceId, gate.getDx(), gate.getDz()) ? "=open" : "=shut");
                }
            }
        }
        LOG.at(Level.INFO).log("[PathFail] kind=%s pos=%.1f,%.1f,%.1f sought=%.1f,%.1f,%.1f dist=%.1f orderTarget=%s squad=%s released=%s insideSource=%s gates={%s} nodes=%d searchMs=%.1f",
                searchLabel, pos.x, pos.y, pos.z, sought.x, sought.y, sought.z,
                Math.hypot(sought.x - pos.x, sought.z - pos.z),
                order != null ? String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f", order.getTargetPosition().x,
                        order.getTargetPosition().y, order.getTargetPosition().z) : "-",
                order != null && order.isSquadSeekSet(), order != null && order.isBlobReleased(), inside, gates,
                aStar.getVisitedBlocks().size(), searchNs / 1_000_000.0);
    }

    @Nullable
    private static RealmInstance resolveRealm(@Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        PluginContext ctx = PluginContext.get();
        EntityStore entityStore = componentAccessor.getExternalData();
        return ctx != null && entityStore != null ? ctx.getGameState().realmForWorld(entityStore.getWorld()) : null;
    }

    @Nullable
    private static UUID resolveOwnerClanId(@Nonnull Ref<EntityStore> ref,
                                           @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        ClanUnit unit = componentAccessor.getComponent(ref, ClanUnit.getComponentType());
        if (unit != null) {
            return unit.getOwnerClanUuid();
        }
        CaravanCargo cargo = componentAccessor.getComponent(ref, CaravanCargo.getComponentType());
        if (cargo != null) {
            return cargo.getOwnerClanUuid();
        }
        return null;
    }
}
