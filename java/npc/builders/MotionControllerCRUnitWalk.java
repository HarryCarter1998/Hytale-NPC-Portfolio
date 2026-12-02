package npc.builders;

import java.lang.reflect.Field;
import java.util.Locale;
import java.util.function.Predicate;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;
import org.joml.Vector3dc;

import com.hypixel.hytale.assetstore.map.AssetMapWithIndexes;
import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.math.shape.Box;
import com.hypixel.hytale.protocol.MovementStates;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.physics.util.PhysicsMath;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.movement.Steering;
import com.hypixel.hytale.server.npc.movement.controllers.MotionControllerWalk;
import com.hypixel.hytale.server.npc.movement.controllers.ProbeMoveData;
import com.hypixel.hytale.server.core.asset.type.blockset.config.BlockSet;
import com.hypixel.hytale.server.npc.role.Role;
import com.hypixel.hytale.server.npc.util.NPCPhysicsMath;

import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.server.core.modules.collision.CollisionConfig;
import com.hypixel.hytale.server.core.modules.collision.CollisionResult;

import config.ContestedRealmsConfig;
import config.ItemIds;
import npc.CaravanCargo;
import npc.UnitTravelOrder;

/**
 * Walk controller for clan units, mounts and caravans. Everyone but caravans walks exactly as the
 * vanilla walk does. A caravan differs in two ways:
 *
 * <ul>
 *   <li><b>Navigation box (D21).</b> It always moves, collides with blocks and plans routes with its
 *       model asset's own hitbox (0.6 square, 1.2 tall), whatever box its live model carries, so a
 *       bigger live box is only what clients draw and cull by.</li>
 *   <li><b>Turning (D23).</b> Its body turns through a fixed turning circle while it moves and pivots
 *       slowly when stopped ({@link CaravanTurnRule}, radius and pivot rate from
 *       {@link ContestedRealmsConfig}). The vanilla walk multiplies {@code MaxRotationSpeed} by the
 *       movement multiplier (realm pace, upgrades, march, road), which made caravans spin in
 *       settlements; that multiplier is left out here. A target behind is looped round to at full
 *       speed, one inside the circle is swung out for first (a bulb turn), and only a close one
 *       inside it is crawled to. In a settlement, or swinging into one, it always crawls.</li>
 * </ul>
 */
public final class MotionControllerCRUnitWalk extends MotionControllerWalk {
    private static final HytaleLogger LOG = HytaleLogger.forEnclosingClass();
    /** The steering counts as a direct seek of the order's target within about 18 degrees of it. */
    private static final double DIRECT_SEEK_COS = Math.cos(Math.toRadians(18.0));
    /** The point a caravan is to stop at counts as standing still once it has not moved for this long. */
    private static final long STOP_POINT_REST_MS = 400L;
    /** A caravan this far below where it last stood is falling, not stepping down a block. */
    private static final double FALL_DROP_BLOCKS = 1.5;

    /** Logged once per controller (roles rebuild controllers on every travel-role swap). */
    private boolean pinLogged;
    /** This tick's caravan body turn rate in radians per second; NaN for anything that is not a caravan. */
    private double caravanTurnRate = Double.NaN;
    /** Where the caravan stood at the previous steer, to measure its real ground speed. */
    private final Vector3d lastSteerPosition = new Vector3d();
    private boolean hasLastSteerPosition;
    /** Swinging out for a bulb turn ({@link CaravanTurnRule.Manoeuvre#SWING_OUT}), and to which side (+1/-1). */
    private int swingSide;
    /** Height the caravan last stood on the ground at; NaN until it has been seen. */
    private double lastGroundY = Double.NaN;
    /** Scratch for {@link #atWalkPace}. */
    private final Vector3d stateVelocity = new Vector3d();

    public MotionControllerCRUnitWalk(@Nonnull BuilderMotionControllerCRUnitWalk builder,
                                      @Nonnull BuilderSupport builderSupport) {
        super(builder, builderSupport);
        // Street lamps are solid so players bump into the post, but units, mounts and caravans
        // walk straight through them (RealmNav plans as if they were not there either). The vanilla
        // walk checks a move in several places, and each needs telling: the move itself
        // (collisionResult), the step-up and slide checks (tmpResults, through the walk's active
        // probe filter), the head-room check (a post cell at head height is solid, so it counts as
        // somewhere the unit cannot breathe and the move is rolled back), and every probe the
        // steering and pathfinder send ahead ({@link #probeMove}).
        collisionResult.setBlockCollisionFilter(LAMPS_PASSABLE);
        tmpResults.setBlockCollisionFilter(LAMPS_PASSABLE);
        setWalkField(ACTIVE_FILTER_FIELD, LAMPS_PASSABLE);
    }

    /** Collides with every block but a street lamp's base and post cells. */
    private static final Predicate<CollisionConfig> LAMPS_PASSABLE = MotionControllerCRUnitWalk::collidesWith;
    /** The street lamp block set (Server/Item/Block/Sets/StreetLamps.json): cells a walker may stand its head in. */
    private static final String LAMP_BLOCK_SET = "StreetLamps";
    private static final String ACTIVE_FILTER_FIELD = "activeProbeBlockCollisionFilter";
    private static final String ACTIVE_BREATHABLE_FIELD = "activeProbeBreathableBlockSet";
    /** The lamp set has been put into the walk's head-room check (assets load after some roles are built). */
    private boolean lampsBreathable;

    private static boolean collidesWith(@Nonnull CollisionConfig block) {
        return block.blockMaterial != BlockMaterial.Solid || block.blockType == null
                || !ItemIds.isStreetLampBlockId(block.blockType.getId());
    }

    /** Index of the street lamp block set, or NOT_FOUND before assets load. */
    @SuppressWarnings("removal") // the vanilla walk's head-room check still takes a BlockSet index; no replacement yet
    private static int lampBlockSet() {
        if (BlockSet.getAssetStore() == null) return AssetMapWithIndexes.NOT_FOUND;
        return BlockSet.getAssetMap().getIndex(LAMP_BLOCK_SET);
    }

    /** Lamp cells count as head room between probes too, so the walk's own move is not rolled back in a post. */
    private void ensureLampsBreathable() {
        if (lampsBreathable) return;
        int set = lampBlockSet();
        if (set == AssetMapWithIndexes.NOT_FOUND) return;
        lampsBreathable = setWalkField(ACTIVE_BREATHABLE_FIELD, set);
    }

    /**
     * Writes one of the vanilla walk's private between-probe settings. The walk restores these to
     * whatever they held before each probe, so set once they hold for every move.
     */
    private boolean setWalkField(@Nonnull String name, @Nonnull Object value) {
        try {
            Field field = MotionControllerWalk.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(this, value);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.atWarning().log("[StreetLamp] walk field %s not set; units may bump into street lamps: %s", name, e);
            return true; // do not retry every tick
        }
    }

    /**
     * Probes (steering look-ahead, pathfinder, avoidance) carry their own collision filter and
     * head-room block set, which replace the walk's for the probe; add street lamps to both.
     */
    @Override
    public double probeMove(@Nonnull Ref<EntityStore> ref, @Nonnull ProbeMoveData probeMoveData,
                            @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        ensureLampsBreathable();
        Predicate<CollisionConfig> filter = probeMoveData.getBlockCollisionFilter();
        int breathable = probeMoveData.getBreathableBlockSet();
        probeMoveData.setBlockCollisionFilter(filter == null ? LAMPS_PASSABLE : lampsPassable(filter));
        if (breathable == AssetMapWithIndexes.NOT_FOUND) {
            probeMoveData.setBreathableBlockSet(lampBlockSet());
        }
        try {
            return super.probeMove(ref, probeMoveData, componentAccessor);
        } finally {
            probeMoveData.setBlockCollisionFilter(filter);
            probeMoveData.setBreathableBlockSet(breathable);
        }
    }

    /** The last probe filter seen and it with street lamps let through: a search's probes share one filter. */
    @Nullable
    private Predicate<CollisionConfig> lampsBaseFilter;
    @Nullable
    private Predicate<CollisionConfig> lampsComposedFilter;

    @Nonnull
    private Predicate<CollisionConfig> lampsPassable(@Nonnull Predicate<CollisionConfig> filter) {
        Predicate<CollisionConfig> composed = lampsComposedFilter;
        if (filter != lampsBaseFilter || composed == null) {
            composed = block -> filter.test(block) && collidesWith(block);
            lampsBaseFilter = filter;
            lampsComposedFilter = composed;
        }
        return composed;
    }

    @Override
    public double steer(@Nonnull Ref<EntityStore> ref, @Nonnull Role role, @Nonnull Steering bodySteering,
                        @Nonnull Steering headSteering, double interval,
                        @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        ensureLampsBreathable();
        caravanTurnRate = isCaravan(ref, componentAccessor)
                ? caravanTurnRate(ref, interval, componentAccessor)
                : Double.NaN;
        return super.steer(ref, role, bodySteering, headSteering, interval, componentAccessor);
    }

    @Override
    public double getCurrentMaxBodyRotationSpeed() {
        return Double.isNaN(caravanTurnRate) ? super.getCurrentMaxBodyRotationSpeed() : caravanTurnRate;
    }

    /**
     * Every collision query ends with {@code CollisionConfig.clear()}, which drops the result's extra
     * block filter, so the constructor's lamp pass-through only ever covered the first move. The
     * probes re-apply theirs on each call; without this the real move still hit the post the
     * probes had planned straight through, and the unit stood pinned against it.
     */
    @Override
    protected double executeMove(@Nonnull Ref<EntityStore> ref, @Nonnull Role role, double dt,
                                 @Nonnull Vector3d translation,
                                 @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        collisionResult.setBlockCollisionFilter(LAMPS_PASSABLE);
        tmpResults.setBlockCollisionFilter(LAMPS_PASSABLE);
        return super.executeMove(ref, role, dt, translation, componentAccessor);
    }

    /** The move's own validity checks are queries too: re-arm the lamp filter around each one. */
    @Override
    public boolean isValidPosition(@Nonnull Vector3dc position, @Nonnull CollisionResult result,
                                   @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        Predicate<CollisionConfig> filter = result.getBlockCollisionFilter();
        if (filter == null) filter = LAMPS_PASSABLE;
        result.setBlockCollisionFilter(filter);
        try {
            return super.isValidPosition(position, result, componentAccessor);
        } finally {
            result.setBlockCollisionFilter(filter);
        }
    }

    @Override
    protected double computeMove(@Nonnull Ref<EntityStore> ref, @Nonnull Role role, @Nonnull Steering steering,
                                 double dt, @Nonnull Vector3d translation,
                                 @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        if (!Double.isNaN(caravanTurnRate)) {
            steerForTurningCircle(ref, steering, componentAccessor);
        }
        return super.computeMove(ref, role, steering, dt, translation, componentAccessor);
    }

    /**
     * A caravan heading straight for the point it is to stop at (the order's target, or wherever
     * the order sensor is holding it: {@link UnitTravelOrder#stopPointAtRest}) drives
     * onto it at full speed when its turning circle reaches it ({@link CaravanTurnRule#manoeuvre}), including a loop round to a target
     * behind it. A target inside the circle is swung out for: the caravan turns the other way at full
     * speed until the target is outside the circle, then loops back onto it (a bulb turn). Only a
     * close target inside the circle (a last fiddle onto a stop) is crawled to at the pivot rate
     * ({@link CaravanTurnRule#cornerSpeed}). Anything else (the pathfinder's waypoints, avoidance)
     * is left alone.
     */
    private void steerForTurningCircle(@Nonnull Ref<EntityStore> ref, @Nonnull Steering steering,
                                       @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        int wasSwinging = swingSide;
        swingSide = 0;
        if (!steering.hasTranslation() || UnitTravelOrder.getComponentType() == null) {
            return;
        }
        UnitTravelOrder order = componentAccessor.getComponent(ref, UnitTravelOrder.getComponentType());
        if (order == null) {
            return;
        }
        // The point it has been sent to stop at, when that stands still: its place in a squad that
        // has stopped, or the end of a route that cannot reach the order's target. Steered for like
        // a point on the way, it is circled for good: the seek only ends on the point itself, which
        // lies inside the turning circle. Otherwise only the order's own target is settled onto.
        Vector3d target = order.stopPointAtRest(System.currentTimeMillis(), STOP_POINT_REST_MS);
        if (target == null) {
            target = order.getTargetPosition();
        }
        Vector3d direction = steering.getTranslation();
        double relative = Math.hypot(direction.x, direction.z);
        double dx = target.x - position.x;
        double dz = target.z - position.z;
        double distance = Math.hypot(dx, dz);
        double top = getMaximumSpeed();
        if (relative < 1e-6 || distance < 1e-3 || top <= 0.0
                || (direction.x * dx + direction.z * dz) / (relative * distance) < DIRECT_SEEK_COS) {
            return;
        }
        float heading = getYaw();
        double turn = NPCPhysicsMath.turnAngle(heading, NPCPhysicsMath.headingFromDirection(direction.x, direction.z, heading));
        ContestedRealmsConfig config = ContestedRealmsConfig.get();
        double radius = config.caravanTurnRadiusBlocks();
        switch (CaravanTurnRule.manoeuvre(distance, turn, radius, wasSwinging != 0)) {
            case DRIVE -> {
            }
            case SWING_OUT -> {
                // Away from the side the target is on; keep the side once chosen (a target straight
                // abeam must not flip it).
                int side = wasSwinging != 0 ? wasSwinging : (turn >= 0.0 ? -1 : 1);
                float aim = PhysicsMath.normalizeTurnAngle((float) (heading + side * CaravanTurnRule.SWING_OUT_AIM));
                // A town has no room for a bulb turn: swung out from its place by a gate, a caravan ran
                // onto the wall beside it and stuck there. Among walls and houses it crawls round instead.
                if (inSettlement(componentAccessor, position.x, position.y, position.z)
                        || inSettlement(componentAccessor, position.x + radius * PhysicsMath.headingX(aim), position.y,
                                position.z + radius * PhysicsMath.headingZ(aim))) {
                    crawl(steering, distance, turn, radius, relative, top, config);
                    return;
                }
                swingSide = side;
                steering.setTranslation(relative * PhysicsMath.headingX(aim), direction.y, relative * PhysicsMath.headingZ(aim));
            }
            case CRAWL -> crawl(steering, distance, turn, radius, relative, top, config);
        }
    }

    /** Slows a caravan onto a target inside its turning circle so the pivot rate turns it ({@link CaravanTurnRule#cornerSpeed}). */
    private static void crawl(@Nonnull Steering steering, double distance, double turn, double radius,
                              double relative, double top, @Nonnull ContestedRealmsConfig config) {
        double limit = CaravanTurnRule.cornerSpeed(CaravanTurnRule.reachRadius(distance, turn), radius,
                Math.toRadians(config.caravanPivotDegreesPerSecond()), top);
        if (limit < relative * top) {
            steering.scaleTranslation(limit / (relative * top));
        }
    }

    /** Whether the column at x,z (feet y) lies in a settlement of this caravan's realm. */
    private static boolean inSettlement(@Nonnull ComponentAccessor<EntityStore> accessor, double x, double y, double z) {
        service.PluginContext ctx = service.PluginContext.get();
        EntityStore store = accessor.getExternalData();
        com.hypixel.hytale.server.core.universe.world.World world = store != null ? store.getWorld() : null;
        service.RealmInstance realm = ctx != null && world != null ? ctx.getGameState().realmForWorld(world) : null;
        return realm != null && ctx.getGameState().getNodeWhoseSettlementContains(realm,
                (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)).isPresent();
    }

    /**
     * A caravan keeps its walk (or run) clip while it steps up or down a block. The vanilla walk
     * hops up a block at the climb speed and drops off one under gravity, many times a caravan's
     * pace, and flags the step as a jump or a fall; the client then leaves the paced moving clips
     * for ones that play at their authored rate. Here the step's burst of speed is kept out of the
     * walk/run choice, and the jump, climb and fall flags stay off until the caravan has really
     * fallen ({@link #FALL_DROP_BLOCKS}).
     */
    @Override
    public void updateMovementState(@Nonnull Ref<EntityStore> ref, @Nonnull MovementStates movementStates,
                                    @Nonnull Steering steering, @Nonnull Vector3d velocity,
                                    @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        if (!isCaravan(ref, componentAccessor)) {
            super.updateMovementState(ref, movementStates, steering, velocity, componentAccessor);
            return;
        }
        super.updateMovementState(ref, movementStates, steering, atWalkPace(velocity), componentAccessor);
        if (movementStates.onGround || Double.isNaN(lastGroundY)) {
            lastGroundY = position.y;
        }
        if (lastGroundY - position.y > FALL_DROP_BLOCKS) {
            return;
        }
        movementStates.jumping = false;
        movementStates.climbing = false;
        movementStates.falling = false;
        if (!movementStates.idle) {
            movementStates.running = fastMotionKind;
            movementStates.walking = !fastMotionKind;
        }
    }

    /** {@code velocity} with its ground speed capped at the walk's current top speed (a copy when capped). */
    @Nonnull
    private Vector3d atWalkPace(@Nonnull Vector3d velocity) {
        double speed = Math.hypot(velocity.x, velocity.z);
        double top = getMaximumSpeed();
        if (speed <= top || speed < 1e-9) {
            return velocity;
        }
        double scale = top / speed;
        return stateVelocity.set(velocity.x * scale, velocity.y, velocity.z * scale);
    }

    @Override
    public void updateModelParameters(Ref<EntityStore> ref, Model model, @Nonnull Box boundingBox,
                                      ComponentAccessor<EntityStore> componentAccessor) {
        Box navigation = boundingBox;
        Box own = caravanOwnBox(ref, model, componentAccessor);
        if (own != null && !sameBox(own, boundingBox)) {
            navigation = own;
            if (!pinLogged) {
                pinLogged = true;
                LOG.atFine().log("[CaravanBody] nav box pinned: live model box %s, navigation box %s",
                        describe(boundingBox), describe(own));
            }
        }
        super.updateModelParameters(ref, model, navigation, componentAccessor);
    }

    /**
     * The caravan's turn rate for this tick, from its ground speed over the last tick. The speed is
     * measured rather than read from the walk, because the walk keeps its last speed through a turn
     * on the spot; it is capped at the walk's own speed, so a push, knockback or teleport doesn't
     * count as driving.
     */
    private double caravanTurnRate(@Nonnull Ref<EntityStore> ref, double interval,
                                   @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        TransformComponent transform = componentAccessor.getComponent(ref, TransformComponent.getComponentType());
        double measured = 0.0;
        if (transform != null) {
            Vector3d position = transform.getPosition();
            if (hasLastSteerPosition && interval > 0.0) {
                measured = Math.hypot(position.x - lastSteerPosition.x, position.z - lastSteerPosition.z) / interval;
            }
            lastSteerPosition.set(position);
            hasLastSteerPosition = true;
        }
        double speed = Math.min(measured, Math.abs(moveSpeed));
        ContestedRealmsConfig config = ContestedRealmsConfig.get();
        return CaravanTurnRule.rate(speed, getMaximumSpeed(), config.caravanTurnRadiusBlocks(),
                Math.toRadians(config.caravanPivotDegreesPerSecond()), maxRotationSpeed);
    }

    private static boolean isCaravan(@Nullable Ref<EntityStore> ref, @Nullable ComponentAccessor<EntityStore> accessor) {
        return ref != null && accessor != null && ref.isValid() && CaravanCargo.getComponentType() != null
                && accessor.getComponent(ref, CaravanCargo.getComponentType()) != null;
    }

    /** The caravan's model-asset hitbox at the live scale, or null for anything that is not a caravan. */
    @Nullable
    private static Box caravanOwnBox(@Nullable Ref<EntityStore> ref, @Nullable Model model,
                                     @Nullable ComponentAccessor<EntityStore> accessor) {
        if (model == null || !isCaravan(ref, accessor)) {
            return null;
        }
        String assetId = model.getModelAssetId();
        ModelAsset asset = assetId != null ? (ModelAsset) ModelAsset.getAssetMap().getAsset(assetId) : null;
        Box own = asset != null ? asset.getBoundingBox() : null;
        if (own == null) {
            return null;
        }
        float scale = model.getScale();
        return scale > 0f && Math.abs(scale - 1f) > 1e-4f ? own.clone().scale(scale) : own;
    }

    static boolean sameBox(@Nonnull Box a, @Nonnull Box b) {
        return Math.abs(a.min.x - b.min.x) < 1e-6 && Math.abs(a.min.y - b.min.y) < 1e-6
                && Math.abs(a.min.z - b.min.z) < 1e-6 && Math.abs(a.max.x - b.max.x) < 1e-6
                && Math.abs(a.max.y - b.max.y) < 1e-6 && Math.abs(a.max.z - b.max.z) < 1e-6;
    }

    @Nonnull
    static String describe(@Nonnull Box box) {
        return String.format(Locale.ROOT, "x %.2f..%.2f y %.2f..%.2f z %.2f..%.2f",
                box.min.x, box.max.x, box.min.y, box.max.y, box.min.z, box.max.z);
    }
}
