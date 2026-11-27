package npc;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

/**
 * Splits a long field trip into short A* legs. Searching hundreds of blocks at once exhausts the
 * node budget and walks a partial path, then repeats the full search; a leg a few dozen blocks
 * ahead along the straight line is found cheaply and the next leg is set before the unit arrives.
 *
 * <p>One instance per NPC (held by its order sensor). If a unit stops closing on its leg (a lake,
 * cliff or settlement in the way) legging is dropped for that order so the full search can route
 * around the obstacle as before.
 *
 * <p>Walking units never step into water, so a stretch of the trip that crosses a river is walked
 * over a bridge instead: {@link Crossings} names the two bridge ends, which become via points ahead
 * of the leg.
 */
public final class TravelLegPlanner {
    /** Advance to the next leg once this close to the current one, before slowing for it. */
    static final double ADVANCE_FRACTION = 0.4;
    /** Re-plan the leg if the real destination moved this far (squad waypoint shifts). */
    static final double REPLAN_DISTANCE = 12.0;
    /** Not moving {@link #STUCK_MOVE_BLOCKS} for this long falls back to searching the full trip. */
    static final long STUCK_MS = 20_000L;
    /**
     * Movement that counts as progress. Measured on the walker itself, not the leg: squad
     * waypoints wobble and re-plan the leg constantly, which reset a leg-based timer forever.
     */
    static final double STUCK_MOVE_BLOCKS = 3.0;

    private final Vector3d leg = new Vector3d();
    private final Vector3d legFor = new Vector3d();
    private boolean hasLeg;
    private long orderIssuedAt = Long.MIN_VALUE;
    private boolean disabled;
    private final Vector3d anchor = new Vector3d();
    private boolean hasAnchor;
    private long anchorAtMs;

    /** A via point this close (horizontally) counts as reached. */
    static final double VIA_REACHED = 2.0;
    /** Re-check the straight stretch for water this often, or when the destination moves. */
    static final long CROSSING_CHECK_MS = 5_000L;
    /** After a river with no known bridge, wait this long before searching again. */
    static final long NO_BRIDGE_RETRY_MS = 15_000L;

    /** Finds a river crossing on the way from one point to another. */
    @FunctionalInterface
    public interface Crossings {
        /**
         * The bridge ends to walk through, in order; an empty array when the way crosses water but no
         * bridge is known (checked again later); null when the way is dry or cannot be told yet.
         */
        @Nullable
        Vector3d[] route(@Nonnull Vector3d from, @Nonnull Vector3d to);
    }

    /** Finds a faster way along roads, when there is one. */
    @FunctionalInterface
    public interface Roads {
        /** Road points to walk through in order, or null when walking straight is as fast. */
        @Nullable
        Vector3d[] route(@Nonnull Vector3d from, @Nonnull Vector3d to);
    }

    /** Finds the way round and through the walls of the settlements a trip starts or ends in. */
    @FunctionalInterface
    public interface Walls {
        /** Corners to walk through in order, or null when no wall stands in the way. */
        @Nullable
        Vector3d[] route(@Nonnull Vector3d from, @Nonnull Vector3d to);
    }

    /** A wall corner this close (horizontally) counts as reached. */
    static final double WALL_CORNER_REACHED = 2.0;

    @Nullable
    private Vector3d[] walls;
    private int wallIndex;
    private final Vector3d wallsFor = new Vector3d();
    private boolean wallsChecked;
    private long wallsCheckedAtMs;
    /** Set when the corners could not be followed; the order then walks as it would without them. */
    private boolean wallsRefused;

    /** Re-ask about roads this often, or when the destination moves {@link #ROAD_REPLAN_DISTANCE}. */
    static final long ROAD_CHECK_MS = 10_000L;
    static final double ROAD_REPLAN_DISTANCE = 32.0;
    /** A road point this close (horizontally) counts as reached. */
    static final double ROAD_POINT_REACHED = 3.0;

    @Nullable
    private Vector3d[] road;
    private int roadIndex;
    private final Vector3d roadFor = new Vector3d();
    private boolean roadChecked;
    private long roadCheckedAtMs;
    /** Set when the road could not be followed; the order then walks as it would without roads. */
    private boolean roadRefused;

    @Nullable
    private Vector3d[] via;
    private int viaIndex;
    private final Vector3d checkedFor = new Vector3d();
    private boolean hasChecked;
    private long checkedAtMs;
    private long noBridgeUntilMs;

    /**
     * Actions that can cross open country. Gate exits, border entries and siege approaches keep
     * exact targets; a {@code GOTO} or banner walk only legs when it is long (a loose caravan or
     * recalled unit walking home), since a settlement-local one is always under the leg distance.
     */
    public static boolean legsAllowed(@Nonnull UnitTravelOrder.Action action) {
        return switch (action) {
            case MOVE, ATTACK, FIELD_MOVE, PURSUIT, GOTO, CLAIM_BANNER -> true;
            case EXIT_NODE, ENTER_NODE, SIEGE_SEEK, GATE_BATTER -> false;
        };
    }

    /**
     * Actions that follow roads and settlement streets when faster: every legging action, plus gate
     * exits and border entries, which keep their exact target but may walk the streets to it.
     */
    public static boolean routesAllowed(@Nonnull UnitTravelOrder.Action action) {
        return legsAllowed(action)
                || action == UnitTravelOrder.Action.EXIT_NODE
                || action == UnitTravelOrder.Action.ENTER_NODE;
    }

    /**
     * @return the point to pathfind toward now: {@code finalTarget} itself when close, legging is
     *         off, or the unit got stuck on a leg; otherwise a leg up to {@code legDistance} ahead
     */
    @Nonnull
    public Vector3d target(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, long orderIssuedAtMs,
                           double legDistance, long now) {
        return target(position, finalTarget, orderIssuedAtMs, legDistance, now, null);
    }

    /**
     * As {@link #target(Vector3d, Vector3d, long, double, long)}, routing over a bridge when the
     * stretch ahead crosses a river and {@code crossings} knows one.
     */
    @Nonnull
    public Vector3d target(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, long orderIssuedAtMs,
                           double legDistance, long now, @Nullable Crossings crossings) {
        return target(position, finalTarget, orderIssuedAtMs, legDistance, now, crossings, null);
    }

    /**
     * As {@link #target(Vector3d, Vector3d, long, double, long, Crossings)}, following a road when
     * {@code roads} finds one faster than the straight walk. Road points are close together, so each
     * short search stays on the road; bridges on the road are part of it.
     */
    @Nonnull
    public Vector3d target(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, long orderIssuedAtMs,
                           double legDistance, long now, @Nullable Crossings crossings, @Nullable Roads roads) {
        return target(position, finalTarget, orderIssuedAtMs, legDistance, now, crossings, roads, null);
    }

    /**
     * As {@link #target(Vector3d, Vector3d, long, double, long, Crossings, Roads)}, walking round
     * and through settlement walls by the corners {@code settlementWalls} gives when no road is
     * taken: out by the best gate or gap, and in by the one facing the walker.
     */
    @Nonnull
    public Vector3d target(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, long orderIssuedAtMs,
                           double legDistance, long now, @Nullable Crossings crossings, @Nullable Roads roads,
                           @Nullable Walls settlementWalls) {
        if (orderIssuedAtMs != orderIssuedAt) {
            walls = null;
            wallsChecked = false;
            wallsRefused = false;
            road = null;
            roadChecked = false;
            roadRefused = false;
            orderIssuedAt = orderIssuedAtMs;
            disabled = false;
            hasLeg = false;
            hasAnchor = false;
            via = null;
            hasChecked = false;
            noBridgeUntilMs = 0L;
        }
        if (disabled) {
            hasLeg = false;
            return finalTarget;
        }
        if (roads != null && !roadRefused && roadCheckDue(finalTarget, now)) {
            roadChecked = true;
            roadCheckedAtMs = now;
            roadFor.set(finalTarget);
            road = roads.route(position, finalTarget);
            roadIndex = 0;
            if (road != null) {
                via = null;
                hasChecked = false;
            }
        }
        Vector3d roadPoint = nextRoadPoint(position);
        if (roadPoint != null) {
            hasLeg = false;
            if (!hasAnchor || horizontal(anchor, position) >= STUCK_MOVE_BLOCKS) {
                anchor.set(position);
                anchorAtMs = now;
                hasAnchor = true;
            } else if (now - anchorAtMs >= STUCK_MS) {
                // Cannot follow the road: carry on as if there were none.
                roadRefused = true;
                road = null;
                anchor.set(position);
                anchorAtMs = now;
                return target(position, finalTarget, orderIssuedAtMs, legDistance, now, crossings, null, settlementWalls);
            }
            return roadPoint;
        }
        if (settlementWalls != null && !wallsRefused && wallsCheckDue(finalTarget, now)) {
            wallsChecked = true;
            wallsCheckedAtMs = now;
            wallsFor.set(finalTarget);
            walls = settlementWalls.route(position, finalTarget);
            wallIndex = 0;
        }
        Vector3d corner = nextWallCorner(position);
        if (corner != null) {
            if (!hasAnchor || horizontal(anchor, position) >= STUCK_MOVE_BLOCKS) {
                anchor.set(position);
                anchorAtMs = now;
                hasAnchor = true;
            } else if (now - anchorAtMs >= STUCK_MS) {
                // Cannot follow the corners: carry on as if there were no walls.
                wallsRefused = true;
                walls = null;
                anchor.set(position);
                anchorAtMs = now;
                return target(position, finalTarget, orderIssuedAtMs, legDistance, now, crossings, null, null);
            }
            // Every stretch between corners is clear of walls, so a long one may still be legged.
            return legTarget(position, corner, legDistance);
        }
        Vector3d viaPoint = nextVia(position);
        if (viaPoint == null && crossings != null && crossingCheckDue(finalTarget, now)) {
            hasChecked = true;
            checkedAtMs = now;
            checkedFor.set(finalTarget);
            Vector3d[] route = crossings.route(position, legTarget(position, finalTarget, legDistance));
            if (route != null && route.length == 0) {
                noBridgeUntilMs = now + NO_BRIDGE_RETRY_MS;
            } else if (route != null) {
                via = route;
                viaIndex = 0;
                viaPoint = nextVia(position);
            }
        }
        boolean legging = legDistance > 0.0 && horizontal(position, finalTarget) > legDistance;
        if (viaPoint == null && !legging) {
            hasLeg = false;
            return finalTarget;
        }
        if (!hasAnchor || horizontal(anchor, position) >= STUCK_MOVE_BLOCKS) {
            anchor.set(position);
            anchorAtMs = now;
            hasAnchor = true;
        } else if (now - anchorAtMs >= STUCK_MS) {
            // Neither the legs nor the bridge detour are closing in: let the full search try.
            disabled = true;
            hasLeg = false;
            via = null;
            return finalTarget;
        }
        if (viaPoint != null) {
            hasLeg = false;
            return viaPoint;
        }
        return legTarget(position, finalTarget, legDistance);
    }

    /** The current bridge end to walk to, advancing past reached ones; null once over the river. */
    @Nullable
    private Vector3d nextVia(@Nonnull Vector3d position) {
        if (via == null) {
            return null;
        }
        while (viaIndex < via.length && horizontal(position, via[viaIndex]) <= VIA_REACHED) {
            viaIndex++;
        }
        if (viaIndex < via.length) {
            return via[viaIndex];
        }
        // Over the river: look again from the far bank right away.
        via = null;
        hasChecked = false;
        return null;
    }

    /** The road point to walk to now, skipping reached or passed ones; null once off the road. */
    @Nullable
    private Vector3d nextRoadPoint(@Nonnull Vector3d position) {
        if (road == null) {
            return null;
        }
        while (roadIndex < road.length) {
            boolean last = roadIndex == road.length - 1;
            boolean reached = horizontal(position, road[roadIndex]) <= ROAD_POINT_REACHED;
            // Past this point already when the next one is nearer than this one is to it.
            boolean passed = !last && horizontal(position, road[roadIndex + 1]) < horizontal(road[roadIndex], road[roadIndex + 1]);
            if (!reached && !passed) break;
            roadIndex++;
        }
        if (roadIndex < road.length) {
            return road[roadIndex];
        }
        road = null;
        return null;
    }

    /** The wall corner to walk to now, skipping reached ones; null once past the last. */
    @Nullable
    private Vector3d nextWallCorner(@Nonnull Vector3d position) {
        if (walls == null) {
            return null;
        }
        while (wallIndex < walls.length && horizontal(position, walls[wallIndex]) <= WALL_CORNER_REACHED) {
            wallIndex++;
        }
        if (wallIndex < walls.length) {
            return walls[wallIndex];
        }
        walls = null;
        return null;
    }

    private boolean wallsCheckDue(@Nonnull Vector3d finalTarget, long now) {
        return !wallsChecked
                || now - wallsCheckedAtMs >= ROAD_CHECK_MS
                || horizontal(wallsFor, finalTarget) > REPLAN_DISTANCE;
    }

    /** True while walking round or through settlement walls. */
    public boolean onWallRoute() {
        return walls != null;
    }

    private boolean roadCheckDue(@Nonnull Vector3d finalTarget, long now) {
        return !roadChecked
                || now - roadCheckedAtMs >= ROAD_CHECK_MS
                || horizontal(roadFor, finalTarget) > ROAD_REPLAN_DISTANCE;
    }

    /** True while following a road. */
    public boolean onRoadRoute() {
        return road != null;
    }

    private boolean crossingCheckDue(@Nonnull Vector3d finalTarget, long now) {
        if (now < noBridgeUntilMs) {
            return false;
        }
        return !hasChecked
                || now - checkedAtMs >= CROSSING_CHECK_MS
                || horizontal(checkedFor, finalTarget) > REPLAN_DISTANCE;
    }

    /** True while walking to a bridge end rather than the leg or destination. */
    public boolean onBridgeRoute() {
        return via != null;
    }

    @Nonnull
    private Vector3d legTarget(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, double legDistance) {
        double remaining = horizontal(position, finalTarget);
        if (legDistance <= 0.0 || remaining <= legDistance) {
            hasLeg = false;
            return finalTarget;
        }
        if (!hasLeg
                || horizontal(legFor, finalTarget) > REPLAN_DISTANCE
                || horizontal(position, leg) <= legDistance * ADVANCE_FRACTION) {
            double scale = legDistance / remaining;
            leg.set(position.x + (finalTarget.x - position.x) * scale,
                    position.y,
                    position.z + (finalTarget.z - position.z) * scale);
            legFor.set(finalTarget);
            hasLeg = true;
        }
        return leg;
    }

    /** True while the last answer was a leg rather than the real destination. */
    public boolean onLeg() {
        return hasLeg;
    }

    private static double horizontal(@Nonnull Vector3d a, @Nonnull Vector3d b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }
}
