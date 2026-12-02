package util.pathfinding;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Plans a road between two settlements over a surveyed corridor: A* over a coarse surface grid
 * that follows contours, crosses deep water and known bridges only along a bridge, and keeps clear of other
 * settlements, then smooths the path, sways it gently and lays out a worn trail with a thin attached rim.
 *
 * <p>Pure: it reads only {@link RoadTerrain}, so it runs off the world thread and in unit tests.
 */
public final class RoadRoutePlanner {
    /** Blocks per routing grid cell. */
    public static final int CELL = 4;
    /** Spacing of the network waypoints units follow. */
    public static final double WAYPOINT_SPACING = 8.0;
    /** Columns within this distance of the centre line are road; ~6 blocks wide. */
    static final double HALF_WIDTH = 3.0;
    /** Columns this close to the centre line are always paved; only the outer rim can be skipped. */
    static final double CORE_WIDTH = 2.4;
    /** Share of rim columns that are paved; the others stay as the surrounding ground. */
    static final int EDGE_KEEP_PERCENT = 82;
    /** Ground steps taller than this between neighbouring columns are cliffs. */
    static final int MAX_STEP = 2;
    private static final double SLOPE_COST = 12.0;
    private static final double STEP_COST = 3.0;
    private static final double FOREST_FACTOR = 1.3;
    /** Cost of a cliff stair per block climbed along it, against plain level walking. */
    static final double STAIR_FACTOR = 1.5;
    /**
     * Wading is costly: a wet stretch is left unpaved, so a road fords a shallow river only when no
     * bridge lies within a short detour.
     */
    private static final double WET_FACTOR = 3.0;
    private static final int SMOOTHING_PASSES = 3;
    private static final double SWAY_AMPLITUDE = 1.4;
    private static final double SWAY_TAPER = 10.0;

    public enum Failure { TOO_LONG, RIVER, NO_ROUTE }

    /** Axis-aligned block rectangle, inclusive. */
    public record Area(int minX, int minZ, int maxX, int maxZ) {
        /** Contains no column: a gated settlement is never walked through. */
        public static final Area NONE = new Area(1, 1, 0, 0);

        public boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    /**
     * A spot just outside a settlement gate where the road may start or end ({@code x, z}, off
     * settlement ground), and the doorstep in front of the gate it runs straight on to. The
     * approach between them crosses settlement ground and is paved anyway.
     */
    public record Gate(double x, double z, double doorX, double doorZ) {
        public Gate(double x, double z) {
            this(x, z, x, z);
        }
    }

    /**
     * Cliff stairs a road may climb: straight from the foot {@code (ax, az)} at walking height
     * {@code ay} to the landing {@code (bx, bz)} at {@code by}, crossed only along the flight like a
     * bridge and never paved; {@code halfWidth} how far the steps reach either side of the line.
     */
    public record Flight(double ax, double az, double ay, double bx, double bz, double by, double halfWidth) {}

    /**
     * @param fromArea footprint of the starting settlement; walked through but never paved
     *                 ({@link Area#NONE} when the road starts at one of its gates)
     * @param maxLength hard cap on the road length in blocks
     * @param corridorHalfWidth how far the route may stray from the straight line
     * @param seed stable per road, so the worn edge and sway never change once planned
     * @param fromGates where the road may start; empty starts at the banner {@code fromX/fromZ}
     * @param toGates where the road may end; empty ends at the banner {@code toX/toZ}
     * @param fromPlaza for a start without gates, the plaza the road runs straight in to across
     *                  {@code fromArea}, paved up to its edge; {@link Area#NONE} leaves the
     *                  settlement unpaved
     * @param toPlaza as {@code fromPlaza}, for the end
     * @param flights cliff stairs the road may climb
     */
    public record Request(int fromX, int fromZ, int toX, int toZ,
                          @Nonnull Area fromArea, @Nonnull Area toArea,
                          @Nonnull List<RiverBridges.Bridge> bridges,
                          int maxLength, int corridorHalfWidth, long seed,
                          @Nonnull List<Gate> fromGates, @Nonnull List<Gate> toGates,
                          @Nonnull Area fromPlaza, @Nonnull Area toPlaza, @Nonnull List<Flight> flights) {
        public Request {
            bridges = List.copyOf(bridges);
            fromGates = List.copyOf(fromGates);
            toGates = List.copyOf(toGates);
            flights = List.copyOf(flights);
        }

        public Request(int fromX, int fromZ, int toX, int toZ, @Nonnull Area fromArea, @Nonnull Area toArea,
                       @Nonnull List<RiverBridges.Bridge> bridges, int maxLength, int corridorHalfWidth, long seed,
                       @Nonnull List<Gate> fromGates, @Nonnull List<Gate> toGates, @Nonnull Area fromPlaza, @Nonnull Area toPlaza) {
            this(fromX, fromZ, toX, toZ, fromArea, toArea, bridges, maxLength, corridorHalfWidth, seed, fromGates, toGates,
                    fromPlaza, toPlaza, List.of());
        }

        public Request(int fromX, int fromZ, int toX, int toZ, @Nonnull Area fromArea, @Nonnull Area toArea,
                       @Nonnull List<RiverBridges.Bridge> bridges, int maxLength, int corridorHalfWidth, long seed,
                       @Nonnull List<Gate> fromGates, @Nonnull List<Gate> toGates) {
            this(fromX, fromZ, toX, toZ, fromArea, toArea, bridges, maxLength, corridorHalfWidth, seed, fromGates, toGates,
                    Area.NONE, Area.NONE);
        }

        public Request(int fromX, int fromZ, int toX, int toZ, @Nonnull Area fromArea, @Nonnull Area toArea,
                       @Nonnull List<RiverBridges.Bridge> bridges, int maxLength, int corridorHalfWidth, long seed) {
            this(fromX, fromZ, toX, toZ, fromArea, toArea, bridges, maxLength, corridorHalfWidth, seed, List.of(), List.of());
        }

        @Nonnull
        public Request withBridges(@Nonnull List<RiverBridges.Bridge> found) {
            return new Request(fromX, fromZ, toX, toZ, fromArea, toArea, found, maxLength, corridorHalfWidth, seed,
                    fromGates, toGates, fromPlaza, toPlaza, flights);
        }

        @Nonnull
        public Request withFlights(@Nonnull List<Flight> found) {
            return new Request(fromX, fromZ, toX, toZ, fromArea, toArea, bridges, maxLength, corridorHalfWidth, seed,
                    fromGates, toGates, fromPlaza, toPlaza, found);
        }

        public boolean inCorridor(double x, double z) {
            return corridorDistance(fromX + 0.5, fromZ + 0.5, toX + 0.5, toZ + 0.5, x, z) <= corridorHalfWidth;
        }
    }

    /** A point on the road; {@code bridge} when the stretch leading to it crosses a bridge deck or climbs cliff stairs. */
    public record Point(double x, double y, double z, double s, boolean bridge) {}

    /** A column to pave and its distance {@code s} along the road. */
    public record Cell(int x, int z, double s) {}

    /**
     * @param route centre line at ~1 block spacing
     * @param waypoints centre line at ~{@link #WAYPOINT_SPACING} spacing, always keeping bridge ends
     * @param cells columns to pave, ordered along the road
     * @param chargedLength road length that is new (not bridge, not reused, not inside a settlement)
     */
    public record Plan(@Nonnull List<Point> route, @Nonnull List<Point> waypoints, @Nonnull List<Cell> cells,
                       double length, int chargedLength, int reusedLength, int bridgesUsed) {}

    /** Either a plan, or a failure with the column that explains it (the blocking river). */
    public record Result(@Nullable Plan plan, @Nullable Failure failure, int failX, int failZ) {
        static Result failed(@Nonnull Failure failure, int x, int z) {
            return new Result(null, failure, x, z);
        }
    }

    private RoadRoutePlanner() {}

    @Nonnull
    public static Result plan(@Nonnull RoadTerrain terrain, @Nonnull Request request) {
        double straight = Math.hypot(request.toX() - request.fromX(), request.toZ() - request.fromZ());
        if (straight > request.maxLength()) {
            return Result.failed(Failure.TOO_LONG, request.toX(), request.toZ());
        }
        Search search = new Search(terrain, request);
        List<Search.Step> steps = search.run();
        if (steps == null) {
            int[] river = firstRiver(terrain, request);
            return river != null
                    ? Result.failed(Failure.RIVER, river[0], river[1])
                    : Result.failed(Failure.NO_ROUTE, request.toX(), request.toZ());
        }
        Plan plan = layOut(terrain, request, steps);
        if (plan.length() > request.maxLength()) {
            return Result.failed(Failure.TOO_LONG, request.toX(), request.toZ());
        }
        return new Result(plan, null, 0, 0);
    }

    /** Distance from {@code (x, z)} to the segment {@code a → b}. */
    public static double corridorDistance(double ax, double az, double bx, double bz, double x, double z) {
        double dx = bx - ax, dz = bz - az;
        double lengthSq = dx * dx + dz * dz;
        double t = lengthSq <= 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (z - az) * dz) / lengthSq));
        return Math.hypot(x - (ax + dx * t), z - (az + dz * t));
    }

    /** First deep-water column on the straight line between the settlements, or null. */
    @Nullable
    static int[] firstRiver(@Nonnull RoadTerrain terrain, @Nonnull Request request) {
        double dx = request.toX() - request.fromX(), dz = request.toZ() - request.fromZ();
        int steps = (int) Math.ceil(Math.hypot(dx, dz));
        for (int i = 0; i <= steps; i++) {
            double t = steps == 0 ? 0 : (double) i / steps;
            int x = (int) Math.floor(request.fromX() + 0.5 + dx * t);
            int z = (int) Math.floor(request.fromZ() + 0.5 + dz * t);
            if (request.fromArea().contains(x, z) || request.toArea().contains(x, z)) continue;
            if (terrain.waterDepth(x, z) >= RiverBridges.RIVER_DEPTH) return new int[]{x, z};
        }
        return null;
    }

    // ── A* ──

    private static final class Search {
        record Step(double x, double z, boolean bridge) {}

        private record Special(double x, double z, int partner, double bridgeLength) {}

        private record Entry(long key, double f) {}

        private final RoadTerrain terrain;
        private final Request request;
        private final List<Special> specials = new ArrayList<>();
        private final Map<Long, List<Integer>> specialsByCell = new HashMap<>();
        private final Map<Long, Double> best = new HashMap<>();
        private final Map<Long, Long> cameFrom = new HashMap<>();
        private final Map<Long, Boolean> viaBridge = new HashMap<>();
        /** Banner or gate ends; the search starts from all of them and stops at the first goal reached. */
        private final List<Integer> starts = new ArrayList<>();
        private final Set<Integer> goals = new HashSet<>();

        Search(@Nonnull RoadTerrain terrain, @Nonnull Request request) {
            this.terrain = terrain;
            this.request = request;
            if (request.fromGates().isEmpty()) starts.add(addSpecial(request.fromX() + 0.5, request.fromZ() + 0.5, -1, 0));
            for (Gate gate : request.fromGates()) starts.add(addSpecial(gate.x(), gate.z(), -1, 0));
            if (request.toGates().isEmpty()) goals.add(addSpecial(request.toX() + 0.5, request.toZ() + 0.5, -1, 0));
            for (Gate gate : request.toGates()) goals.add(addSpecial(gate.x(), gate.z(), -1, 0));
            for (RiverBridges.Bridge bridge : request.bridges()) {
                if (!request.inCorridor(bridge.ax(), bridge.az()) || !request.inCorridor(bridge.bx(), bridge.bz())) {
                    continue;
                }
                double length = Math.hypot(bridge.bx() - bridge.ax(), bridge.bz() - bridge.az());
                int a = specials.size();
                specials.add(new Special(bridge.ax(), bridge.az(), a + 1, length));
                specials.add(new Special(bridge.bx(), bridge.bz(), a, length));
                attach(a);
                attach(a + 1);
            }
            for (Flight flight : request.flights()) {
                if (!request.inCorridor(flight.ax(), flight.az()) || !request.inCorridor(flight.bx(), flight.bz())) continue;
                // A climb costs like the steep grade it is, but far less than going round the cliff.
                double length = Math.hypot(flight.bx() - flight.ax(), flight.bz() - flight.az()) * STAIR_FACTOR;
                int a = specials.size();
                specials.add(new Special(flight.ax(), flight.az(), a + 1, length));
                specials.add(new Special(flight.bx(), flight.bz(), a, length));
                attach(a);
                attach(a + 1);
            }
        }

        private int addSpecial(double x, double z, int partner, double length) {
            int index = specials.size();
            specials.add(new Special(x, z, partner, length));
            attach(index);
            return index;
        }

        private void attach(int index) {
            Special special = specials.get(index);
            int cx = Math.floorDiv((int) Math.floor(special.x()), CELL);
            int cz = Math.floorDiv((int) Math.floor(special.z()), CELL);
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    specialsByCell.computeIfAbsent(cellKey(cx + ox, cz + oz), k -> new ArrayList<>()).add(index);
                }
            }
        }

        private static long cellKey(int cx, int cz) {
            return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
        }

        private static long specialKey(int index) {
            return Long.MIN_VALUE + index;
        }

        private boolean isSpecial(long key) {
            return key >= Long.MIN_VALUE && key < Long.MIN_VALUE + specials.size();
        }

        private double x(long key) {
            return isSpecial(key) ? specials.get((int) (key - Long.MIN_VALUE)).x() : (int) (key >> 32) * CELL + CELL / 2 + 0.5;
        }

        private double z(long key) {
            return isSpecial(key) ? specials.get((int) (key - Long.MIN_VALUE)).z() : (int) key * CELL + CELL / 2 + 0.5;
        }

        /** Straight-line distance to the nearest goal; no stretch costs less than its length. */
        private double heuristic(long key) {
            double x = x(key), z = z(key), nearest = Double.POSITIVE_INFINITY;
            for (int goal : goals) {
                Special special = specials.get(goal);
                nearest = Math.min(nearest, Math.hypot(x - special.x(), z - special.z()));
            }
            return nearest;
        }

        private boolean isGoal(long key) {
            return isSpecial(key) && goals.contains((int) (key - Long.MIN_VALUE));
        }

        @Nullable
        List<Step> run() {
            PriorityQueue<Entry> open = new PriorityQueue<>((a, b) -> Double.compare(a.f(), b.f()));
            for (int start : starts) {
                long startKey = specialKey(start);
                best.put(startKey, 0.0);
                open.add(new Entry(startKey, heuristic(startKey)));
            }
            while (!open.isEmpty()) {
                Entry entry = open.poll();
                long key = entry.key();
                double g = best.get(key);
                if (entry.f() > g + heuristic(key) + 1e-9) {
                    continue; // stale queue entry
                }
                if (isGoal(key)) {
                    return path(key);
                }
                for (long next : neighbours(key)) {
                    boolean bridge = isBridgeEdge(key, next);
                    double cost = bridge ? bridgeLength(key) : edgeCost(key, next);
                    if (!Double.isFinite(cost)) continue;
                    double candidate = g + cost;
                    Double known = best.get(next);
                    if (known != null && known <= candidate) continue;
                    best.put(next, candidate);
                    cameFrom.put(next, key);
                    viaBridge.put(next, bridge);
                    open.add(new Entry(next, candidate + heuristic(next)));
                }
            }
            return null;
        }

        @Nonnull
        private List<Long> neighbours(long key) {
            List<Long> result = new ArrayList<>(12);
            if (isSpecial(key)) {
                int index = (int) (key - Long.MIN_VALUE);
                Special special = specials.get(index);
                int cx = Math.floorDiv((int) Math.floor(special.x()), CELL);
                int cz = Math.floorDiv((int) Math.floor(special.z()), CELL);
                for (int ox = -1; ox <= 1; ox++) {
                    for (int oz = -1; oz <= 1; oz++) {
                        result.add(cellKey(cx + ox, cz + oz));
                    }
                }
                if (special.partner() >= 0) result.add(specialKey(special.partner()));
                if (starts.contains(index)) {
                    for (int goal : goals) result.add(specialKey(goal));
                }
                return result;
            }
            int cx = (int) (key >> 32);
            int cz = (int) key;
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (ox != 0 || oz != 0) result.add(cellKey(cx + ox, cz + oz));
                }
            }
            List<Integer> attached = specialsByCell.get(key);
            if (attached != null) {
                for (int index : attached) result.add(specialKey(index));
            }
            return result;
        }

        private boolean isBridgeEdge(long from, long to) {
            if (!isSpecial(from) || !isSpecial(to)) return false;
            return specials.get((int) (from - Long.MIN_VALUE)).partner() == (int) (to - Long.MIN_VALUE);
        }

        private double bridgeLength(long from) {
            return specials.get((int) (from - Long.MIN_VALUE)).bridgeLength();
        }

        /** Walking cost of a straight stretch, or infinity when it meets a cliff, river or settlement. */
        private double edgeCost(long from, long to) {
            double ax = x(from), az = z(from), bx = x(to), bz = z(to);
            double distance = Math.hypot(bx - ax, bz - az);
            if (distance <= 0) return 0;
            int samples = (int) Math.ceil(distance);
            int previousY = RoadTerrain.UNKNOWN;
            int maxStep = 0;
            boolean wet = false;
            int firstY = RoadTerrain.UNKNOWN, lastY = RoadTerrain.UNKNOWN;
            for (int i = 0; i <= samples; i++) {
                double t = (double) i / samples;
                int x = (int) Math.floor(ax + (bx - ax) * t);
                int z = (int) Math.floor(az + (bz - az) * t);
                if (request.fromArea().contains(x, z) || request.toArea().contains(x, z)) {
                    previousY = RoadTerrain.UNKNOWN;
                    continue;
                }
                if (!request.inCorridor(x + 0.5, z + 0.5)) return Double.POSITIVE_INFINITY;
                int y = terrain.groundY(x, z);
                if (y == RoadTerrain.UNKNOWN || terrain.blocked(x, z) || terrain.nearLargeNode(x, z)) {
                    return Double.POSITIVE_INFINITY;
                }
                // A bridge is crossed only along its own edge; the grid steps on or off it at its ends.
                if (terrain.bridgeDeck(x, z) && !atSpecial(from, x, z) && !atSpecial(to, x, z)) {
                    return Double.POSITIVE_INFINITY;
                }
                int water = terrain.waterDepth(x, z);
                if (water >= RiverBridges.RIVER_DEPTH) return Double.POSITIVE_INFINITY;
                wet |= water > 0;
                if (previousY != RoadTerrain.UNKNOWN) maxStep = Math.max(maxStep, Math.abs(y - previousY));
                previousY = y;
                if (firstY == RoadTerrain.UNKNOWN) firstY = y;
                lastY = y;
            }
            if (maxStep > MAX_STEP) return Double.POSITIVE_INFINITY;
            double grade = firstY == RoadTerrain.UNKNOWN ? 0 : Math.abs(lastY - firstY) / distance;
            double factor = 1.0 + SLOPE_COST * grade * grade + (maxStep >= MAX_STEP ? STEP_COST : 0);
            // Existing roads cost the same as open ground: a road heads straight for its
            // destination rather than detouring along roads through other settlements.
            int endX = (int) Math.floor(bx), endZ = (int) Math.floor(bz);
            if (terrain.forest(endX, endZ)) factor *= FOREST_FACTOR;
            if (wet) factor *= WET_FACTOR;
            return distance * factor;
        }

        /** Whether {@code key} is a bridge end, gate or banner standing on column {@code (x, z)}. */
        private boolean atSpecial(long key, int x, int z) {
            return isSpecial(key) && (int) Math.floor(x(key)) == x && (int) Math.floor(z(key)) == z;
        }

        @Nonnull
        private List<Step> path(long goalKey) {
            List<Step> reversed = new ArrayList<>();
            long key = goalKey;
            while (true) {
                reversed.add(new Step(x(key), z(key), Boolean.TRUE.equals(viaBridge.get(key))));
                Long previous = cameFrom.get(key);
                if (previous == null) break;
                key = previous;
            }
            List<Step> steps = new ArrayList<>(reversed.size());
            for (int i = reversed.size() - 1; i >= 0; i--) steps.add(reversed.get(i));
            return steps;
        }
    }

    // ── Smoothing, sway and paving layout ──

    @Nonnull
    private static Plan layOut(@Nonnull RoadTerrain terrain, @Nonnull Request request, @Nonnull List<Search.Step> steps) {
        // Split into land runs at each bridge crossing; bridges stay straight.
        List<List<double[]>> runs = new ArrayList<>();
        List<double[]> current = new ArrayList<>();
        current.add(new double[]{steps.get(0).x(), steps.get(0).z()});
        for (int i = 1; i < steps.size(); i++) {
            Search.Step step = steps.get(i);
            if (step.bridge()) {
                runs.add(current);
                current = new ArrayList<>();
            }
            current.add(new double[]{step.x(), step.z()});
        }
        runs.add(current);

        java.util.Random random = new java.util.Random(request.seed());
        double phaseA = random.nextDouble() * Math.PI * 2;
        double phaseB = random.nextDouble() * Math.PI * 2;

        List<Point> route = new ArrayList<>();
        double s = 0;
        int bridges = 0;
        for (int r = 0; r < runs.size(); r++) {
            List<double[]> line = shape(terrain, request, runs.get(r), phaseA, phaseB, s);
            for (int i = 0; i < line.size(); i++) {
                double[] p = line.get(i);
                boolean bridge = r > 0 && i == 0;
                if (!route.isEmpty()) {
                    Point last = route.get(route.size() - 1);
                    double gap = Math.hypot(p[0] - last.x(), p[1] - last.z());
                    if (bridge) {
                        // Walk the deck straight at 1-block spacing.
                        bridges++;
                        int pieces = Math.max(1, (int) Math.ceil(gap));
                        double deckY = deckY(terrain, request, last, p);
                        Flight flight = flightBetween(request, last, p);
                        for (int k = 1; k < pieces; k++) {
                            double t = (double) k / pieces;
                            double y = flight == null ? deckY : climbY(flight, last.x() + (p[0] - last.x()) * t, last.z() + (p[1] - last.z()) * t);
                            route.add(new Point(last.x() + (p[0] - last.x()) * t, y,
                                    last.z() + (p[1] - last.z()) * t, s + gap * t, true));
                        }
                    }
                    s += gap;
                }
                route.add(new Point(p[0], surfaceY(terrain, p[0], p[1]), p[1], s, bridge));
            }
        }

        // Run straight on from the chosen gates' road ends to their doorsteps.
        Gate head = gateAt(request.fromGates(), steps.get(0));
        int headPoints = 0;
        if (head != null) {
            Point start = route.get(0);
            double length = Math.hypot(start.x() - head.doorX(), start.z() - head.doorZ());
            List<Point> approach = approach(head.doorX(), head.doorZ(), start, length, true);
            for (int i = 0; i < route.size(); i++) {
                Point p = route.get(i);
                route.set(i, new Point(p.x(), p.y(), p.z(), p.s() + length, p.bridge()));
            }
            route.addAll(0, approach);
            headPoints = approach.size();
            s += length;
        }
        Gate tail = gateAt(request.toGates(), steps.get(steps.size() - 1));
        int tailPoints = 0;
        if (tail != null) {
            Point end = route.get(route.size() - 1);
            double length = Math.hypot(end.x() - tail.doorX(), end.z() - tail.doorZ());
            List<Point> approach = approach(tail.doorX(), tail.doorZ(), end, length, false);
            route.addAll(approach);
            tailPoints = approach.size();
            s += length;
        }

        // A gateless end runs straight in from its settlement's edge to the plaza instead.
        if (head == null && request.fromGates().isEmpty() && !request.fromPlaza().equals(Area.NONE)) {
            double before = route.get(route.size() - 1).s();
            headPoints = plazaHead(terrain, route, request.fromArea(), request.fromPlaza(),
                    request.fromX() + 0.5, request.fromZ() + 0.5);
            s += route.get(route.size() - 1).s() - before;
        }
        if (tail == null && request.toGates().isEmpty() && !request.toPlaza().equals(Area.NONE)) {
            double before = route.get(route.size() - 1).s();
            tailPoints = plazaTail(terrain, route, request.toArea(), request.toPlaza(),
                    request.toX() + 0.5, request.toZ() + 0.5);
            s += route.get(route.size() - 1).s() - before;
        }

        List<Cell> cells = new ArrayList<>();
        int[] reuse = new int[1];
        int charged = rasterize(terrain, request, route, headPoints, tailPoints, cells, reuse);
        return new Plan(List.copyOf(route), waypoints(route), List.copyOf(cells), s, charged, reuse[0], bridges);
    }

    /** The gate whose road end the search started or stopped at, or null for a banner end. */
    @Nullable
    private static Gate gateAt(@Nonnull List<Gate> gates, @Nonnull Search.Step step) {
        for (Gate gate : gates) {
            if (near(gate.x(), gate.z(), step.x(), step.z())) return gate;
        }
        return null;
    }

    /**
     * Straight 1-block points between a doorstep and the road end {@code end}, level with the road
     * end. Leading the road ({@code before}) they run door → end, excluding the end; trailing it
     * they run end → door, excluding the end.
     */
    @Nonnull
    private static List<Point> approach(double doorX, double doorZ, @Nonnull Point end, double length, boolean before) {
        List<Point> out = new ArrayList<>();
        if (length < 1e-6) return out;
        int pieces = Math.max(1, (int) Math.ceil(length));
        for (int k = 0; k < pieces; k++) {
            double t = (double) k / pieces;
            if (before) {
                out.add(new Point(doorX + (end.x() - doorX) * t, end.y(), doorZ + (end.z() - doorZ) * t, length * t, false));
            } else {
                double u = (double) (k + 1) / pieces;
                out.add(new Point(end.x() + (doorX - end.x()) * u, end.y(), end.z() + (doorZ - end.z()) * u,
                        end.s() + length * u, false));
            }
        }
        return out;
    }

    /**
     * Replaces the route's leading points inside the gateless start's {@code area} with a straight
     * run from the edge of its {@code plaza} (towards the banner {@code bannerX/bannerZ}) out to the
     * first point outside, re-measuring {@code s} along the whole route. Returns the run's point
     * count; 0 leaves the route as it was.
     */
    private static int plazaHead(@Nonnull RoadTerrain terrain, @Nonnull List<Point> route, @Nonnull Area area,
                                 @Nonnull Area plaza, double bannerX, double bannerZ) {
        int exit = 0;
        while (exit < route.size() && inside(area, route.get(exit))) exit++;
        if (exit == 0 || exit == route.size() || anyBridge(route, 0, exit + 1)) return 0;
        Point out = route.get(exit);
        double[] edge = plazaEdge(plaza, out.x(), out.z(), bannerX, bannerZ);
        double length = Math.hypot(out.x() - edge[0], out.z() - edge[1]);
        if (length < 1e-6) return 0;
        double shift = length - out.s();
        List<Point> run = straightRun(terrain, edge[0], edge[1], out, length, true);
        route.subList(0, exit).clear();
        for (int i = 0; i < route.size(); i++) {
            Point p = route.get(i);
            route.set(i, new Point(p.x(), p.y(), p.z(), p.s() + shift, p.bridge()));
        }
        route.addAll(0, run);
        return run.size();
    }

    /** As {@link #plazaHead}, for the trailing points inside the gateless end's {@code area}. */
    private static int plazaTail(@Nonnull RoadTerrain terrain, @Nonnull List<Point> route, @Nonnull Area area,
                                 @Nonnull Area plaza, double bannerX, double bannerZ) {
        int last = route.size() - 1;
        while (last >= 0 && inside(area, route.get(last))) last--;
        if (last == route.size() - 1 || last < 0 || anyBridge(route, last, route.size())) return 0;
        Point out = route.get(last);
        double[] edge = plazaEdge(plaza, out.x(), out.z(), bannerX, bannerZ);
        double length = Math.hypot(out.x() - edge[0], out.z() - edge[1]);
        if (length < 1e-6) return 0;
        route.subList(last + 1, route.size()).clear();
        List<Point> run = straightRun(terrain, edge[0], edge[1], out, length, false);
        route.addAll(run);
        return run.size();
    }

    private static boolean inside(@Nonnull Area area, @Nonnull Point p) {
        return area.contains((int) Math.floor(p.x()), (int) Math.floor(p.z()));
    }

    private static boolean anyBridge(@Nonnull List<Point> route, int from, int to) {
        for (int i = from; i < to; i++) {
            if (route.get(i).bridge()) return true;
        }
        return false;
    }

    /**
     * Where the straight line from {@code (x, z)} towards the banner first meets the plaza: the
     * centre of the first plaza column it crosses, so the run ends against the plaza's edge.
     */
    @Nonnull
    private static double[] plazaEdge(@Nonnull Area plaza, double x, double z, double bannerX, double bannerZ) {
        double dx = bannerX - x, dz = bannerZ - z;
        double length = Math.hypot(dx, dz);
        int steps = Math.max(1, (int) Math.ceil(length * 4));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double px = x + dx * t, pz = z + dz * t;
            if (plaza.contains((int) Math.floor(px), (int) Math.floor(pz))) return new double[]{px, pz};
        }
        return new double[]{bannerX, bannerZ};
    }

    /**
     * Straight 1-block points between the plaza edge and the route point {@code out}, sloping from
     * the plaza's ground to {@code out}'s height. Leading the road ({@code before}) they run edge →
     * out, excluding {@code out}; trailing it they run out → edge, excluding {@code out}.
     */
    @Nonnull
    private static List<Point> straightRun(@Nonnull RoadTerrain terrain, double edgeX, double edgeZ,
                                           @Nonnull Point out, double length, boolean before) {
        double edgeY = surfaceY(terrain, edgeX, edgeZ);
        if (!Double.isFinite(edgeY)) edgeY = out.y();
        double outY = Double.isFinite(out.y()) ? out.y() : edgeY;
        List<Point> run = new ArrayList<>();
        int pieces = Math.max(1, (int) Math.ceil(length));
        for (int k = 0; k < pieces; k++) {
            if (before) {
                double t = (double) k / pieces;
                run.add(new Point(edgeX + (out.x() - edgeX) * t, edgeY + (outY - edgeY) * t,
                        edgeZ + (out.z() - edgeZ) * t, length * t, false));
            } else {
                double u = (double) (k + 1) / pieces;
                run.add(new Point(out.x() + (edgeX - out.x()) * u, outY + (edgeY - outY) * u,
                        out.z() + (edgeZ - out.z()) * u, out.s() + length * u, false));
            }
        }
        return run;
    }

    /** Smooths one land run and sways it; falls back to the raw path wherever smoothing would cut a corner badly. */
    @Nonnull
    private static List<double[]> shape(@Nonnull RoadTerrain terrain, @Nonnull Request request,
                                        @Nonnull List<double[]> raw, double phaseA, double phaseB, double startS) {
        List<double[]> smooth = raw;
        for (int pass = 0; pass < SMOOTHING_PASSES; pass++) smooth = chaikin(smooth);
        List<double[]> line = resample(smooth, 1.0);
        if (!allWalkable(terrain, request, raw, line)) line = resample(raw, 1.0);
        double length = 0;
        double[] arc = new double[line.size()];
        for (int i = 1; i < line.size(); i++) {
            length += Math.hypot(line.get(i)[0] - line.get(i - 1)[0], line.get(i)[1] - line.get(i - 1)[1]);
            arc[i] = length;
        }
        List<double[]> swayed = new ArrayList<>(line.size());
        for (int i = 0; i < line.size(); i++) {
            double[] p = line.get(i);
            double[] prev = line.get(Math.max(0, i - 1));
            double[] next = line.get(Math.min(line.size() - 1, i + 1));
            double dx = next[0] - prev[0], dz = next[1] - prev[1];
            double d = Math.hypot(dx, dz);
            double taper = Math.min(1.0, Math.min(arc[i], length - arc[i]) / SWAY_TAPER);
            double global = startS + arc[i];
            double offset = d <= 0 ? 0 : SWAY_AMPLITUDE * taper
                    * (0.6 * Math.sin(global / 48.0 * Math.PI * 2 + phaseA) + 0.4 * Math.sin(global / 23.0 * Math.PI * 2 + phaseB));
            double[] moved = {p[0] - dz / d * offset, p[1] + dx / d * offset};
            if (d > 0 && walkable(terrain, request, raw, moved[0], moved[1])
                    && (swayed.isEmpty() || stepOk(terrain, request, swayed.get(swayed.size() - 1), moved))) {
                swayed.add(moved);
            } else {
                swayed.add(p);
            }
        }
        return swayed;
    }

    @Nonnull
    static List<double[]> chaikin(@Nonnull List<double[]> points) {
        if (points.size() < 3) return points;
        List<double[]> out = new ArrayList<>(points.size() * 2);
        out.add(points.get(0));
        for (int i = 0; i < points.size() - 1; i++) {
            double[] a = points.get(i), b = points.get(i + 1);
            if (i > 0) out.add(new double[]{a[0] * 0.75 + b[0] * 0.25, a[1] * 0.75 + b[1] * 0.25});
            if (i < points.size() - 2) out.add(new double[]{a[0] * 0.25 + b[0] * 0.75, a[1] * 0.25 + b[1] * 0.75});
        }
        out.add(points.get(points.size() - 1));
        return out;
    }

    @Nonnull
    static List<double[]> resample(@Nonnull List<double[]> points, double spacing) {
        List<double[]> out = new ArrayList<>();
        out.add(points.get(0));
        double carried = 0;
        for (int i = 1; i < points.size(); i++) {
            double[] a = points.get(i - 1), b = points.get(i);
            double length = Math.hypot(b[0] - a[0], b[1] - a[1]);
            double at = spacing - carried;
            while (at < length) {
                double t = at / length;
                out.add(new double[]{a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t});
                at += spacing;
            }
            carried = length - (at - spacing);
        }
        double[] last = points.get(points.size() - 1);
        double[] tail = out.get(out.size() - 1);
        if (Math.hypot(last[0] - tail[0], last[1] - tail[1]) > 1e-6) out.add(last);
        return out;
    }

    private static boolean allWalkable(@Nonnull RoadTerrain terrain, @Nonnull Request request, @Nonnull List<double[]> run,
                                       @Nonnull List<double[]> line) {
        for (int i = 0; i < line.size(); i++) {
            double[] p = line.get(i);
            if (!walkable(terrain, request, run, p[0], p[1])) return false;
            if (i > 0 && !stepOk(terrain, request, line.get(i - 1), p)) return false;
        }
        return true;
    }

    /**
     * Whether a point of a land run may stand at {@code (px, pz)}: on known ground in the corridor,
     * clear of obstacles, deep water and (except at the run's own ends) a bridge deck, as the search's
     * stretches are.
     */
    private static boolean walkable(@Nonnull RoadTerrain terrain, @Nonnull Request request, @Nonnull List<double[]> run,
                                    double px, double pz) {
        int x = (int) Math.floor(px), z = (int) Math.floor(pz);
        if (request.fromArea().contains(x, z) || request.toArea().contains(x, z)) return true;
        return request.inCorridor(px, pz)
                && terrain.groundY(x, z) != RoadTerrain.UNKNOWN
                && !terrain.blocked(x, z)
                && !terrain.nearLargeNode(x, z)
                && terrain.waterDepth(x, z) < RiverBridges.RIVER_DEPTH
                && (!terrain.bridgeDeck(x, z) || atColumn(run.get(0), x, z) || atColumn(run.get(run.size() - 1), x, z));
    }

    /** Whether neighbouring points of a run climb no more than the search lets a stretch climb ({@link #MAX_STEP}). */
    private static boolean stepOk(@Nonnull RoadTerrain terrain, @Nonnull Request request, @Nonnull double[] a, @Nonnull double[] b) {
        int ax = (int) Math.floor(a[0]), az = (int) Math.floor(a[1]);
        int bx = (int) Math.floor(b[0]), bz = (int) Math.floor(b[1]);
        if (request.fromArea().contains(ax, az) || request.toArea().contains(ax, az)
                || request.fromArea().contains(bx, bz) || request.toArea().contains(bx, bz)) return true;
        int ay = terrain.groundY(ax, az), by = terrain.groundY(bx, bz);
        return ay == RoadTerrain.UNKNOWN || by == RoadTerrain.UNKNOWN || Math.abs(ay - by) <= MAX_STEP;
    }

    private static boolean atColumn(@Nonnull double[] p, int x, int z) {
        return (int) Math.floor(p[0]) == x && (int) Math.floor(p[1]) == z;
    }

    private static double surfaceY(@Nonnull RoadTerrain terrain, double px, double pz) {
        int y = terrain.groundY((int) Math.floor(px), (int) Math.floor(pz));
        return y == RoadTerrain.UNKNOWN ? Double.NaN : y + 1.0;
    }

    private static double deckY(@Nonnull RoadTerrain terrain, @Nonnull Request request,
                                @Nonnull Point from, @Nonnull double[] to) {
        for (RiverBridges.Bridge bridge : request.bridges()) {
            boolean ab = near(bridge.ax(), bridge.az(), from.x(), from.z()) && near(bridge.bx(), bridge.bz(), to[0], to[1]);
            boolean ba = near(bridge.bx(), bridge.bz(), from.x(), from.z()) && near(bridge.ax(), bridge.az(), to[0], to[1]);
            if (ab || ba) {
                // The deck arches above the banks; route the straight bridge stretch at the
                // bank walking height rather than the crown of the arch.
                double a = surfaceY(terrain, bridge.ax(), bridge.az());
                double b = surfaceY(terrain, bridge.bx(), bridge.bz());
                return Double.isFinite(a) && Double.isFinite(b) ? Math.max(a, b) : bridge.y();
            }
        }
        return Double.isNaN(from.y()) ? Double.NaN : from.y();
    }

    /** The cliff stairs the stretch {@code from → to} climbs (either way), or null. */
    @Nullable
    private static Flight flightBetween(@Nonnull Request request, @Nonnull Point from, @Nonnull double[] to) {
        for (Flight flight : request.flights()) {
            boolean ab = near(flight.ax(), flight.az(), from.x(), from.z()) && near(flight.bx(), flight.bz(), to[0], to[1]);
            boolean ba = near(flight.bx(), flight.bz(), from.x(), from.z()) && near(flight.ax(), flight.az(), to[0], to[1]);
            if (ab || ba) return flight;
        }
        return null;
    }

    /**
     * Walking height on a flight at {@code (x, z)}: the foot's until the first step, then one
     * block up per column, as the treads stand.
     */
    static double climbY(@Nonnull Flight flight, double x, double z) {
        double length = Math.hypot(flight.bx() - flight.ax(), flight.bz() - flight.az());
        if (length <= 0) return flight.by();
        double along = ((x - flight.ax()) * (flight.bx() - flight.ax()) + (z - flight.az()) * (flight.bz() - flight.az())) / length;
        int step = (int) Math.floor(along + 0.5);
        if (step <= 0) return flight.ay();
        return Math.min(flight.by(), flight.ay() + step);
    }

    private static boolean near(double ax, double az, double bx, double bz) {
        return Math.abs(ax - bx) < 1e-6 && Math.abs(az - bz) < 1e-6;
    }

    /**
     * Lays the ~6-wide trail along the land stretches; returns the charged length. The first
     * {@code headPoints} and last {@code tailPoints} route points are gate approaches or straight
     * runs in to a gateless settlement's plaza, paved across that settlement's own ground
     * (alongside them, never behind the doorstep or on the plaza).
     */
    private static int rasterize(@Nonnull RoadTerrain terrain, @Nonnull Request request,
                                 @Nonnull List<Point> route, int headPoints, int tailPoints,
                                 @Nonnull List<Cell> cells, @Nonnull int[] reused) {
        Map<Long, double[]> nearest = new HashMap<>();
        Set<Long> approach = new HashSet<>();
        int charged = 0;
        for (int i = 1; i < route.size(); i++) {
            Point a = route.get(i - 1), b = route.get(i);
            if (b.bridge()) continue;
            boolean approaching = i <= headPoints || i >= route.size() - tailPoints;
            int midX = (int) Math.floor((a.x() + b.x()) / 2), midZ = (int) Math.floor((a.z() + b.z()) / 2);
            boolean inside = request.fromArea().contains(midX, midZ) || request.toArea().contains(midX, midZ);
            if (!inside) {
                if (terrain.ownRoad(midX, midZ)) reused[0]++;
                else charged++;
            }
            double dx = b.x() - a.x(), dz = b.z() - a.z();
            double lengthSq = dx * dx + dz * dz;
            int minX = (int) Math.floor(Math.min(a.x(), b.x()) - HALF_WIDTH), maxX = (int) Math.floor(Math.max(a.x(), b.x()) + HALF_WIDTH);
            int minZ = (int) Math.floor(Math.min(a.z(), b.z()) - HALF_WIDTH), maxZ = (int) Math.floor(Math.max(a.z(), b.z()) + HALF_WIDTH);
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    double cx = x + 0.5, cz = z + 0.5;
                    double along = lengthSq <= 0 ? 0 : ((cx - a.x()) * dx + (cz - a.z()) * dz) / lengthSq;
                    double t = Math.max(0, Math.min(1, along));
                    double distance = Math.hypot(cx - (a.x() + dx * t), cz - (a.z() + dz * t));
                    if (distance > HALF_WIDTH) continue;
                    long key = columnKey(x, z);
                    if (approaching && along >= 0 && along <= 1) approach.add(key);
                    double[] known = nearest.get(key);
                    if (known == null || distance < known[0]) {
                        nearest.put(key, new double[]{distance, a.s() + (b.s() - a.s()) * t,
                                a.y() + (b.y() - a.y()) * t});
                    }
                }
            }
        }
        Map<Long, double[]> kept = new HashMap<>();
        for (Map.Entry<Long, double[]> entry : nearest.entrySet()) {
            int x = (int) (entry.getKey() >> 32);
            int z = (int) (long) entry.getKey();
            double distance = entry.getValue()[0];
            // Inside a gateless settlement only the straight run in to the plaza is paved, never the plaza.
            boolean inArea = request.fromArea().contains(x, z) || request.toArea().contains(x, z);
            if (inArea && (!approach.contains(entry.getKey())
                    || request.fromPlaza().contains(x, z) || request.toPlaza().contains(x, z))) continue;
            int ground = terrain.groundY(x, z);
            if (ground == RoadTerrain.UNKNOWN || terrain.blocked(x, z) && !approach.contains(entry.getKey())
                    || terrain.waterDepth(x, z) > 0 || terrain.bridgeDeck(x, z) || terrain.ownRoad(x, z)) continue;
            if (Math.abs(ground + 1.0 - entry.getValue()[2]) > MAX_STEP) continue;
            if (distance > CORE_WIDTH && Math.floorMod(edgeHash(x, z, request.seed()), 100) >= EDGE_KEEP_PERCENT) continue;
            kept.put(entry.getKey(), entry.getValue());
        }
        dropDetachedRim(kept);
        for (Map.Entry<Long, double[]> entry : kept.entrySet()) {
            int x = (int) (entry.getKey() >> 32);
            int z = (int) (long) entry.getKey();
            cells.add(new Cell(x, z, entry.getValue()[1]));
        }
        cells.sort((a, b) -> a.s() != b.s() ? Double.compare(a.s(), b.s())
                : a.x() != b.x() ? Integer.compare(a.x(), b.x()) : Integer.compare(a.z(), b.z()));
        return charged;
    }

    /** Drops rim columns that do not touch a paved neighbour closer to the centre line, repeating until stable. */
    private static void dropDetachedRim(@Nonnull Map<Long, double[]> kept) {
        boolean dropped = true;
        while (dropped) {
            dropped = false;
            Iterator<Map.Entry<Long, double[]>> it = kept.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, double[]> entry = it.next();
                double distance = entry.getValue()[0];
                if (distance <= CORE_WIDTH) continue;
                int x = (int) (entry.getKey() >> 32);
                int z = (int) (long) entry.getKey();
                if (!touchesCloser(kept, x, z, distance)) {
                    it.remove();
                    dropped = true;
                }
            }
        }
    }

    private static boolean touchesCloser(@Nonnull Map<Long, double[]> kept, int x, int z, double distance) {
        return closer(kept, x - 1, z, distance) || closer(kept, x + 1, z, distance)
                || closer(kept, x, z - 1, distance) || closer(kept, x, z + 1, distance);
    }

    private static boolean closer(@Nonnull Map<Long, double[]> kept, int x, int z, double distance) {
        double[] neighbour = kept.get(columnKey(x, z));
        return neighbour != null && neighbour[0] < distance;
    }

    private static long columnKey(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }

    static int edgeHash(int x, int z, long seed) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL);
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        return (int) h;
    }

    @Nonnull
    private static List<Point> waypoints(@Nonnull List<Point> route) {
        List<Point> out = new ArrayList<>();
        double nextAt = 0;
        for (int i = 0; i < route.size(); i++) {
            Point p = route.get(i);
            boolean next = i + 1 < route.size() && route.get(i + 1).bridge();
            boolean bridgeEnd = p.bridge() != next;
            boolean last = i == route.size() - 1;
            if (p.s() >= nextAt || bridgeEnd || last) {
                out.add(p);
                nextAt = p.s() + WAYPOINT_SPACING;
            }
        }
        return List.copyOf(out);
    }
}
