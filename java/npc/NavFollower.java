package npc;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import util.pathfinding.NavSearch;

/**
 * Walks one unit or caravan along the route the realm's shared walking map gives it: each tick it
 * names the point to head for now. The engine's own short search still does the walking between
 * points; this only keeps the walker on a way that is known to lead there.
 *
 * <p>One instance per walker. It asks for a route from where the walker was when it last asked,
 * so the same route is kept (and shared with the walkers beside it) for the whole stretch, and
 * asks afresh from where it stands when its goal moves, when it has come a long way, or when it
 * has left the route.
 */
public final class NavFollower {
    /** A goal this close is walked to directly unless a wall, deep water or a cliff lies between. */
    static final double NEAR_DISTANCE = 12.0;
    /** A goal nearer than {@link #DIRECT_DISTANCE} may move this far before its route is asked for again. */
    static final double NEAR_GOAL_MOVE = 6.0;
    /** A goal this close is walked to directly when the map shows a clear straight walk. */
    static final double DIRECT_DISTANCE = 48.0;
    /** The straight-walk answer is kept this long, or until either end moves {@link #DIRECT_MOVE}. */
    static final long DIRECT_TTL_MS = 500L;
    static final double DIRECT_MOVE = 2.0;
    /** A route is asked for afresh once the walker is this far from where it last asked. */
    static final double REANCHOR_DISTANCE = 96.0;
    /** A point this close counts as reached. */
    static final double POINT_REACHED = 2.0;
    /** A point this close counts as reached whatever the ground beyond it. */
    static final double POINT_PASSED = 1.0;
    /** Within this of a point the walker turns for the next one as soon as the way to it is clear. */
    static final double CORNER_CUT_DISTANCE = 6.0;
    static final long CORNER_CHECK_MS = 250L;
    /** Further than this from the stretch it should be on, the walker asks again from where it is. */
    static final double OFF_ROUTE_DISTANCE = 10.0;
    /** Not moving {@link #STUCK_MOVE_BLOCKS} for this long: ask again from here, then give the order back. */
    static final long STUCK_MS = 20_000L;
    static final double STUCK_MOVE_BLOCKS = 3.0;
    /** A walker is only stuck if it covered less than this share of what its pace allows in that time. */
    static final double STUCK_PACE_SHARE = 0.25;
    /** A route that ends this close to its goal is as good as there: the walker goes on to the goal itself. */
    static final double SHORT_GAP = 1.5;
    /** Advance to the next leg of a long straight stretch once this close to the current one. */
    static final double ADVANCE_FRACTION = 0.4;
    /**
     * A goal in plain walk is still reached by the map's route when that route is quicker than the
     * straight line by this share (a street round instead of grass), so the two never flip-flop.
     */
    static final double ROUTE_SAVING = 0.1;
    /** A corner is cut across ground no slower than this share more than going round by the point. */
    static final double CORNER_COST_SLACK = 0.02;

    /** The shared map, for one walker. */
    public interface Routes {
        /** The walk from one spot to another, or null while it is still being found. */
        @Nullable
        NavSearch.Route route(@Nonnull Vector3d from, @Nonnull Vector3d to);

        /**
         * Whether the map shows a straight walk between two spots. {@code roughToo}: a fence to
         * climb or a ford to wade on the way does not count against it.
         */
        boolean clearWalk(@Nonnull Vector3d from, @Nonnull Vector3d to, boolean roughToo);

        /**
         * What walking straight between two spots costs, in the units of {@link NavSearch.Route#cost}
         * (streets cheaper than grass); NaN when no road or settlement ground lies near enough for
         * a way round to be quicker.
         */
        double lineCost(@Nonnull Vector3d from, @Nonnull Vector3d to);
    }

    private long orderIssuedAt = Long.MIN_VALUE;
    private final Vector3d askFrom = new Vector3d(), askGoal = new Vector3d();
    private boolean asked;
    @Nullable
    private NavSearch.Route route;
    /** The goal {@link #route} was found for. */
    private final Vector3d routeFor = new Vector3d();
    private int index;
    private final Vector3d out = new Vector3d(), leg = new Vector3d(), legFor = new Vector3d(), probe = new Vector3d(),
            corner = new Vector3d();
    private boolean hasLeg;

    private final Vector3d directFrom = new Vector3d(), directTo = new Vector3d();
    private long directAtMs = Long.MIN_VALUE;
    private boolean direct, directRoughToo;
    /** Whether a way round could beat the straight walk ({@link Routes#lineCost} not NaN); kept with {@link #direct}. */
    private boolean directCouldDetour;
    /** The route last priced against the straight walk from where it was asked, and that price. */
    @Nullable
    private NavSearch.Route pricedRoute;
    private final Vector3d pricedFrom = new Vector3d();
    private double pricedStraight;
    private long cornerCheckedAtMs = Long.MIN_VALUE;

    private final Vector3d anchor = new Vector3d();
    private boolean hasAnchor, askedAgainWhenStuck, givenUp;
    private String mode = "none";
    private long anchorAtMs;

    /**
     * The point to pathfind toward now, or null when the map has no route for this order (not found
     * yet, or the walker could not follow it) and the caller should walk as it would without one.
     */
    @Nullable
    public Vector3d target(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, long orderIssuedAtMs,
                           double legDistance, long now, @Nonnull Routes routes) {
        return target(position, finalTarget, orderIssuedAtMs, legDistance, now, routes, Double.MAX_VALUE);
    }

    /**
     * As {@link #target(Vector3d, Vector3d, long, double, long, Routes)}; {@code pace} is how fast
     * this walker goes on open ground, in blocks a second. A slow walker covers less ground in the
     * time it is given before it counts as stuck.
     */
    @Nullable
    public Vector3d target(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, long orderIssuedAtMs,
                           double legDistance, long now, @Nonnull Routes routes, double pace) {
        if (orderIssuedAtMs != orderIssuedAt) {
            orderIssuedAt = orderIssuedAtMs;
            asked = false;
            route = null;
            hasLeg = false;
            hasAnchor = false;
            askedAgainWhenStuck = false;
            givenUp = false;
            directAtMs = Long.MIN_VALUE;
        }
        if (givenUp) {
            mode = "given-up";
            return null;
        }
        double stuckMove = Math.min(STUCK_MOVE_BLOCKS, pace * (STUCK_MS / 1000.0) * STUCK_PACE_SHARE);
        if (!hasAnchor || horizontal(anchor, position) >= stuckMove) {
            anchor.set(position);
            anchorAtMs = now;
            hasAnchor = true;
            askedAgainWhenStuck = false;
        } else if (now - anchorAtMs >= STUCK_MS) {
            if (askedAgainWhenStuck) {
                givenUp = true;
                mode = "given-up";
                return null;
            }
            askedAgainWhenStuck = true;
            asked = false;
            anchorAtMs = now;
        }
        double remaining = horizontal(position, finalTarget);
        // Right beside the goal the engine's own short search does the walking, fences and all,
        // unless a wall, deep water or a cliff lies between: then the way round is the map's to find.
        // A little further off, a goal in plain walk is walked to straight. Either way, where a
        // street or road lies near, the map's route is asked for too, and taken when it is quicker
        // than the straight line over the grass.
        boolean nearGoal = remaining <= NEAR_DISTANCE;
        if (remaining <= DIRECT_DISTANCE && clearStraight(position, finalTarget, now, routes, nearGoal)
                && !(directCouldDetour && routeBeatsStraight(position, finalTarget, remaining, routes))) {
            hasLeg = false;
            mode = nearGoal ? "near" : "direct";
            return finalTarget;
        }
        ask(position, finalTarget, remaining, routes);
        NavSearch.Route following = route;
        if (following == null) {
            mode = "waiting";
            return null;
        }
        advance(following, position, now, routes);
        if (index >= following.size()) {
            hasLeg = false;
            if (following.reached() || following.gap() <= SHORT_GAP) {
                mode = "route-end";
                return finalTarget;
            }
            // Standing where the way ends is not being stuck: the watch starts again when it walks on.
            hasAnchor = false;
            if (following.size() == 0) {
                // No way from here at all, and this is already as near as it gets: wait here.
                mode = "no-way";
                out.set(position);
                return out;
            }
            // The goal cannot be walked to (in a lake, behind a wall): stand where the route ends
            // rather than push on into whatever is in the way.
            mode = "route-end-short";
            int last = following.size() - 1;
            int y = following.y()[last];
            out.set(following.x()[last], y == Integer.MIN_VALUE ? position.y : y, following.z()[last]);
            return out;
        }
        if (distanceToStretch(following, index, position) > OFF_ROUTE_DISTANCE) {
            // Not on this route any more: ask once from here and walk without one until the answer
            // comes. Asking again each tick from wherever the walker has got to never gets one.
            route = null;
            hasLeg = false;
            asked = false;
            mode = "waiting";
            return null;
        }
        mode = "route";
        int y = following.y()[index];
        out.set(following.x()[index], y == Integer.MIN_VALUE ? position.y : y, following.z()[index]);
        return legTarget(position, out, legDistance);
    }

    /**
     * How the last answer was reached, for traces: {@code route} (heading for a point of the map's
     * route), {@code near} (right beside the goal), {@code direct} (a goal in plain walk), {@code route-end} (past the route's last
     * point), {@code route-end-short} (the same, on a route that could not reach the goal),
     * {@code no-way} (the map shows no step toward the goal from here), {@code waiting} (no route
     * found yet), {@code given-up}.
     */
    @Nonnull
    public String mode() {
        return mode;
    }

    /**
     * Whether the last answer was the place where the map's walk ends short of the goal: a point
     * to stop at, not one on the way.
     */
    public boolean holding() {
        return mode.equals("route-end-short") || mode.equals("no-way");
    }

    /**
     * Blocks left to walk along the route from {@code position}, for judging progress on a walk
     * that leads away from its goal before it leads to it. NaN when the last answer was not a
     * point of a route (right beside the goal, a straight walk, no route).
     */
    public double routeLeft(@Nonnull Vector3d position) {
        NavSearch.Route following = route;
        if (following == null || !mode.startsWith("route") && !mode.equals("no-way") || mode.equals("route-end")) return Double.NaN;
        double left = following.reached() ? 0.0 : following.gap();
        if (index >= following.size()) return left;
        left += Math.hypot(following.x()[index] - position.x, following.z()[index] - position.z);
        for (int i = index + 1; i < following.size(); i++) {
            left += Math.hypot(following.x()[i] - following.x()[i - 1], following.z()[i] - following.z()[i - 1]);
        }
        return left;
    }

    /**
     * The point of the route being headed for and how many it has, then how far short of the goal
     * the route ends when it does not reach it; for traces.
     */
    @Nonnull
    public String progress() {
        NavSearch.Route following = route;
        if (following == null) return "-";
        String points = index + "/" + following.size();
        return following.reached() ? points : points + "~" + Math.round(following.gap());
    }

    /**
     * Asks the map for the walk to {@code finalTarget} when it has not been asked, the walker has
     * come a long way, or the goal has moved; then takes up the latest answer.
     */
    private void ask(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, double remaining, @Nonnull Routes routes) {
        if (!asked || horizontal(askFrom, position) > REANCHOR_DISTANCE || goalMoved(finalTarget, remaining)) {
            // The route in hand is walked on while the next is found, but only if it leads to about
            // the same place. One kept from before a stretch walked without it (beside the goal, or
            // straight for it) may lead somewhere the walker left long ago.
            if (route != null && horizontal(routeFor, finalTarget) > Math.max(NEAR_DISTANCE, 2.0 * allowedGoalMove(remaining))) {
                route = null;
                hasLeg = false;
            }
            askFrom.set(position);
            askGoal.set(finalTarget);
            asked = true;
        }
        NavSearch.Route latest = routes.route(askFrom, askGoal);
        if (latest != null && latest != route) {
            route = latest;
            routeFor.set(askGoal);
            index = nearestStretch(latest, position);
            hasLeg = false;
        }
    }

    /**
     * Whether the map's route to a goal in plain walk is quicker than the straight line to it: a
     * way round by a street beats a crossing of slow grass. Both are priced from where the route
     * was asked. While no route is in hand, the straight line it is.
     */
    private boolean routeBeatsStraight(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, double remaining,
                                       @Nonnull Routes routes) {
        ask(position, finalTarget, remaining, routes);
        NavSearch.Route candidate = route;
        if (candidate == null || !candidate.reached() || horizontal(routeFor, finalTarget) > NEAR_GOAL_MOVE) return false;
        if (candidate != pricedRoute || horizontal(pricedFrom, askFrom) > 1e-6) {
            pricedRoute = candidate;
            pricedFrom.set(askFrom);
            pricedStraight = routes.lineCost(askFrom, routeFor);
        }
        return !Double.isNaN(pricedStraight) && candidate.cost() < pricedStraight * (1.0 - ROUTE_SAVING);
    }

    private boolean clearStraight(@Nonnull Vector3d position, @Nonnull Vector3d finalTarget, long now,
                                  @Nonnull Routes routes, boolean roughToo) {
        if (now - directAtMs >= DIRECT_TTL_MS || roughToo != directRoughToo
                || horizontal(directFrom, position) > DIRECT_MOVE || horizontal(directTo, finalTarget) > DIRECT_MOVE) {
            directAtMs = now;
            directRoughToo = roughToo;
            directFrom.set(position);
            directTo.set(finalTarget);
            direct = routes.clearWalk(position, finalTarget, roughToo);
            directCouldDetour = direct && !Double.isNaN(routes.lineCost(position, finalTarget));
        }
        return direct;
    }

    /** The further off the goal, the further it may move before the route is asked for again. */
    private boolean goalMoved(@Nonnull Vector3d finalTarget, double remaining) {
        return horizontal(askGoal, finalTarget) > allowedGoalMove(remaining);
    }

    private static double allowedGoalMove(double remaining) {
        return remaining > 192.0 ? 16.0 : remaining > DIRECT_DISTANCE ? 4.0 : NEAR_GOAL_MOVE;
    }

    private void advance(@Nonnull NavSearch.Route following, @Nonnull Vector3d position, long now, @Nonnull Routes routes) {
        while (index < following.size()) {
            double dx = position.x - following.x()[index], dz = position.z - following.z()[index];
            double distance = Math.sqrt(dx * dx + dz * dz);
            // Near enough a point counts as reached only when heading on for the next one from here
            // is no slower than going by the point: taken early at a street's bend, the straight line
            // on cut the grass inside the corner, where a caravan dropped to field pace.
            if (distance <= POINT_REACHED && (distance <= POINT_PASSED || index + 1 >= following.size()
                    || passedPoint(following, position) || nextNoSlower(following, position, routes))) {
                index++;
                continue;
            }
            // Nearly at a corner with the next point in plain walk: turn for it now, unless the cut
            // crosses slower ground than the way by the corner (grass beside a street's bend).
            if (distance <= CORNER_CUT_DISTANCE && index + 1 < following.size() && !following.breaking()[index]
                    && now - cornerCheckedAtMs >= CORNER_CHECK_MS) {
                cornerCheckedAtMs = now;
                probe.set(following.x()[index + 1], position.y, following.z()[index + 1]);
                if (routes.clearWalk(position, probe, false) && cutNoSlower(following, position, routes)) {
                    index++;
                    continue;
                }
            }
            return;
        }
    }

    /** {@link #cutNoSlower} for the point after the current one. */
    private boolean nextNoSlower(@Nonnull NavSearch.Route following, @Nonnull Vector3d position, @Nonnull Routes routes) {
        probe.set(following.x()[index + 1], position.y, following.z()[index + 1]);
        return cutNoSlower(following, position, routes);
    }

    /** Whether the walker is already beyond the current point along the stretch that leads to it. */
    private boolean passedPoint(@Nonnull NavSearch.Route following, @Nonnull Vector3d position) {
        double ax = index == 0 ? askFrom.x : following.x()[index - 1], az = index == 0 ? askFrom.z : following.z()[index - 1];
        double bx = following.x()[index], bz = following.z()[index];
        double dx = bx - ax, dz = bz - az;
        return (position.x - bx) * dx + (position.z - bz) * dz >= 0.0;
    }

    /** Whether going straight for the point after the next ({@link #probe}) is no slower than by the next. */
    private boolean cutNoSlower(@Nonnull NavSearch.Route following, @Nonnull Vector3d position, @Nonnull Routes routes) {
        double cut = routes.lineCost(position, probe);
        if (Double.isNaN(cut)) return true;
        corner.set(following.x()[index], position.y, following.z()[index]);
        double round = priced(routes, position, corner) + priced(routes, corner, probe);
        return cut <= round * (1.0 + CORNER_COST_SLACK) + 1e-3;
    }

    /** {@link Routes#lineCost}, or the plain distance where no quicker ground lies near (open ground costs 1 a block). */
    private static double priced(@Nonnull Routes routes, @Nonnull Vector3d from, @Nonnull Vector3d to) {
        double cost = routes.lineCost(from, to);
        return Double.isNaN(cost) ? horizontal(from, to) : cost;
    }

    /** The stretch of the route the walker is nearest to, as the index of the point it ends at. */
    private int nearestStretch(@Nonnull NavSearch.Route following, @Nonnull Vector3d position) {
        int best = 0;
        double bestDistance = Double.MAX_VALUE;
        for (int i = 0; i < following.size(); i++) {
            double distance = distanceToStretch(following, i, position);
            if (distance < bestDistance - 1e-6) {
                bestDistance = distance;
                best = i;
            }
        }
        return best;
    }

    /** Distance from the walker to the stretch ending at point {@code i} (starting where the route was asked from). */
    private double distanceToStretch(@Nonnull NavSearch.Route following, int i, @Nonnull Vector3d position) {
        double ax = i == 0 ? askFrom.x : following.x()[i - 1], az = i == 0 ? askFrom.z : following.z()[i - 1];
        double bx = following.x()[i], bz = following.z()[i];
        double dx = bx - ax, dz = bz - az, lengthSq = dx * dx + dz * dz;
        double t = lengthSq < 1e-9 ? 0.0 : Math.max(0.0, Math.min(1.0, ((position.x - ax) * dx + (position.z - az) * dz) / lengthSq));
        return Math.hypot(position.x - (ax + dx * t), position.z - (az + dz * t));
    }

    /** A long straight stretch is walked in legs, so each of the engine's searches stays short. */
    @Nonnull
    private Vector3d legTarget(@Nonnull Vector3d position, @Nonnull Vector3d point, double legDistance) {
        double remaining = horizontal(position, point);
        if (legDistance <= 0.0 || remaining <= legDistance * 1.5) {
            hasLeg = false;
            return point;
        }
        if (!hasLeg || horizontal(legFor, point) > 1.0 || horizontal(position, leg) <= legDistance * ADVANCE_FRACTION) {
            double scale = legDistance / remaining;
            leg.set(position.x + (point.x - position.x) * scale, position.y, position.z + (point.z - position.z) * scale);
            legFor.set(point);
            hasLeg = true;
        }
        return leg;
    }

    private static double horizontal(@Nonnull Vector3d a, @Nonnull Vector3d b) {
        double dx = a.x - b.x, dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }
}
