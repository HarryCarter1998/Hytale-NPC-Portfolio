package util.pathfinding;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * A walk round a lake or pond. Marches never swim, and a short walk round still water beats
 * waiting at the bank for someone to build a bridge. The search is a bounded grid search round deep
 * water ({@link RiverBridges#RIVER_DEPTH}): it only looks {@link #PAD} blocks beyond the straight
 * walk, so a river that runs past the search area still needs a bridge, as before.
 *
 * <p>Pure apart from the {@link Wet} lookup, so tests can drive it with a drawn map.
 */
public final class WaterDetour {
    private WaterDetour() { }

    /** Grid cell size in blocks; a two-block cell still meets a one-block channel. */
    static final int CELL = 2;
    /** Blocks searched beyond the straight walk on every side. */
    static final int PAD = 48;
    /** Largest grid searched; a longer walk is legged first ({@link npc.TravelLegPlanner}). */
    static final int MAX_CELLS = 160 * 160;
    /** How far past the end to look for the far bank when the end itself is in the water. */
    static final int BEYOND = 64;

    /** Deep water at a column: true when a walker would have to swim there. */
    @FunctionalInterface
    public interface Wet {
        boolean wet(int x, int z);
    }

    /**
     * Points to walk through, in order, from ({@code fx},{@code fz}) round the water to
     * ({@code tx},{@code tz}) or, when that end is in the water, to the first dry ground past it.
     * Every stretch between consecutive points (and from the start to the first) is dry. Null when
     * the straight walk is dry, or when no way round fits the search area.
     */
    @Nullable
    public static List<double[]> around(double fx, double fz, double tx, double tz, @Nonnull Wet wet) {
        if (dryLine(fx, fz, tx, tz, wet)) return null;
        double[] goal = farBank(fx, fz, tx, tz, wet);
        if (goal == null) return null;
        int minX = (int) Math.floor(Math.min(fx, goal[0])) - PAD, maxX = (int) Math.ceil(Math.max(fx, goal[0])) + PAD;
        int minZ = (int) Math.floor(Math.min(fz, goal[1])) - PAD, maxZ = (int) Math.ceil(Math.max(fz, goal[1])) + PAD;
        int w = (maxX - minX) / CELL + 1, h = (maxZ - minZ) / CELL + 1;
        if ((long) w * h > MAX_CELLS) return null;
        byte[] state = new byte[w * h]; // 0 unread, 1 dry, 2 wet
        int start = index(fx, fz, minX, minZ, w), end = index(goal[0], goal[1], minX, minZ, w);
        double[] cost = new double[w * h];
        java.util.Arrays.fill(cost, Double.POSITIVE_INFINITY);
        int[] from = new int[w * h];
        cost[start] = 0;
        PriorityQueue<double[]> open = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
        open.add(new double[]{distance(start, end, w), start});
        int[][] steps = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
        boolean found = false;
        while (!open.isEmpty()) {
            double[] top = open.poll();
            int at = (int) top[1];
            if (at == end) { found = true; break; }
            if (top[0] - distance(at, end, w) > cost[at] + 1e-9) continue;
            int ax = at % w, az = at / w;
            for (int[] s : steps) {
                int nx = ax + s[0], nz = az + s[1];
                if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                int next = nz * w + nx;
                if (next != end && blocked(next, w, minX, minZ, state, wet)) continue;
                // No corner cutting past the water.
                if (s[0] != 0 && s[1] != 0 && (blocked(az * w + nx, w, minX, minZ, state, wet)
                        || blocked(nz * w + ax, w, minX, minZ, state, wet))) continue;
                double through = cost[at] + (s[0] != 0 && s[1] != 0 ? Math.sqrt(2) : 1.0);
                if (through < cost[next]) {
                    cost[next] = through;
                    from[next] = at;
                    open.add(new double[]{through + distance(next, end, w), next});
                }
            }
        }
        if (!found) return null;
        List<double[]> cells = new ArrayList<>();
        for (int at = end; at != start; at = from[at]) cells.add(0, centre(at, minX, minZ, w));
        if (cells.isEmpty()) cells.add(goal);
        else cells.set(cells.size() - 1, goal);
        return pull(fx, fz, cells, wet);
    }

    /** The end itself when dry; otherwise the first dry ground along the walk past it, or null. */
    @Nullable
    static double[] farBank(double fx, double fz, double tx, double tz, @Nonnull Wet wet) {
        if (!wet.wet((int) Math.floor(tx), (int) Math.floor(tz))) return new double[]{tx, tz};
        double length = Math.hypot(tx - fx, tz - fz);
        if (length < 1e-6) return null;
        double ux = (tx - fx) / length, uz = (tz - fz) / length;
        for (int d = 1; d <= BEYOND; d++) {
            double x = tx + ux * d, z = tz + uz * d;
            if (!wet.wet((int) Math.floor(x), (int) Math.floor(z))) return new double[]{Math.floor(x) + 0.5, Math.floor(z) + 0.5};
        }
        return null;
    }

    /** Fewest points: from each kept point, the farthest later one reached by a dry straight walk. */
    @Nonnull
    static List<double[]> pull(double fx, double fz, @Nonnull List<double[]> path, @Nonnull Wet wet) {
        List<double[]> out = new ArrayList<>();
        double cx = fx, cz = fz;
        int i = 0;
        while (i < path.size()) {
            int far = i;
            for (int j = path.size() - 1; j > i; j--) {
                if (dryLine(cx, cz, path.get(j)[0], path.get(j)[1], wet)) { far = j; break; }
            }
            double[] p = path.get(far);
            out.add(p);
            cx = p[0];
            cz = p[1];
            i = far + 1;
        }
        return out;
    }

    /** No deep water on the straight walk, sampled every block. */
    static boolean dryLine(double ax, double az, double bx, double bz, @Nonnull Wet wet) {
        int steps = (int) Math.ceil(Math.hypot(bx - ax, bz - az));
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            if (wet.wet((int) Math.floor(ax + (bx - ax) * t), (int) Math.floor(az + (bz - az) * t))) return false;
        }
        return true;
    }

    private static boolean blocked(int cell, int w, int minX, int minZ, byte[] state, Wet wet) {
        if (state[cell] == 0) {
            double[] c = centre(cell, minX, minZ, w);
            int x0 = (int) Math.floor(c[0] - CELL / 2.0), z0 = (int) Math.floor(c[1] - CELL / 2.0);
            boolean any = false;
            for (int x = x0; x < x0 + CELL && !any; x++) for (int z = z0; z < z0 + CELL && !any; z++) any = wet.wet(x, z);
            state[cell] = (byte) (any ? 2 : 1);
        }
        return state[cell] == 2;
    }

    private static int index(double x, double z, int minX, int minZ, int w) {
        return ((int) Math.floor(z) - minZ) / CELL * w + ((int) Math.floor(x) - minX) / CELL;
    }

    @Nonnull
    private static double[] centre(int cell, int minX, int minZ, int w) {
        return new double[]{minX + (cell % w) * CELL + CELL / 2.0, minZ + (cell / w) * CELL + CELL / 2.0};
    }

    private static double distance(int a, int b, int w) {
        return Math.hypot(a % w - b % w, a / w - b / w);
    }
}
