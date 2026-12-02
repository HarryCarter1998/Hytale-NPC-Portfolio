package util.pathfinding;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * The one way anything finds its walk across a realm: the cheapest walk over the walking map
 * ({@link NavGrid}) from one column to another, for one walker. Lakes, cliffs, walls, gates, gaps,
 * bridges and roads are not cases here, only what the cells say: a cell is open, shut, or open at
 * a price, and faster or slower to cross.
 *
 * <p>Costs are in blocks of open-ground walking: a block of road costs less than one, and breaking
 * through a wall costs the walking it would take as long as.
 *
 * <p>Pure: no world access, any thread. One search at a time per instance is not required; all
 * state lives in the call.
 */
public final class NavSearch {
    private NavSearch() { }

    /** What the map says to one walker. */
    public interface Source {
        /**
         * The cells of one chunk as this walker meets them (terrain with {@link NavGrid#WALL},
         * {@link NavGrid#FLAT} and {@link NavGrid#BREAK} laid over it) and the cost of walking a
         * block on each. Both arrays hold {@link NavGrid#CHUNK_CELLS} entries, z rows of x.
         */
        void fill(int chunkX, int chunkZ, @Nonnull short[] cells, @Nonnull float[] cost);

        /** Extra cost of breaking through a {@link NavGrid#BREAK} cell. */
        default float breakCost(int x, int z) {
            return 0f;
        }
    }

    /** The block columns a walk may use, both ends included. */
    public record Bounds(int minX, int minZ, int maxX, int maxZ) {
        boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    /**
     * A walk as the points to head for in order (cell centres; the start is left out, the last is
     * where the walk ends).
     *
     * @param y        standing height at each point, or {@link Integer#MIN_VALUE} where the map does not know it
     * @param breaking true for a point that is a wall or door to break through before walking on
     * @param cost     the whole walk in blocks of open-ground walking
     * @param length   the whole walk in blocks
     * @param reached  whether the walk ends at the goal; otherwise it ends as near as the walker can get
     * @param gap      blocks from the walk's end to the goal
     * @param chunks   every chunk the walk crosses, for whoever keeps the map fresh
     */
    public record Route(@Nonnull double[] x, @Nonnull double[] z, @Nonnull int[] y, @Nonnull boolean[] breaking,
                        double cost, double length, boolean reached, double gap, int expanded,
                        @Nonnull long[] chunks) {
        public int size() {
            return x.length;
        }
    }

    /** Furthest a start or goal standing in a wall or in water is moved onto open ground. */
    static final int SNAP_RADIUS = 6;
    /** A goal walled into fewer cells than this is known to be shut in without searching the realm. */
    static final int POCKET_LIMIT = 6000;
    /** The same once the first look has failed, flooding from the goal over the whole land. */
    static final int SHUT_IN_LIMIT = 300_000;
    /** How far past the box round start and goal each attempt may wander; the last is the whole land. */
    static final int[] MARGINS = {64, 256, Integer.MAX_VALUE};
    /** Longest straight stretch between two points of a walk. */
    static final int MAX_PULL = 48;
    /** A walker climbs or drops this many blocks between neighbouring columns. */
    static final int MAX_STEP = 1;
    /** A block of shallow water to wade, or a fence to climb, costs this many blocks of plain walking. */
    static final float ROUGH_COST = 4f;
    /** Extra cost of a block right beside water or a wall, so a walk keeps a step clear where it can. */
    static final float EDGE_COST = 2f;
    /**
     * A straight line may cost this much more than the walk it replaces: the line is priced in
     * quarter-block samples, the walk cell by cell, and on even ground they differ by about this.
     */
    static final double PULL_COST_SLACK = 0.02;
    private static final float SQRT2 = (float) Math.sqrt(2.0);
    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ = {0, 0, 1, -1, 1, -1, 1, -1};

    /**
     * The cheapest walk from one column to another.
     *
     * @param fastest the lowest cost of a block anywhere on the map's roads (1 with no roads); keeps
     *                the search exact where roads could be quicker than the straight line
     */
    @Nonnull
    public static Route route(@Nonnull Source source, @Nonnull Bounds land, int fromX, int fromZ, int toX, int toZ,
                              float fastest) {
        return route(source, land, fromX, fromZ, Integer.MIN_VALUE, toX, toZ, fastest);
    }

    /**
     * As {@link #route(Source, Bounds, int, int, int, int, float)}, for a walker whose feet are at
     * {@code standY}. The map holds one height a column: the top of whatever stands there. A walker
     * under a leaning trunk or an overhang stands lower than that, and one on the lip of a drop
     * stands higher than the bottom the map has for its column; either steps off to the ground
     * beside it. {@link Integer#MIN_VALUE} when the height is not known.
     */
    @Nonnull
    public static Route route(@Nonnull Source source, @Nonnull Bounds land, int fromX, int fromZ, int standY,
                              int toX, int toZ, float fastest) {
        fromX = clamp(fromX, land.minX(), land.maxX());
        fromZ = clamp(fromZ, land.minZ(), land.maxZ());
        toX = clamp(toX, land.minX(), land.maxX());
        toZ = clamp(toZ, land.minZ(), land.maxZ());
        float hScale = Math.max(0.05f, Math.min(1f, fastest));
        Route best = null;
        Window whole = null;
        for (int tier = 0; tier < MARGINS.length; tier++) {
            Window window = whole != null && MARGINS[tier] == Integer.MAX_VALUE ? whole
                    : new Window(source, land, fromX, fromZ, standY, toX, toZ, MARGINS[tier]);
            boolean pocket = tier == 0 && window.pocket(POCKET_LIMIT);
            Route found = window.search(toX, toZ, hScale);
            if (best == null || found.reached() || found.gap() < best.gap()) best = found;
            // A goal shut in behind walls stays shut in however far the search wanders.
            if (found.reached() || pocket || window.wholeLand()) break;
            if (tier == 0) {
                // The first look found no way. Looking wider ends in a search of the whole land,
                // which for a goal nobody can walk to (down in a dry riverbed, out in a lake) walks
                // every block of it to learn nothing. Flooding out from the goal over the whole
                // land settles that first, at the cost of the goal's own patch of ground.
                whole = new Window(source, land, fromX, fromZ, standY, toX, toZ, Integer.MAX_VALUE);
                if (whole.pocket(SHUT_IN_LIMIT)) break;
            }
        }
        return best;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Whether a walker steps from one cell onto the next (the same rule both ways). */
    static boolean steps(short from, short to) {
        if (to != NavGrid.UNKNOWN && (to & (NavGrid.WALL | NavGrid.WATER)) != 0) return false;
        if (from == NavGrid.UNKNOWN || to == NavGrid.UNKNOWN) return true;
        if (((from | to) & (NavGrid.FLAT | NavGrid.BREAK)) != 0) return true;
        return Math.abs(NavGrid.height(from) - NavGrid.height(to)) <= MAX_STEP;
    }

    private static boolean shut(short cell) {
        return cell != NavGrid.UNKNOWN && (cell & (NavGrid.WALL | NavGrid.WATER)) != 0;
    }

    private static boolean rough(short cell) {
        return cell != NavGrid.UNKNOWN && (cell & NavGrid.ROUGH) != 0;
    }

    private static boolean breaks(short cell) {
        return cell != NavGrid.UNKNOWN && (cell & NavGrid.BREAK) != 0;
    }

    /** The part of the map one attempt looks at, filled in chunk by chunk as the search reaches it. */
    private static final class Window {
        final Source source;
        final Bounds land;
        final int originX, originZ, width, depth, chunksX, chunksZ;
        final short[] cell;
        final float[] cost;
        /** 0 not looked at yet, 1 clear, 2 beside water or a wall. */
        final byte[] edge;
        final boolean[] filled;
        final boolean wholeLand;
        final short[] chunkCells = new short[NavGrid.CHUNK_CELLS];
        final float[] chunkCost = new float[NavGrid.CHUNK_CELLS];
        /** Where a walk through this window starts and ends; -1 in a window made only to look at the map. */
        int start = -1, goal = -1;

        /**
         * A window for a walk from {@code (ax, az)} to {@code (bx, bz)}: both ends are moved out
         * of walls and water, and the walker's own cell is opened where it stands on, or under,
         * something ({@link #stepOff}).
         */
        Window(Source source, Bounds land, int ax, int az, int standY, int bx, int bz, int margin) {
            this(source, land, ax, az, bx, bz, margin);
            start = snap(ax, az, bx, bz);
            goal = snap(bx, bz, ax, az);
            // Only where the walker itself stands: a start moved out of a wall or the water is on the map's ground.
            stepOff(start, start == index(ax, az) ? standY : Integer.MIN_VALUE);
            // A goal on top of something (a settlement's banner pole) has no step onto it either:
            // left shut, it read as a goal walled in and the walk gave up after its first look.
            stepOff(goal, Integer.MIN_VALUE);
        }

        Window(Source source, Bounds land, int ax, int az, int bx, int bz, int margin) {
            this.source = source;
            this.land = land;
            long minX = Math.max(land.minX(), (long) Math.min(ax, bx) - margin);
            long minZ = Math.max(land.minZ(), (long) Math.min(az, bz) - margin);
            long maxX = Math.min(land.maxX(), (long) Math.max(ax, bx) + margin);
            long maxZ = Math.min(land.maxZ(), (long) Math.max(az, bz) + margin);
            wholeLand = minX == land.minX() && minZ == land.minZ() && maxX == land.maxX() && maxZ == land.maxZ();
            int minCx = (int) minX >> NavGrid.CHUNK_BITS, minCz = (int) minZ >> NavGrid.CHUNK_BITS;
            chunksX = ((int) maxX >> NavGrid.CHUNK_BITS) - minCx + 1;
            chunksZ = ((int) maxZ >> NavGrid.CHUNK_BITS) - minCz + 1;
            originX = minCx << NavGrid.CHUNK_BITS;
            originZ = minCz << NavGrid.CHUNK_BITS;
            width = chunksX << NavGrid.CHUNK_BITS;
            depth = chunksZ << NavGrid.CHUNK_BITS;
            cell = new short[width * depth];
            cost = new float[width * depth];
            edge = new byte[width * depth];
            filled = new boolean[chunksX * chunksZ];
        }

        boolean wholeLand() {
            return wholeLand;
        }

        int index(int x, int z) {
            return (z - originZ) * width + (x - originX);
        }

        int xOf(int index) {
            return originX + index % width;
        }

        int zOf(int index) {
            return originZ + index / width;
        }

        boolean inside(int x, int z) {
            return x >= originX && z >= originZ && x < originX + width && z < originZ + depth && land.contains(x, z);
        }

        /** The cell at a column inside the window, reading its chunk from the source on first touch. */
        short at(int x, int z) {
            int lx = x - originX, lz = z - originZ;
            int chunk = (lz >> NavGrid.CHUNK_BITS) * chunksX + (lx >> NavGrid.CHUNK_BITS);
            if (!filled[chunk]) fill(chunk, lx >> NavGrid.CHUNK_BITS, lz >> NavGrid.CHUNK_BITS);
            return cell[lz * width + lx];
        }

        private void fill(int chunk, int cx, int cz) {
            filled[chunk] = true;
            source.fill((originX >> NavGrid.CHUNK_BITS) + cx, (originZ >> NavGrid.CHUNK_BITS) + cz, chunkCells, chunkCost);
            for (int row = 0; row < NavGrid.CHUNK; row++) {
                int to = ((cz << NavGrid.CHUNK_BITS) + row) * width + (cx << NavGrid.CHUNK_BITS);
                System.arraycopy(chunkCells, row << NavGrid.CHUNK_BITS, cell, to, NavGrid.CHUNK);
                System.arraycopy(chunkCost, row << NavGrid.CHUNK_BITS, cost, to, NavGrid.CHUNK);
                for (int i = to; i < to + NavGrid.CHUNK; i++) {
                    if (cell[i] != NavGrid.UNKNOWN && (cell[i] & NavGrid.ROUGH) != 0) cost[i] *= ROUGH_COST;
                }
            }
        }

        /** What a block of walking costs on a cell: its ground, and more right beside water or a wall. */
        float walkCost(int x, int z) {
            int i = index(x, z);
            byte known = edge[i];
            if (known == 0) {
                known = 1;
                for (int dir = 0; dir < 8 && known == 1; dir++) {
                    int nx = x + DX[dir], nz = z + DZ[dir];
                    if (inside(nx, nz) && shut(at(nx, nz))) known = 2;
                }
                edge[i] = known;
            }
            return known == 2 ? cost[i] + EDGE_COST : cost[i];
        }

        /**
         * The cell itself, or when it is wall or water the nearest open one, preferring the side
         * facing {@code towardX, towardZ} among equally near ones.
         */
        int snap(int x, int z, int towardX, int towardZ) {
            if (!shut(at(x, z))) return index(x, z);
            int best = index(x, z);
            long bestNear = Long.MAX_VALUE, bestToward = Long.MAX_VALUE;
            for (int dx = -SNAP_RADIUS; dx <= SNAP_RADIUS; dx++) {
                for (int dz = -SNAP_RADIUS; dz <= SNAP_RADIUS; dz++) {
                    int cx = x + dx, cz = z + dz;
                    if (!inside(cx, cz) || shut(at(cx, cz))) continue;
                    long near = (long) dx * dx + (long) dz * dz;
                    long toward = (long) (cx - towardX) * (cx - towardX) + (long) (cz - towardZ) * (cz - towardZ);
                    if (near < bestNear || near == bestNear && toward < bestToward) {
                        best = index(cx, cz);
                        bestNear = near;
                        bestToward = toward;
                    }
                }
            }
            return best;
        }

        /** Step from {@code (x, z)} in direction {@code dir}; diagonals may not cut a corner. */
        boolean canStep(int x, int z, short here, int dir) {
            int nx = x + DX[dir], nz = z + DZ[dir];
            if (!inside(nx, nz)) return false;
            short there = at(nx, nz);
            if (!steps(here, there)) return false;
            if (dir < 4) return true;
            short sideA = at(nx, z), sideB = at(x, nz);
            return steps(here, sideA) && steps(here, sideB) && !breaks(sideA) && !breaks(sideB);
        }

        /**
         * Whether the goal sits in a closed pocket that does not hold the start: flooding out from
         * it runs out of cells before it reaches the start or the window's edge.
         */
        boolean pocket(int limit) {
            if (goal == start) return false;
            BitSet seen = new BitSet(cell.length);
            ArrayDeque<Integer> open = new ArrayDeque<>();
            seen.set(goal);
            open.add(goal);
            int count = 0;
            while (!open.isEmpty()) {
                int at = open.poll();
                if (at == start || ++count > limit) return false;
                int x = xOf(at), z = zOf(at);
                // At the window's rim the flood has left the part looked at: not known to be shut in.
                if (!wholeLand && (x == originX || z == originZ || x == originX + width - 1 || z == originZ + depth - 1)) {
                    return false;
                }
                short here = at(x, z);
                for (int dir = 0; dir < 8; dir++) {
                    // Steps are the same both ways between two open cells.
                    if (!canStep(x, z, here, dir)) continue;
                    int n = index(x + DX[dir], z + DZ[dir]);
                    if (seen.get(n)) continue;
                    seen.set(n);
                    open.add(n);
                }
            }
            return true;
        }

        @Nonnull
        Route search(int goalX, int goalZ, float hScale) {
            int size = cell.length;
            float[] g = new float[size];
            int[] parent = new int[size];
            Arrays.fill(g, Float.POSITIVE_INFINITY);
            Arrays.fill(parent, -1);
            BitSet closed = new BitSet(size);
            Heap heap = new Heap(1024);
            int gx = xOf(goal), gz = zOf(goal);
            g[start] = 0f;
            heap.push(octile(xOf(start) - gx, zOf(start) - gz) * hScale, start);
            int best = start;
            float bestH = octile(xOf(start) - gx, zOf(start) - gz);
            int expanded = 0;
            boolean reached = false;
            while (!heap.isEmpty()) {
                int at = heap.pop();
                if (closed.get(at)) continue;
                closed.set(at);
                expanded++;
                int x = xOf(at), z = zOf(at);
                float h = octile(x - gx, z - gz);
                if (h < bestH) {
                    bestH = h;
                    best = at;
                }
                if (at == goal) {
                    reached = true;
                    best = at;
                    break;
                }
                short here = at(x, z);
                float hereCost = walkCost(x, z);
                for (int dir = 0; dir < 8; dir++) {
                    if (!canStep(x, z, here, dir)) continue;
                    int nx = x + DX[dir], nz = z + DZ[dir];
                    int n = index(nx, nz);
                    if (closed.get(n)) continue;
                    float step = (dir < 4 ? 1f : SQRT2) * 0.5f * (hereCost + walkCost(nx, nz));
                    if (breaks(cell[n])) step += source.breakCost(nx, nz);
                    float through = g[at] + step;
                    if (through < g[n]) {
                        g[n] = through;
                        parent[n] = at;
                        heap.push(through + octile(nx - gx, nz - gz) * hScale, n);
                    }
                }
            }
            int count = 0;
            for (int at = best; at >= 0; at = parent[at]) count++;
            int[] path = new int[count];
            for (int at = best, i = count - 1; at >= 0; at = parent[at], i--) path[i] = at;
            float[] walked = new float[count];
            for (int i = 0; i < count; i++) walked[i] = g[path[i]];
            return pull(path, walked, g[best], reached, Math.hypot(xOf(best) + 0.5 - (goalX + 0.5), zOf(best) + 0.5 - (goalZ + 0.5)), expanded);
        }

        /**
         * A walker standing where the map shows no step to take (on a fence, a rock, a roof edge)
         * can still climb down: its own cell counts as level with whatever is beside it. So does
         * the cell of a walker standing well below or above the height the map has for its column
         * ({@code standY}; {@link Integer#MIN_VALUE} when not known). Below, it is under whatever
         * the map measured (a leaning trunk), and the steps the map shows lead along the top of
         * that. Above, it stands on the lip of a drop with its middle over the edge, and the map
         * has it down in the riverbed.
         */
        void stepOff(int start, int standY) {
            int x = xOf(start), z = zOf(start);
            short here = at(x, z);
            if (here == NavGrid.UNKNOWN) return;
            boolean elsewhere = standY != Integer.MIN_VALUE && (here & (NavGrid.FLAT | NavGrid.BREAK)) == 0
                    && Math.abs(NavGrid.height(here) - standY) > MAX_STEP;
            for (int dir = 0; dir < 8 && !elsewhere; dir++) {
                if (canStep(x, z, here, dir)) return;
            }
            cell[start] = (short) (here | NavGrid.FLAT);
        }

        /**
         * Pulls the cell-by-cell walk tight: keeps only the cells where it has to turn.
         * {@code walked} is the walk's cost from the start to each of its cells.
         */
        @Nonnull
        private Route pull(@Nonnull int[] path, @Nonnull float[] walked, double routeCost, boolean reached, double gap,
                           int expanded) {
            int[] kept = new int[path.length];
            int keptCount = 0;
            int anchor = 0;
            // The dearest ground the walk itself crosses since the last kept point: a straight
            // line may cross ground that dear, no dearer.
            float dearest = walkCost(xOf(path[0]), zOf(path[0]));
            // Whether the line from the anchor to path[i] is known to hold, and the latest plain
            // cell since the anchor that such a line reaches.
            boolean checked = true;
            int safe = 0;
            for (int i = 1; i < path.length; i++) {
                boolean last = i == path.length - 1;
                if (checked && !rough(cell[path[i]])) safe = i;
                dearest = Math.max(dearest, walkCost(xOf(path[i]), zOf(path[i])));
                boolean forced = breaks(cell[path[i]]) || breaks(cell[path[anchor]]);
                boolean turn = forced || last || i + 1 - anchor > MAX_PULL
                        || !straight(path[anchor], path[i + 1],
                                Math.max(dearest, walkCost(xOf(path[i + 1]), zOf(path[i + 1]))),
                                walked[i + 1] - walked[anchor]);
                // Never stop on a fence or in a ford when the walk goes on past it: the point
                // moves on to the first plain ground beyond.
                if (turn && !last && !forced && rough(cell[path[i]])) {
                    checked = false;
                    continue;
                }
                if (turn) {
                    // The line from the anchor to here failed when the turn was put off: turn
                    // on the last plain ground before the fence or ford as well.
                    if (!checked && safe > anchor) kept[keptCount++] = safe;
                    kept[keptCount++] = i;
                    anchor = i;
                    safe = i;
                    dearest = walkCost(xOf(path[i]), zOf(path[i]));
                }
                checked = true;
            }
            double[] xs = new double[keptCount], zs = new double[keptCount];
            int[] ys = new int[keptCount];
            boolean[] breaking = new boolean[keptCount];
            double length = 0.0;
            double px = xOf(path[0]) + 0.5, pz = zOf(path[0]) + 0.5;
            for (int i = 0; i < keptCount; i++) {
                int at = path[kept[i]];
                short c = cell[at];
                xs[i] = xOf(at) + 0.5;
                zs[i] = zOf(at) + 0.5;
                ys[i] = c == NavGrid.UNKNOWN || (c & (NavGrid.FLAT | NavGrid.BREAK)) != 0 ? Integer.MIN_VALUE : NavGrid.height(c);
                breaking[i] = breaks(c);
                length += Math.hypot(xs[i] - px, zs[i] - pz);
                px = xs[i];
                pz = zs[i];
            }
            long[] chunks = new long[path.length];
            int chunkCount = 0;
            long lastChunk = Long.MIN_VALUE;
            for (int at : path) {
                long key = NavGrid.chunkKey(xOf(at) >> NavGrid.CHUNK_BITS, zOf(at) >> NavGrid.CHUNK_BITS);
                if (key != lastChunk) {
                    chunks[chunkCount++] = key;
                    lastChunk = key;
                }
            }
            return new Route(xs, zs, ys, breaking, routeCost, length, reached, gap, expanded,
                    Arrays.stream(chunks, 0, chunkCount).distinct().toArray());
        }

        /**
         * Whether the straight line between two cells of a walk is as good as the walk: a walker
         * can follow it ({@link #clearLine}), it crosses nothing to break, and no cell under it
         * costs more than {@code dearest}, the dearest ground the walk itself crosses between
         * them. So a walk on a road stays on it, a walk that bowed away from a shore is not pulled
         * back onto it, and a walk that has to climb a fence is not made to stop on it. The line
         * must also take no longer than the walk ({@code walked}, its cost between the two cells):
         * a walk that crossed some grass to reach a street is not pulled straight across the grass
         * beside the street.
         */
        private boolean straight(int from, int to, float dearest, float walked) {
            int ax = xOf(from), az = zOf(from), bx = xOf(to), bz = zOf(to);
            if (breaks(cell[to]) || !clearLine(this::at, ax, az, bx, bz, true)) return false;
            float keep = dearest + 1e-4f;
            double dx = bx - ax, dz = bz - az;
            double length = Math.hypot(dx, dz);
            int steps = (int) Math.ceil(length / 0.25);
            double piece = steps > 0 ? length / steps : 0.0, line = 0.0;
            double budget = walked * (1.0 + PULL_COST_SLACK) + 1e-3;
            for (int i = 1; i <= steps; i++) {
                double t = i / (double) steps;
                float here = walkCost((int) Math.floor(ax + 0.5 + dx * t), (int) Math.floor(az + 0.5 + dz * t));
                if (here > keep) return false;
                line += here * piece;
                if (line > budget) return false;
            }
            return true;
        }
    }

    /** The cell at a column, as one walker meets it. */
    @FunctionalInterface
    public interface CellAt {
        short at(int x, int z);
    }

    /** What a block of ground costs to walk at a column: 1 on open ground, less on roads and streets. */
    @FunctionalInterface
    public interface CostAt {
        float at(int x, int z);
    }

    /**
     * The cost of walking straight from one column's centre to another's, priced as a search prices
     * a walk ({@link Route#cost}): the ground's own cost, more for wading or climbing and right
     * beside water or a wall. For asking whether a route beats the straight line.
     */
    public static double lineCost(@Nonnull CellAt cells, @Nonnull CostAt ground, int ax, int az, int bx, int bz) {
        double dx = bx - ax, dz = bz - az;
        double length = Math.hypot(dx, dz);
        int steps = (int) Math.ceil(length / 0.25);
        if (steps == 0) return 0.0;
        double piece = length / steps, total = 0.0;
        int px = Integer.MIN_VALUE, pz = Integer.MIN_VALUE;
        float here = 0f;
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            int x = (int) Math.floor(ax + 0.5 + dx * t), z = (int) Math.floor(az + 0.5 + dz * t);
            if (x != px || z != pz) {
                px = x;
                pz = z;
                short cell = cells.at(x, z);
                here = ground.at(x, z);
                if (rough(cell)) here *= ROUGH_COST;
                for (int dir = 0; dir < 8; dir++) {
                    if (shut(cells.at(x + DX[dir], z + DZ[dir]))) {
                        here += EDGE_COST;
                        break;
                    }
                }
            }
            total += here * piece;
        }
        return total;
    }

    /**
     * Whether a walker can go in a straight line from one column's centre to another's: every
     * column under the line is open, each step along it is one a walker can take, no corner is
     * cut, nothing on it has to be broken, and it does not wade shallow water or climb a fence
     * unless one of its ends stands on some.
     */
    public static boolean clearLine(@Nonnull CellAt cells, int ax, int az, int bx, int bz) {
        return clearLine(cells, ax, az, bx, bz, false);
    }

    /** As {@link #clearLine(CellAt, int, int, int, int)}; {@code roughToo} lets the line wade and climb fences. */
    public static boolean clearLine(@Nonnull CellAt cells, int ax, int az, int bx, int bz, boolean roughToo) {
        double dx = bx - ax, dz = bz - az;
        int steps = (int) Math.ceil(Math.hypot(dx, dz) / 0.25);
        int px = ax, pz = az;
        short prev = cells.at(ax, az);
        boolean wade = roughToo || rough(prev) || rough(cells.at(bx, bz));
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            int x = (int) Math.floor(ax + 0.5 + dx * t), z = (int) Math.floor(az + 0.5 + dz * t);
            if (x == px && z == pz) continue;
            short here = cells.at(x, z);
            if (!steps(prev, here) || breaks(here) || !wade && rough(here)) return false;
            if (x != px && z != pz) {
                short sideA = cells.at(x, pz), sideB = cells.at(px, z);
                if (!steps(prev, sideA) || !steps(prev, sideB) || breaks(sideA) || breaks(sideB)) return false;
            }
            px = x;
            pz = z;
            prev = here;
        }
        return true;
    }

    private static float octile(int dx, int dz) {
        int ax = Math.abs(dx), az = Math.abs(dz);
        return Math.max(ax, az) + (SQRT2 - 1f) * Math.min(ax, az);
    }

    /** A plain binary heap of cells by cost; a cell may be pushed again when a cheaper way is found. */
    private static final class Heap {
        private float[] keys;
        private int[] values;
        private int size;

        Heap(int capacity) {
            keys = new float[capacity];
            values = new int[capacity];
        }

        boolean isEmpty() {
            return size == 0;
        }

        void push(float key, int value) {
            if (size == keys.length) {
                keys = Arrays.copyOf(keys, size * 2);
                values = Arrays.copyOf(values, size * 2);
            }
            int i = size++;
            while (i > 0) {
                int up = (i - 1) >>> 1;
                if (keys[up] <= key) break;
                keys[i] = keys[up];
                values[i] = values[up];
                i = up;
            }
            keys[i] = key;
            values[i] = value;
        }

        int pop() {
            int top = values[0];
            float key = keys[--size];
            int value = values[size];
            int i = 0;
            while (true) {
                int child = 2 * i + 1;
                if (child >= size) break;
                if (child + 1 < size && keys[child + 1] < keys[child]) child++;
                if (keys[child] >= key) break;
                keys[i] = keys[child];
                values[i] = values[child];
                i = child;
            }
            keys[i] = key;
            values[i] = value;
            return top;
        }
    }

    /**
     * Every cell a walker can reach from a column without leaving a box round it, for asking
     * "can I get to that one" about many nearby things at once.
     */
    public static final class Reach {
        private final int originX, originZ, side;
        private final BitSet reached;
        private final boolean touchesRim;

        private Reach(int originX, int originZ, int side, BitSet reached, boolean touchesRim) {
            this.originX = originX;
            this.originZ = originZ;
            this.side = side;
            this.reached = reached;
            this.touchesRim = touchesRim;
        }

        /**
         * Whether the walker can get to within {@code slack} columns of a column. Anything outside
         * the box counts as reachable when the flood got to the box's rim, since the walk may go on
         * from there.
         */
        public boolean reaches(int x, int z, int slack) {
            if (x < originX || z < originZ || x >= originX + side || z >= originZ + side) return touchesRim;
            for (int dx = -slack; dx <= slack; dx++) {
                for (int dz = -slack; dz <= slack; dz++) {
                    int cx = x + dx - originX, cz = z + dz - originZ;
                    if (cx >= 0 && cz >= 0 && cx < side && cz < side && reached.get(cz * side + cx)) return true;
                }
            }
            return false;
        }

        public int count() {
            return reached.cardinality();
        }
    }

    /** Floods out from a column over everything within {@code radius} blocks of it. */
    @Nonnull
    public static Reach reach(@Nonnull Source source, @Nonnull Bounds land, int x, int z, int radius) {
        Window window = new Window(source, land, x, z, x, z, radius);
        int side = 2 * radius + 1, originX = x - radius, originZ = z - radius;
        BitSet reached = new BitSet(side * side);
        boolean rim = false;
        if (!window.inside(x, z)) return new Reach(originX, originZ, side, reached, true);
        int start = window.snap(x, z, x, z);
        ArrayDeque<int[]> open = new ArrayDeque<>();
        int sx = window.xOf(start), sz = window.zOf(start);
        if (Math.abs(sx - x) > radius || Math.abs(sz - z) > radius) return new Reach(originX, originZ, side, reached, true);
        // A walker on a rock or a fence with no step shown off it can still climb down, as on a route.
        window.stepOff(start, Integer.MIN_VALUE);
        reached.set((sz - originZ) * side + (sx - originX));
        open.add(new int[] {sx, sz});
        while (!open.isEmpty()) {
            int[] at = open.poll();
            short here = window.at(at[0], at[1]);
            for (int dir = 0; dir < 8; dir++) {
                int nx = at[0] + DX[dir], nz = at[1] + DZ[dir];
                if (Math.abs(nx - x) > radius || Math.abs(nz - z) > radius) {
                    if (window.inside(nx, nz) && window.canStep(at[0], at[1], here, dir)) rim = true;
                    continue;
                }
                int i = (nz - originZ) * side + (nx - originX);
                if (reached.get(i) || !window.canStep(at[0], at[1], here, dir)) continue;
                reached.set(i);
                open.add(new int[] {nx, nz});
            }
        }
        return new Reach(originX, originZ, side, reached, rim);
    }

    /** A one-line picture of the cells round a column, for the dev console: one row per z. */
    @Nonnull
    public static String[] picture(@Nonnull Source source, @Nonnull Bounds land, int x, int z, int radius,
                                   @Nullable Route route) {
        Window window = new Window(source, land, x, z, x, z, radius);
        BitSet onRoute = new BitSet();
        int side = 2 * radius + 1;
        if (route != null) {
            for (int i = 0; i < route.size(); i++) {
                int rx = (int) Math.floor(route.x()[i]) - (x - radius), rz = (int) Math.floor(route.z()[i]) - (z - radius);
                if (rx >= 0 && rz >= 0 && rx < side && rz < side) onRoute.set(rz * side + rx);
            }
        }
        String[] rows = new String[side];
        for (int dz = 0; dz < side; dz++) {
            StringBuilder row = new StringBuilder(side);
            for (int dx = 0; dx < side; dx++) {
                int cx = x - radius + dx, cz = z - radius + dz;
                if (!window.inside(cx, cz)) {
                    row.append(' ');
                    continue;
                }
                short c = window.at(cx, cz);
                char ch;
                if (onRoute.get(dz * side + dx)) ch = '*';
                else if (c == NavGrid.UNKNOWN) ch = '?';
                else if ((c & NavGrid.WALL) != 0) ch = '#';
                else if ((c & NavGrid.BREAK) != 0) ch = 'B';
                else if ((c & NavGrid.FLAT) != 0) ch = 'D';
                else if ((c & NavGrid.WATER) != 0) ch = '~';
                else if ((c & NavGrid.ROUGH) != 0) ch = ',';
                else if (window.cost[window.index(cx, cz)] < 1f) ch = '=';
                else ch = (char) ('0' + NavGrid.height(c) % 10);
                row.append(ch);
            }
            rows[dz] = row.toString();
        }
        return rows;
    }
}
