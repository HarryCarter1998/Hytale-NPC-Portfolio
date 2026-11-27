package npc;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.SensorBase;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;
import com.hypixel.hytale.server.npc.sensorinfo.PositionProvider;

import config.ContestedRealmsConfig;
import npc.builders.BuilderSensorCROrderTarget;
import service.RealmInstance;
import service.PluginContext;
import service.RoadService;
import util.pathfinding.RiverBridges;
import util.pathfinding.RoadNetwork;

public final class SensorCROrderTarget extends SensorBase {
    private final PositionProvider positionProvider = new PositionProvider();
    private final TravelLegPlanner legs = new TravelLegPlanner();
    /** Follows the realm's shared walking map; the older planner above walks whatever it has no route for. */
    private final NavFollower follower = new NavFollower();
    private final MapRoutes mapRoutes = new MapRoutes();
    /** A pursuit considers roads only while its quarry is at least this far away. */
    private static final double PURSUIT_ROAD_DISTANCE = 96.0;

    public SensorCROrderTarget(@Nonnull BuilderSensorCROrderTarget builder,
                                      @Nonnull BuilderSupport support) {
        super(builder);
    }

    @Override
    public boolean matches(@Nonnull Ref<EntityStore> ref,
                           @Nonnull ExecutionSupport executionSupport,
                           double dt,
                           @Nonnull Store<EntityStore> store) {
        if (!super.matches(ref, executionSupport, dt, store)) {
            positionProvider.clear();
            return false;
        }
        if (store.getComponent(ref, UnitMount.getComponentType()) != null) {
            // Rider is seated on a travel mount; the mount carries it, so suppress self-seek.
            positionProvider.clear();
            return false;
        }
        UnitTravelOrder order = store.getComponent(ref, UnitTravelOrder.getComponentType());
        if (order == null) {
            positionProvider.clear();
            return false;
        }
        UnitTravelOrder.Action action = order.getAction();
        if (order.isLegacyFollowOrder()
                || action == UnitTravelOrder.Action.GATE_BATTER
                || (action == UnitTravelOrder.Action.CLAIM_BANNER && hasReachedClaimBanner(ref, store, order))) {
            positionProvider.clear();
            return false;
        }
        Vector3d seek = order.seekTarget();
        // Whether the point handed on is one to stop at: the target or the walker's place in its
        // squad, or where the map's route ends short of that. Any other point is one on the way.
        boolean stopping = true;
        boolean legging = TravelLegPlanner.legsAllowed(action);
        long now = System.currentTimeMillis();
        if (legging || TravelLegPlanner.routesAllowed(action)) {
            TransformComponent transform = store.getComponent(ref, TransformComponent.getComponentType());
            if (transform != null) {
                RealmInstance realm = realm(store);
                double legDistance = ContestedRealmsConfig.get().clanUnitTravelLegDistance();
                Vector3d viaMap = null;
                java.util.UUID clan = ownerClan(ref, store);
                World world = store.getExternalData() != null ? store.getExternalData().getWorld() : null;
                boolean wallStep = wallWalkStep(ref, store, realm, order, action, transform.getPosition(), seek);
                if (realm != null && clan != null && world != null && ContestedRealmsConfig.get().unitSharedMapRouting()
                        && !wallStep) {
                    viaMap = follower.target(transform.getPosition(), seek, order.getIssuedAtMs(), legDistance, now,
                            mapRoutes.with(world, realm, clan, now), service.RealmSpeed.unitPace(realm));
                    // What is left to the order's own target: the route leads to the seek point,
                    // which for a squad member is its place in the squad, not its target.
                    Vector3d target = order.getTargetPosition();
                    double beyond = seek == target ? 0.0 : Math.hypot(seek.x - target.x, seek.z - target.z);
                    order.setRouteLeft(viaMap != null ? follower.routeLeft(transform.getPosition()) + beyond : Double.NaN, now);
                    traceFollow(store, ref, action, transform.getPosition(), order.getTargetPosition(), seek, viaMap);
                }
                // Gate exits and entries keep their exact target but may follow the streets to it.
                Vector3d next = viaMap != null ? viaMap : wallStep ? seek : legs.target(transform.getPosition(), seek, order.getIssuedAtMs(),
                        legging ? legDistance : 0.0, now,
                        legging ? crossings(store, realm, now) : null, roads(realm, action, clan),
                        walls(realm, clan));
                boolean heldShort = viaMap != null && follower.holding();
                order.setHeldShort(heldShort, now);
                stopping = next == seek || heldShort;
                seek = action == UnitTravelOrder.Action.FIELD_MOVE && realm != null ? onTheGround(realm, next) : next;
            }
        }
        if (stopping) {
            order.setStopPoint(seek, now);
        } else {
            order.clearStopPoint();
        }
        positionProvider.setTarget(seek);
        return true;
    }

    /** A wall guard's step this close along its walk is the engine's to path, not the shared map's. */
    private static final double WALL_WALK_STEP = 24.0;
    /** A climbing attacker this close to its next route point walks straight to it. */
    private static final double CLIMB_FOOT_STEP = 16.0;

    /**
     * A wall guard's short step along its walk (stair, deck, post), sought straight. The shared map
     * holds one height a column and reads the wall itself as a wall, so its way between two points
     * on the deck went down the stair and round, and a Town guard took minutes, or never got, to a
     * post four blocks along. The settlement wall planner read a step along the wall top as one
     * through the wall and led it to a corner inside the ring: off a two-wide deck's inner edge.
     * Further walks (back to the stair's foot) still follow the map. A unit in guard stance climbing
     * to a wall post walks the same way once its step leaves the ground (a stair tread, the deck):
     * the map sent those steps to the ground outside the wall, below the deck point.
     */
    private static boolean wallWalkStep(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store,
                                        @Nullable RealmInstance realm, @Nonnull UnitTravelOrder order,
                                        @Nonnull UnitTravelOrder.Action action,
                                        @Nonnull Vector3d position, @Nonnull Vector3d seek) {
        if (Math.hypot(seek.x - position.x, seek.z - position.z) > WALL_WALK_STEP) return false;
        // An attacker's step up a stair or along a deck to a defender there, the same way. Near the
        // stair's foot too: the map reads the stair's own ground as built over and gave up on a foot
        // four blocks off, leaving the climbers standing under the archers.
        if (action == UnitTravelOrder.Action.ATTACK && order.isClimbing()) {
            return realm != null && (Math.hypot(seek.x - position.x, seek.z - position.z) <= CLIMB_FOOT_STEP
                    || offTheGround(realm, seek) || offTheGround(realm, position)
                    || service.WallGuardStance.onFortificationColumn(realm, seek)
                    || service.WallGuardStance.onFortificationColumn(realm, position));
        }
        if (action != UnitTravelOrder.Action.GOTO) return false;
        ClanUnit unit = store.getComponent(ref, ClanUnit.getComponentType());
        if (unit == null) return false;
        if (unit.isGarrisonGuard()) return true;
        // A stair tread or the deck over a gate reads to the map as ground: on the last tread a
        // guard's step to the landing was handed to the map, which led it back down the stair.
        return unit.isHoldPost() && realm != null && (offTheGround(realm, seek) || offTheGround(realm, position)
                || service.WallGuardStance.onFortificationColumn(realm, seek)
                || service.WallGuardStance.onFortificationColumn(realm, position));
    }

    /**
     * Whether {@code point} stands well above the map's ground for its column. The map stores no
     * wall flag (a search lays walls over it), so wall columns are found by the fortification test.
     */
    private static boolean offTheGround(@Nonnull RealmInstance realm, @Nonnull Vector3d point) {
        short cell = realm.getNav().grid().cell((int) Math.floor(point.x), (int) Math.floor(point.z));
        if (util.pathfinding.NavGrid.unknown(cell)) return false;
        return point.y - util.pathfinding.NavGrid.height(cell) > 1.5;
    }

    private final Vector3d grounded = new Vector3d();

    /**
     * A field point at the height the map shows for its column. A journey's destination is a spot
     * picked on the map: its height is only the party's own when the order was given, which on other
     * ground puts the point under the surface or in the air.
     */
    @Nonnull
    private Vector3d onTheGround(@Nonnull RealmInstance realm, @Nonnull Vector3d point) {
        short cell = realm.getNav().grid().cell((int) Math.floor(point.x), (int) Math.floor(point.z));
        if (util.pathfinding.NavGrid.unknown(cell) || (cell & util.pathfinding.NavGrid.WATER) != 0) {
            return point;
        }
        int height = util.pathfinding.NavGrid.height(cell);
        return Math.abs(height - point.y) < 0.01 ? point : grounded.set(point.x, height, point.z);
    }

    @Override
    public InfoProvider getSensorInfo() {
        return positionProvider;
    }

    private String tracedMode = "";

    /** One trace line each time this walker's way of following the map changes. */
    private void traceFollow(@Nonnull Store<EntityStore> store, @Nonnull Ref<EntityStore> ref,
                             @Nonnull UnitTravelOrder.Action action, @Nonnull Vector3d position,
                             @Nonnull Vector3d orderTarget, @Nonnull Vector3d seek, @Nullable Vector3d next) {
        if (!util.text.CombatLog.isTracing()) return;
        String mode = follower.mode() + ':' + follower.progress();
        if (mode.equals(tracedMode)) return;
        tracedMode = mode;
        var id = store.getComponent(ref, com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType());
        util.text.CombatLog.trace("nav-follow", "world", util.text.CombatLog.worldName(store),
                "unit", id != null ? id.getUuid() : null, "action", action, "mode", mode,
                "at", point(position), "target", point(orderTarget), "seek", point(seek), "next", next != null ? point(next) : "-");
    }

    private static String point(@Nonnull Vector3d p) {
        return Math.round(p.x) + "," + Math.round(p.z);
    }

    /** The shared map as this walker's clan meets it; one reused object per sensor. */
    private static final class MapRoutes implements NavFollower.Routes {
        private World world;
        private RealmInstance realm;
        private service.RealmNav.Walker walker;
        private long now;

        @Nonnull
        MapRoutes with(@Nonnull World world, @Nonnull RealmInstance realm, @Nonnull java.util.UUID clan, long now) {
            this.world = world;
            this.realm = realm;
            if (walker == null || !clan.equals(walker.clanId())) walker = service.RealmNav.Walker.of(clan);
            this.now = now;
            return this;
        }

        @Override
        public util.pathfinding.NavSearch.Route route(@Nonnull Vector3d from, @Nonnull Vector3d to) {
            return realm.getNav().routeFromFeet(world, realm, from, to, walker, now);
        }

        @Override
        public boolean clearWalk(@Nonnull Vector3d from, @Nonnull Vector3d to, boolean roughToo) {
            realm.getNav().seen(world, realm, from, now);
            return realm.getNav().clearWalk(from, to, walker, roughToo);
        }

        @Override
        public double lineCost(@Nonnull Vector3d from, @Nonnull Vector3d to) {
            return realm.getNav().lineCost(realm, from, to, walker);
        }
    }

    /** This unit's realm, or null outside a realm (or before the plugin is up). */
    @Nullable
    private static RealmInstance realm(@Nonnull Store<EntityStore> store) {
        PluginContext ctx = PluginContext.get();
        EntityStore entityStore = store.getExternalData();
        World world = entityStore != null ? entityStore.getWorld() : null;
        return ctx != null && world != null ? ctx.getGameState().realmForWorld(world) : null;
    }

    /** Bridge routing for this unit's realm world, or null outside a realm. */
    @Nullable
    private static TravelLegPlanner.Crossings crossings(@Nonnull Store<EntityStore> store, @Nullable RealmInstance realm, long now) {
        EntityStore entityStore = store.getExternalData();
        World world = entityStore != null ? entityStore.getWorld() : null;
        if (realm == null || world == null) {
            return null;
        }
        return (from, to) -> realm.getRiverBridges().route(world, from, to, RiverBridges.MARCH_SEARCH_RADIUS, now);
    }

    /**
     * Routing over every clan's roads and the walker's own clan's settlement streets (both faster
     * than open ground), or null when the realm has neither. Other clans' settlement streets count
     * only as their roads, as the walker's pace there has no street bonus. A pursuit only takes a
     * road while its quarry is far off; close in, it chases directly.
     */
    @Nullable
    private static TravelLegPlanner.Roads roads(@Nullable RealmInstance realm, @Nonnull UnitTravelOrder.Action action,
                                                @Nullable java.util.UUID clanId) {
        if (realm == null) {
            return null;
        }
        RoadNetwork network = realm.getRoadNetwork();
        if (network.isEmpty()) {
            return null;
        }
        RoadNetwork.Tuning base = RoadService.tuning();
        RoadNetwork.Tuning tuning = action == UnitTravelOrder.Action.PURSUIT
                ? new RoadNetwork.Tuning(base.joinReach(), base.minSaving(), base.offRoadFactor(),
                        Math.max(base.minTrip(), PURSUIT_ROAD_DISTANCE), Math.max(base.minTrip(), PURSUIT_ROAD_DISTANCE))
                : base;
        return (from, to) -> network.choose(from, to, tuning, clanId).points();
    }

    /** The way round and through the walker's own clan's walls, or null when its clan is unknown. */
    @Nullable
    private static TravelLegPlanner.Walls walls(@Nullable RealmInstance realm, @Nullable java.util.UUID clanId) {
        if (realm == null || clanId == null) {
            return null;
        }
        return (from, to) -> service.SettlementWayPoints.route(realm, clanId, from, to);
    }

    /** The clan a unit, caravan or travel mount walks for. */
    @Nullable
    public static java.util.UUID ownerClan(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        ClanUnit unit = store.getComponent(ref, ClanUnit.getComponentType());
        if (unit != null) {
            return unit.getOwnerClanUuid();
        }
        CaravanCargo cargo = store.getComponent(ref, CaravanCargo.getComponentType());
        if (cargo != null) {
            return cargo.getOwnerClanUuid();
        }
        // A travel mount walks for its rider's clan.
        TravelMount mount = store.getComponent(ref, TravelMount.getComponentType());
        Ref<EntityStore> rider = mount != null ? mount.getRiderRef() : null;
        ClanUnit riding = rider != null && rider.isValid() ? store.getComponent(rider, ClanUnit.getComponentType()) : null;
        return riding != null ? riding.getOwnerClanUuid() : null;
    }

    private static boolean hasReachedClaimBanner(@Nonnull Ref<EntityStore> ref,
                                                 @Nonnull Store<EntityStore> store,
                                                 @Nonnull UnitTravelOrder order) {
        TransformComponent transform = store.getComponent(ref, TransformComponent.getComponentType());
        Vector3d pos = transform != null ? transform.getPosition() : null;
        return pos != null && order.isWithinArrivalRadius(pos);
    }
}
