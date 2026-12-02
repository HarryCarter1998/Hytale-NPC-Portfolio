package util.pathfinding;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Every road of one realm as an immutable snapshot: which columns are paved (protected), where the
 * speed bonus applies, and a waypoint graph that picks the fastest way between two points when a
 * road beats walking straight there. Settlement streets, buildings and defences ({@link Surface})
 * are faster ground for their own clan's units and caravans too, and street centre lines are part
 * of the graph (for those walkers only). Rebuilt whenever roads or settlements change; safe to
 * read from any thread.
 *
 * <p>Travel times are in off-road block equivalents: walking one block across country costs 1,
 * so a trip that uses no road is priced exactly as its straight-line distance.
 */
public final class RoadNetwork {
    public static final RoadNetwork EMPTY = build(List.of());

    /** Waypoints of different roads this close are joined, so roads form one network. */
    static final double JUNCTION_RADIUS = 6.0;
    /**
     * A settlement street's route point links to another line's point this close (priced as open
     * ground), so a walk can cut across a patch of grass from one street to the next or to a road.
     */
    static final double STREET_HOP_RADIUS = 24.0;
    /** A trip starting this close to a street's route point may use the shorter street minimum trip. */
    static final double STREET_NEAR_RADIUS = 24.0;
    private static final int INDEX_CELL = 32;

    /**
     * One road. {@code waypoints} are {x, y, z, bridge(0/1)} along the centre line; {@code tiles}
     * are paved columns as {x, y, z}; {@code bonus} is its speed bonus (0.1 = 10% faster).
     * {@code bridgesOpen} adds the bonus over its bridge decks (once the road is finished).
     */
    public record Input(@Nonnull List<double[]> waypoints, @Nonnull List<int[]> tiles, float bonus, boolean bridgesOpen) {}

    /**
     * Settlement ground that speeds walkers up without being a road: a street, a building or a
     * defence. {@code columns} are {x, z} and carry {@code bonus} on them and within one block, like
     * a road (not protected as paving). {@code waypoints} ({x, z} along a street's centre line, or empty) join
     * the route graph like a road's, so walkers can choose a way through a settlement's streets.
     * {@code playerBonus} is what a player gets there ({@link #playerBonusAt}); 0 for none.
     * {@code owner} is the clan whose walkers get {@code bonus} there ({@link #groundBonusAt(int, int, UUID)})
     * and whose walkers' routes may use its centre line ({@link #choose}); null for every clan.
     */
    public record Surface(@Nonnull List<double[]> waypoints, @Nonnull List<int[]> columns, float bonus, float playerBonus,
                          @Nullable UUID owner) {
        public Surface(@Nonnull List<double[]> waypoints, @Nonnull List<int[]> columns, float bonus, float playerBonus) {
            this(waypoints, columns, bonus, playerBonus, null);
        }

        public Surface(@Nonnull List<double[]> waypoints, @Nonnull List<int[]> columns, float bonus) {
            this(waypoints, columns, bonus, 0f, null);
        }
    }

    /**
     * @param joinReach how far a walker goes to reach a road, and from its end to the destination
     * @param minSaving share of the time a road must save to be worth taking (0.1 = 10%)
     * @param offRoadFactor how much faster than open country a road is before its bonus (smooth, no detours)
     * @param minTrip trips shorter than this go straight
     * @param streetMinTrip trips starting near a settlement street consider routes from this length instead
     */
    public record Tuning(double joinReach, double minSaving, double offRoadFactor, double minTrip, double streetMinTrip) {
        public Tuning(double joinReach, double minSaving, double offRoadFactor, double minTrip) {
            this(joinReach, minSaving, offRoadFactor, minTrip, minTrip);
        }
    }

    /** The straight-line time, the best time found, and the road points to follow (null: go straight). */
    public record Choice(double direct, double best, @Nullable Vector3d[] points) {}

    /** A yes/no question about one column, such as "will this be paved". */
    @FunctionalInterface
    public interface ColumnTest {
        boolean test(int x, int z);
    }

    private final Long2FloatOpenHashMap bonus;
    private final float maxGroundBonus;
    /** Settlement streets, buildings and defences: walkers' bonus there, never a player's or a road's. */
    private final Long2FloatOpenHashMap surface;
    /** The clan whose settlement each {@link #surface} column belongs to; absent for any clan's. */
    private final Long2ObjectOpenHashMap<UUID> surfaceOwner;
    /** Settlement ground that speeds players up (streets, buildings and defences, at their matching road level's bonus). */
    private final Long2FloatOpenHashMap playerSurface;
    private final Long2IntOpenHashMap tileY;
    /** The middle row of every road and settlement street ({@link #onLane}). */
    private final LongOpenHashSet lane;
    private final double[] nx, ny, nz;
    private final int[][] edges;
    private final double[][] edgeLength;
    private final float[][] edgeBonus;
    /** What each stretch gives a walker of another clan than its settlement ground's owner: its road bonus alone. */
    private final float[][] edgeRoadBonus;
    private final Map<Long, int[]> index;
    /** The road or street centre line each route node lies on ({@link #PLANNED_LINE} for a planned road's). */
    private final int[] lineOf;
    /** The clan whose settlement street each route node lies on; null on a road or any clan's street. */
    private final UUID[] nodeOwner;
    /** Route nodes that lie on a settlement street (the last {@code nx.length - streetStart} of the built graph). */
    private final int streetStart;
    private final int streetEnd;
    private final boolean hasRoads;

    /** The {@link #lineOf} of a planned road's route points ({@link #withPlanned}), apart from every built line. */
    private static final int PLANNED_LINE = -1;

    private RoadNetwork(Long2FloatOpenHashMap bonus, Long2FloatOpenHashMap surface, Long2ObjectOpenHashMap<UUID> surfaceOwner,
                        Long2FloatOpenHashMap playerSurface,
                        Long2IntOpenHashMap tileY, LongOpenHashSet lane, double[] nx, double[] ny, double[] nz,
                        int[][] edges, double[][] edgeLength, float[][] edgeBonus, float[][] edgeRoadBonus,
                        Map<Long, int[]> index, int[] lineOf, UUID[] nodeOwner, int streetStart, int streetEnd,
                        boolean hasRoads) {
        this.bonus = bonus;
        this.playerSurface = playerSurface;
        float best = 0f;
        for (float value : bonus.values()) best = Math.max(best, value);
        for (float value : surface.values()) best = Math.max(best, value);
        this.maxGroundBonus = best;
        this.surface = surface;
        this.surfaceOwner = surfaceOwner;
        this.tileY = tileY;
        this.lane = lane;
        this.nx = nx;
        this.ny = ny;
        this.nz = nz;
        this.edges = edges;
        this.edgeLength = edgeLength;
        this.edgeBonus = edgeBonus;
        this.edgeRoadBonus = edgeRoadBonus;
        this.index = index;
        this.lineOf = lineOf;
        this.nodeOwner = nodeOwner;
        this.streetStart = streetStart;
        this.streetEnd = streetEnd;
        this.hasRoads = hasRoads;
    }

    @Nonnull
    public static RoadNetwork build(@Nonnull List<Input> roads) {
        return build(roads, List.of());
    }

    /** Roads plus settlement surfaces ({@link #groundBonusAt} takes the higher where they meet). */
    @Nonnull
    public static RoadNetwork build(@Nonnull List<Input> roads, @Nonnull List<Surface> surfaces) {
        Long2FloatOpenHashMap bonus = new Long2FloatOpenHashMap();
        Long2FloatOpenHashMap surfaceBonus = new Long2FloatOpenHashMap();
        Long2FloatOpenHashMap playerSurfaceBonus = new Long2FloatOpenHashMap();
        Long2ObjectOpenHashMap<UUID> surfaceOwner = new Long2ObjectOpenHashMap<>();
        Long2IntOpenHashMap tileY = new Long2IntOpenHashMap();
        tileY.defaultReturnValue(Integer.MIN_VALUE);
        int nodeCount = 0;
        for (Surface surface : surfaces) {
            if (surface.bonus() <= 0 && surface.playerBonus() <= 0) continue;
            // Like a road, one block of margin round the ground, so a wide turn or a slightly
            // off line drops nobody to open-ground pace.
            for (int[] column : surface.columns()) {
                for (int ox = -1; ox <= 1; ox++) {
                    for (int oz = -1; oz <= 1; oz++) {
                        long k = key(column[0] + ox, column[1] + oz);
                        if (surfaceBonus.get(k) < surface.bonus()) {
                            surfaceBonus.put(k, surface.bonus());
                            if (surface.owner() != null) surfaceOwner.put(k, surface.owner());
                            else surfaceOwner.remove(k);
                        }
                        if (playerSurfaceBonus.get(k) < surface.playerBonus()) playerSurfaceBonus.put(k, surface.playerBonus());
                    }
                }
            }
        }
        for (Input road : roads) {
            for (int[] tile : road.tiles()) tileY.put(key(tile[0], tile[2]), tile[1]);
            if (road.bonus() <= 0) continue;
            for (int[] tile : road.tiles()) {
                for (int ox = -1; ox <= 1; ox++) {
                    for (int oz = -1; oz <= 1; oz++) {
                        long k = key(tile[0] + ox, tile[2] + oz);
                        if (bonus.get(k) < road.bonus()) bonus.put(k, road.bonus());
                    }
                }
            }
            if (road.bridgesOpen()) {
                List<double[]> w = road.waypoints();
                for (int i = 1; i < w.size(); i++) {
                    if (w.get(i)[3] == 0) continue;
                    markLine(bonus, w.get(i - 1), w.get(i), road.bonus());
                }
            }
        }
        LongOpenHashSet lane = new LongOpenHashSet();
        // Every road's, whatever its own level gives: a repaved stretch may carry an upgrade's bonus.
        for (Input road : roads) {
            List<double[]> w = road.waypoints();
            for (int i = 1; i < w.size(); i++) markLane(lane, w.get(i - 1)[0], w.get(i - 1)[2], w.get(i)[0], w.get(i)[2]);
        }
        for (Surface surface : surfaces) {
            if (surface.bonus() <= 0) continue;
            List<double[]> w = surface.waypoints();
            for (int i = 1; i < w.size(); i++) markLane(lane, w.get(i - 1)[0], w.get(i - 1)[1], w.get(i)[0], w.get(i)[1]);
        }
        // Every line of the graph: roads first, then street centre lines ({x, NaN, z, 0}).
        List<List<double[]>> lines = new ArrayList<>(roads.size() + surfaces.size());
        // Whose street each line is: null for a road, or a street any clan's walkers may use.
        List<UUID> lineOwner = new ArrayList<>(roads.size() + surfaces.size());
        for (Input road : roads) {
            lines.add(road.waypoints());
            lineOwner.add(null);
        }
        int streetStart = 0;
        for (Input road : roads) streetStart += road.waypoints().size();
        for (Surface surface : surfaces) {
            if (surface.waypoints().size() < 2) continue;
            List<double[]> line = new ArrayList<>(surface.waypoints().size());
            for (double[] p : surface.waypoints()) line.add(new double[]{p[0], Double.NaN, p[1], 0});
            lines.add(line);
            lineOwner.add(surface.owner());
        }
        for (List<double[]> line : lines) nodeCount += line.size();

        double[] nx = new double[nodeCount], ny = new double[nodeCount], nz = new double[nodeCount];
        UUID[] nodeOwner = new UUID[nodeCount];
        List<List<int[]>> links = new ArrayList<>(nodeCount);
        List<List<double[]>> lengths = new ArrayList<>(nodeCount);
        for (int i = 0; i < nodeCount; i++) {
            links.add(new ArrayList<>(3));
            lengths.add(new ArrayList<>(3));
        }
        int base = 0;
        int[] roadOf = new int[nodeCount];
        for (int r = 0; r < lines.size(); r++) {
            List<double[]> w = lines.get(r);
            for (int i = 0; i < w.size(); i++) {
                int n = base + i;
                nx[n] = w.get(i)[0];
                ny[n] = w.get(i)[1];
                nz[n] = w.get(i)[2];
                roadOf[n] = r;
                nodeOwner[n] = lineOwner.get(r);
                if (i > 0) {
                    double length = Math.hypot(nx[n] - nx[n - 1], nz[n] - nz[n - 1]);
                    int midX = (int) Math.floor((nx[n] + nx[n - 1]) / 2), midZ = (int) Math.floor((nz[n] + nz[n - 1]) / 2);
                    float road = bonus.get(key(midX, midZ));
                    float b = Math.max(road, surfaceBonus.get(key(midX, midZ)));
                    link(links, lengths, n - 1, n, length, b, road);
                }
            }
            base += w.size();
        }
        Map<Long, int[]> index = new HashMap<>();
        Map<Long, List<Integer>> building = new HashMap<>();
        for (int n = 0; n < nodeCount; n++) {
            building.computeIfAbsent(cellKey(nx[n], nz[n]), k -> new ArrayList<>()).add(n);
        }
        for (var entry : building.entrySet()) {
            index.put(entry.getKey(), entry.getValue().stream().mapToInt(Integer::intValue).toArray());
        }
        // Junctions: nearby waypoints of different roads; a street point reaches further, across grass.
        boolean streets = streetStart < nodeCount;
        for (int n = 0; n < nodeCount; n++) {
            double reach = streets ? STREET_HOP_RADIUS : JUNCTION_RADIUS;
            for (int m : near(index, nx[n], nz[n], reach)) {
                if (m <= n || roadOf[m] == roadOf[n]) continue;
                double d = Math.hypot(nx[n] - nx[m], nz[n] - nz[m]);
                double limit = n >= streetStart || m >= streetStart ? STREET_HOP_RADIUS : JUNCTION_RADIUS;
                if (d <= limit) link(links, lengths, n, m, d, 0f, 0f);
            }
        }
        int[][] edges = new int[nodeCount][];
        double[][] edgeLength = new double[nodeCount][];
        float[][] edgeBonus = new float[nodeCount][];
        float[][] edgeRoadBonus = new float[nodeCount][];
        for (int n = 0; n < nodeCount; n++) {
            List<int[]> l = links.get(n);
            edges[n] = new int[l.size()];
            edgeLength[n] = new double[l.size()];
            edgeBonus[n] = new float[l.size()];
            edgeRoadBonus[n] = new float[l.size()];
            for (int i = 0; i < l.size(); i++) {
                edges[n][i] = l.get(i)[0];
                edgeLength[n][i] = lengths.get(n).get(i)[0];
                edgeBonus[n][i] = (float) lengths.get(n).get(i)[1];
                edgeRoadBonus[n][i] = (float) lengths.get(n).get(i)[2];
            }
        }
        return new RoadNetwork(bonus, surfaceBonus, surfaceOwner, playerSurfaceBonus, tileY, lane, nx, ny, nz, edges, edgeLength, edgeBonus,
                edgeRoadBonus, index, roadOf, nodeOwner, streetStart, nodeCount, !roads.isEmpty());
    }

    private static void link(List<List<int[]>> links, List<List<double[]>> lengths, int a, int b, double length, float bonus,
                             float roadBonus) {
        links.get(a).add(new int[]{b});
        lengths.get(a).add(new double[]{length, bonus, roadBonus});
        links.get(b).add(new int[]{a});
        lengths.get(b).add(new double[]{length, bonus, roadBonus});
    }

    /**
     * A lane's columns are those whose centre lies within this of its centre line: exactly one row
     * on a street square to the grid, and on a road at an angle about one row across with no gaps,
     * so a straight walk along it stays on it. Thinner, a shallow road's lane was a staircase that
     * a straight line kept stepping off, and a route along it broke into a point every few blocks.
     */
    static final double LANE_HALF_WIDTH = 0.71;

    /** Every column whose centre lies within {@link #LANE_HALF_WIDTH} of the line from {@code (ax, az)} to {@code (bx, bz)}. */
    private static void markLane(LongOpenHashSet lane, double ax, double az, double bx, double bz) {
        double dx = bx - ax, dz = bz - az, lengthSq = dx * dx + dz * dz;
        int minX = (int) Math.floor(Math.min(ax, bx) - LANE_HALF_WIDTH), maxX = (int) Math.floor(Math.max(ax, bx) + LANE_HALF_WIDTH);
        int minZ = (int) Math.floor(Math.min(az, bz) - LANE_HALF_WIDTH), maxZ = (int) Math.floor(Math.max(az, bz) + LANE_HALF_WIDTH);
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                double cx = x + 0.5, cz = z + 0.5;
                double t = lengthSq < 1e-9 ? 0.0 : Math.max(0.0, Math.min(1.0, ((cx - ax) * dx + (cz - az) * dz) / lengthSq));
                if (Math.hypot(cx - (ax + dx * t), cz - (az + dz * t)) <= LANE_HALF_WIDTH) lane.add(key(x, z));
            }
        }
    }

    private static void markLine(Long2FloatOpenHashMap bonus, double[] a, double[] b, float value) {
        double length = Math.hypot(b[0] - a[0], b[2] - a[2]);
        int steps = Math.max(1, (int) Math.ceil(length));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            int x = (int) Math.floor(a[0] + (b[0] - a[0]) * t);
            int z = (int) Math.floor(a[2] + (b[2] - a[2]) * t);
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    long k = key(x + ox, z + oz);
                    if (bonus.get(k) < value) bonus.put(k, value);
                }
            }
        }
    }

    public boolean isEmpty() {
        return nx.length == 0 && bonus.isEmpty() && surface.isEmpty() && playerSurface.isEmpty();
    }

    /** True when built from at least one road (settlement surfaces alone are not roads). */
    public boolean hasRoads() {
        return hasRoads;
    }

    /**
     * The highest ground bonus a walking unit gets anywhere (roads or settlement ground); 0 with
     * neither. A cheapest-walk search scales its distance guess by this so it still finds a street
     * route that beats the straight line.
     */
    public float maxGroundBonus() {
        return maxGroundBonus;
    }

    /**
     * Whether a column lies on the middle row of a road or settlement street (its centre line),
     * where a caravan's route is planned to run.
     */
    public boolean onLane(int x, int z) {
        return !lane.isEmpty() && lane.contains(key(x, z));
    }

    /** Road speed bonus at a column (on or within one block of a paved tile); 0 off-road. */
    public float bonusAt(int x, int z) {
        return bonus.isEmpty() ? 0f : bonus.get(key(x, z));
    }

    /**
     * A unit's or caravan's speed bonus at a column: the road bonus, or a settlement street's,
     * building's or defence's where that is higher; 0 on open ground.
     */
    public float groundBonusAt(int x, int z) {
        float road = bonusAt(x, z);
        return surface.isEmpty() ? road : Math.max(road, surface.get(key(x, z)));
    }

    /**
     * What a walker of {@code clan} gets at a column: {@link #groundBonusAt(int, int)}, except that
     * settlement ground owned by another clan (or by one when {@code clan} is null) only counts its roads.
     */
    public float groundBonusAt(int x, int z, @Nullable UUID clan) {
        float road = bonusAt(x, z);
        if (surface.isEmpty()) return road;
        long k = key(x, z);
        float ground = surface.get(k);
        // Whose ground it is matters only where it beats the road (most columns have none).
        if (ground <= road) return road;
        UUID owner = surfaceOwner.get(k);
        return owner == null || owner.equals(clan) ? ground : road;
    }

    /** True when some settlement ground is one clan's own ({@link #groundOwnerAt}), not every clan's. */
    public boolean hasOwnedGround() {
        return !surfaceOwner.isEmpty();
    }

    /**
     * The clan whose walkers alone get the settlement ground bonus at a column
     * ({@link #groundBonusAt(int, int, UUID)}); null where there is none or it is any clan's.
     */
    @Nullable
    public UUID groundOwnerAt(int x, int z) {
        return surfaceOwner.isEmpty() ? null : surfaceOwner.get(key(x, z));
    }

    /**
     * A player's speed bonus at a column: the road bonus, or a settlement street's (its matching
     * road level's bonus) where that is higher; 0 elsewhere.
     */
    public float playerBonusAt(int x, int z) {
        float road = bonusAt(x, z);
        return playerSurface.isEmpty() ? road : Math.max(road, playerSurface.get(key(x, z)));
    }

    /** True for the exact block of a paved road tile. */
    public boolean isTile(int x, int y, int z) {
        return !tileY.isEmpty() && tileY.get(key(x, z)) == y;
    }

    /** Y of the paved tile in a column, or {@link Integer#MIN_VALUE} when the column is not road. */
    public int tileYAt(int x, int z) {
        return tileY.isEmpty() ? Integer.MIN_VALUE : tileY.get(key(x, z));
    }

    /**
     * Fastest way for a walker of {@code clan} from {@code from} to {@code to}: straight, or along
     * the roads and settlement streets. Settlement ground owned by another clan (or by any clan when
     * {@code clan} is null) counts only its roads, as {@link #groundBonusAt(int, int, UUID)} paces it,
     * and a hop across open ground never joins another clan's street, so routes keep out of
     * foreign towns rather than being drawn through them at a speed the walker never gets.
     */
    @Nonnull
    public Choice choose(@Nonnull Vector3d from, @Nonnull Vector3d to, @Nonnull Tuning tuning, @Nullable UUID clan) {
        double direct = Math.hypot(to.x - from.x, to.z - from.z);
        if (nx.length == 0) return new Choice(direct, direct, null);
        double minTrip = tuning.streetMinTrip() < tuning.minTrip() && streetNear(from.x, from.z, clan)
                ? tuning.streetMinTrip() : tuning.minTrip();
        if (direct < minTrip) return new Choice(direct, direct, null);
        int[] exits = near(index, to.x, to.z, tuning.joinReach());
        if (exits.length == 0) return new Choice(direct, direct, null);
        double[] exitCost = new double[nx.length];
        Arrays.fill(exitCost, Double.NaN);
        for (int n : exits) {
            double d = Math.hypot(nx[n] - to.x, nz[n] - to.z);
            if (d <= tuning.joinReach()) exitCost[n] = d;
        }
        double[] dist = new double[nx.length];
        Arrays.fill(dist, Double.POSITIVE_INFINITY);
        int[] prev = new int[nx.length];
        Arrays.fill(prev, -1);
        PriorityQueue<double[]> open = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
        for (int n : near(index, from.x, from.z, tuning.joinReach())) {
            double d = Math.hypot(nx[n] - from.x, nz[n] - from.z);
            if (d <= tuning.joinReach() && d < dist[n]) {
                dist[n] = d;
                open.add(new double[]{d, n});
            }
        }
        double best = direct;
        int bestExit = -1;
        while (!open.isEmpty()) {
            double[] top = open.poll();
            int n = (int) top[1];
            if (top[0] > dist[n]) continue;
            if (dist[n] >= best) break;
            if (!Double.isNaN(exitCost[n]) && dist[n] + exitCost[n] < best) {
                best = dist[n] + exitCost[n];
                bestExit = n;
            }
            for (int i = 0; i < edges[n].length; i++) {
                int m = edges[n][i];
                if (lineOf[n] != lineOf[m] && !(ownStreet(n, clan) && ownStreet(m, clan))) continue;
                float b = edgeBonus[n][i];
                if (b > edgeRoadBonus[n][i] && !ownGround(n, m, clan)) b = edgeRoadBonus[n][i];
                double cost = b > 0 ? edgeLength[n][i] / ((1.0 + b) * tuning.offRoadFactor()) : edgeLength[n][i];
                double candidate = dist[n] + cost;
                if (candidate < dist[m]) {
                    dist[m] = candidate;
                    prev[m] = n;
                    open.add(new double[]{candidate, m});
                }
            }
        }
        if (bestExit < 0 || best > direct * (1.0 - tuning.minSaving())) {
            return new Choice(direct, Math.min(best, direct), null);
        }
        List<Vector3d> path = new ArrayList<>();
        for (int n = bestExit; n >= 0; n = prev[n]) {
            path.add(new Vector3d(nx[n], Double.isNaN(ny[n]) ? from.y : ny[n], nz[n]));
        }
        Vector3d[] points = new Vector3d[path.size()];
        for (int i = 0; i < points.length; i++) points[i] = path.get(points.length - 1 - i);
        return new Choice(direct, best, points);
    }

    /** Whether the settlement ground under the stretch between two route points is {@code clan}'s, or any clan's. */
    private boolean ownGround(int a, int b, @Nullable UUID clan) {
        int midX = (int) Math.floor((nx[a] + nx[b]) / 2), midZ = (int) Math.floor((nz[a] + nz[b]) / 2);
        UUID owner = surfaceOwner.get(key(midX, midZ));
        return owner == null || owner.equals(clan);
    }

    /** Whether route point {@code n} is on a road, any clan's street or {@code clan}'s own street. */
    private boolean ownStreet(int n, @Nullable UUID clan) {
        UUID owner = nodeOwner[n];
        return owner == null || owner.equals(clan);
    }

    /** True when a street route point {@code clan}'s walkers may use lies within {@link #STREET_NEAR_RADIUS} of the column. */
    private boolean streetNear(double x, double z, @Nullable UUID clan) {
        if (streetStart >= streetEnd) return false;
        for (int n : near(index, x, z, STREET_NEAR_RADIUS)) {
            if (n >= streetStart && n < streetEnd && ownStreet(n, clan)
                    && Math.hypot(nx[n] - x, nz[n] - z) <= STREET_NEAR_RADIUS) return true;
        }
        return false;
    }

    /**
     * Trip length in off-road block equivalents for a walker of {@code clan}: the straight distance
     * unless a road or its own clan's streets are faster ({@link #choose}).
     */
    public double travelEquivalent(@Nonnull Vector3d from, @Nonnull Vector3d to, @Nonnull Tuning tuning, @Nullable UUID clan) {
        Choice choice = choose(from, to, tuning, clan);
        return choice.points() != null ? choice.best() : choice.direct();
    }

    /**
     * This network plus one planned road, for pricing a road before it exists. {@code waypoints}
     * are {x, y, z, bridge(0/1)} along its centre line. A stretch carries {@code plannedBonus} where
     * {@code paved} accepts its midpoint column or where it crosses a bridge deck, and keeps any
     * bonus the network already has there (a stretch over another road). Its waypoints join nearby
     * waypoints of existing roads as {@link #build} joins roads. Only the route graph changes: the
     * bonus and tile maps are shared, so {@link #bonusAt} still reads the built roads. Pure; this
     * network is left unchanged.
     */
    @Nonnull
    public RoadNetwork withPlanned(@Nonnull List<double[]> waypoints, @Nonnull ColumnTest paved, float plannedBonus) {
        int base = nx.length;
        int count = waypoints.size();
        if (count < 2) return this;
        int total = base + count;
        double[] x = Arrays.copyOf(nx, total), y = Arrays.copyOf(ny, total), z = Arrays.copyOf(nz, total);
        int[][] e = Arrays.copyOf(edges, total);
        double[][] len = Arrays.copyOf(edgeLength, total);
        float[][] eb = Arrays.copyOf(edgeBonus, total);
        float[][] erb = Arrays.copyOf(edgeRoadBonus, total);
        int[] lines = Arrays.copyOf(lineOf, total);
        UUID[] owners = Arrays.copyOf(nodeOwner, total);
        for (int i = 0; i < count; i++) {
            double[] w = waypoints.get(i);
            int n = base + i;
            lines[n] = PLANNED_LINE;
            x[n] = w[0];
            y[n] = w[1];
            z[n] = w[2];
            e[n] = new int[0];
            len[n] = new double[0];
            eb[n] = new float[0];
            erb[n] = new float[0];
        }
        for (int i = 1; i < count; i++) {
            int n = base + i;
            int midX = (int) Math.floor((x[n] + x[n - 1]) / 2), midZ = (int) Math.floor((z[n] + z[n - 1]) / 2);
            boolean on = waypoints.get(i)[3] != 0 || paved.test(midX, midZ);
            float road = Math.max(bonus.get(key(midX, midZ)), on ? plannedBonus : 0f);
            float b = Math.max(road, surface.get(key(midX, midZ)));
            append(e, len, eb, erb, n - 1, n, Math.hypot(x[n] - x[n - 1], z[n] - z[n - 1]), b, road);
        }
        Map<Long, int[]> idx = new HashMap<>(index);
        for (int i = 0; i < count; i++) {
            int n = base + i;
            for (int m : near(index, x[n], z[n], JUNCTION_RADIUS)) {
                double d = Math.hypot(x[n] - x[m], z[n] - z[m]);
                if (d <= JUNCTION_RADIUS) append(e, len, eb, erb, n, m, d, 0f, 0f);
            }
            idx.merge(cellKey(x[n], z[n]), new int[]{n}, (a, c) -> {
                int[] merged = Arrays.copyOf(a, a.length + 1);
                merged[a.length] = c[0];
                return merged;
            });
        }
        return new RoadNetwork(bonus, surface, surfaceOwner, playerSurface, tileY, lane, x, y, z, e, len, eb, erb, idx, lines, owners,
                streetStart, streetEnd, hasRoads);
    }

    /** Links {@code a} and {@code c} both ways in copied rows, so rows shared with another network stay as they were. */
    private static void append(int[][] e, double[][] len, float[][] eb, float[][] erb, int a, int c, double length, float b,
                               float road) {
        for (int[] pair : new int[][]{{a, c}, {c, a}}) {
            int f = pair[0];
            e[f] = Arrays.copyOf(e[f], e[f].length + 1);
            e[f][e[f].length - 1] = pair[1];
            len[f] = Arrays.copyOf(len[f], len[f].length + 1);
            len[f][len[f].length - 1] = length;
            eb[f] = Arrays.copyOf(eb[f], eb[f].length + 1);
            eb[f][eb[f].length - 1] = b;
            erb[f] = Arrays.copyOf(erb[f], erb[f].length + 1);
            erb[f][erb[f].length - 1] = road;
        }
    }

    @Nonnull
    private static int[] near(@Nonnull Map<Long, int[]> index, double x, double z, double radius) {
        int minX = Math.floorDiv((int) Math.floor(x - radius), INDEX_CELL), maxX = Math.floorDiv((int) Math.floor(x + radius), INDEX_CELL);
        int minZ = Math.floorDiv((int) Math.floor(z - radius), INDEX_CELL), maxZ = Math.floorDiv((int) Math.floor(z + radius), INDEX_CELL);
        int[] out = new int[16];
        int count = 0;
        for (int cx = minX; cx <= maxX; cx++) {
            for (int cz = minZ; cz <= maxZ; cz++) {
                int[] nodes = index.get(key(cx, cz));
                if (nodes == null) continue;
                for (int n : nodes) {
                    if (count == out.length) out = Arrays.copyOf(out, out.length * 2);
                    out[count++] = n;
                }
            }
        }
        return Arrays.copyOf(out, count);
    }

    private static long cellKey(double x, double z) {
        return key(Math.floorDiv((int) Math.floor(x), INDEX_CELL), Math.floorDiv((int) Math.floor(z), INDEX_CELL));
    }

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }
}
