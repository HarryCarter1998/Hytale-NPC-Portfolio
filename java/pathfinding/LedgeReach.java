package util.pathfinding;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Whether a walker can get onto a stand at all: a bounded flood over walkable cells around the
 * stand, using the same step-up and safe-drop limits as the walk controller. A stand on an
 * outcrop ledge or plateau whose every side is a cliff taller than a mantle is
 * {@link #isolated isolated}. Gatherers otherwise walked to the cliff foot, failed, and retried
 * the next ore on the same ledge.
 *
 * <p>The flood only ever proves a negative. It never proves a route exists. Leaving the search box, water
 * (workers swim), unloaded chunks and the node budget all count as "not isolated". The engine A*
 * still owns the actual route.
 */
public final class LedgeReach {
    /** Chebyshev radius, in blocks from the stand, that the flood explores before giving up. */
    public static final int RADIUS = 20;
    /** Gatherer role MaxClimbHeight 4.3: mantles a 4-block ledge, like a player. Keep in sync. */
    static final int STEP_UP = 4;
    /** Walk-controller MaxDropHeight default 3. */
    static final int SAFE_DROP = 3;
    static final int MAX_CELLS = 6_000;

    private LedgeReach() {
    }

    /**
     * Isolation verdicts from earlier floods in one batch of stand checks. A flood that ended
     * isolated proves every cell it saw isolated (each can walk onto the stand, so none can be
     * reached from outside). One that escaped proves only its own stand connected: the flood runs
     * against the walking direction, so a ledge that merely drops onto a connected stand is
     * still its own island.
     */
    public static final class Memo {
        final Map<Long, Boolean> isolated = new java.util.HashMap<>();
    }

    /**
     * True when no walking route of climbs of at most {@link #STEP_UP} blocks (and drops of at most three) leads
     * from outside the search box, from water, or from the walker's own cell onto the stand.
     */
    public static boolean isolated(@Nonnull StrandedStand.Blocks blocks, int standX, int standFeet, int standZ,
                                   int walkerX, int walkerFeet, int walkerZ, @Nullable Memo memo) {
        if (!walkable(blocks, standX, standFeet, standZ)) return false; // Not a cell this check understands.
        Boolean cached = memo != null ? memo.isolated.get(key(standX, standFeet, standZ)) : null;
        if (cached != null) return cached;
        ArrayDeque<long[]> queue = new ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        queue.add(new long[]{standX, standFeet, standZ});
        seen.add(key(standX, standFeet, standZ));
        boolean isolated = true;
        while (!queue.isEmpty()) {
            long[] cell = queue.pollLast(); // Depth-first: open ground escapes the box in ~RADIUS cells.
            int x = (int) cell[0], y = (int) cell[1], z = (int) cell[2];
            Boolean known = memo != null ? memo.isolated.get(key(x, y, z)) : null;
            if (Boolean.FALSE.equals(known)) { isolated = false; break; }
            // A known island's feeders are islands too; nothing new to learn behind it.
            if (Boolean.TRUE.equals(known)) continue;
            if (Math.abs(x - walkerX) <= 1 && Math.abs(z - walkerZ) <= 1 && Math.abs(y - walkerFeet) <= 1
                    || Math.max(Math.abs(x - standX), Math.abs(z - standZ)) >= RADIUS
                    || seen.size() > MAX_CELLS) {
                isolated = false;
                break;
            }
            for (int[] d : DIRS) {
                int nx = x + d[0], nz = z + d[1];
                if (!blocks.allowed(nx, y, nz)) { isolated = false; break; }
                // Reverse of a walk from the neighbour onto this cell: the neighbour may sit up to
                // a mantle below (climb) or up to a safe drop above (fall).
                for (int ny = y + SAFE_DROP; ny >= y - STEP_UP; ny--) {
                    if (blocks.fluid(nx, ny, nz) || blocks.fluid(nx, ny - 1, nz)) { isolated = false; break; }
                    if (!walkable(blocks, nx, ny, nz) || !clearBetween(blocks, x, y, z, nx, ny, nz)) continue;
                    if (seen.add(key(nx, ny, nz))) queue.add(new long[]{nx, ny, nz});
                }
                if (!isolated) break;
            }
            if (!isolated) break;
        }
        if (memo != null) {
            if (isolated) for (long k : seen) memo.isolated.put(k, true);
            else memo.isolated.put(key(standX, standFeet, standZ), false);
        }
        return isolated;
    }

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Solid floor, and two passable cells for the body. Doors and gates count as passable. */
    static boolean walkable(@Nonnull StrandedStand.Blocks blocks, int x, int feet, int z) {
        return blocks.solidId(x, feet - 1, z) != null && passable(blocks, x, feet, z) && passable(blocks, x, feet + 1, z);
    }

    /** The higher of the two cells also needs head room above the lower one's column top. */
    private static boolean clearBetween(@Nonnull StrandedStand.Blocks blocks, int x, int y, int z,
                                        int nx, int ny, int nz) {
        if (ny > y) {
            for (int h = y + 2; h <= ny + 1; h++) if (!passable(blocks, x, h, z)) return false;
        } else if (y > ny) {
            for (int h = ny + 2; h <= y + 1; h++) if (!passable(blocks, nx, h, nz)) return false;
        }
        return true;
    }

    private static boolean passable(@Nonnull StrandedStand.Blocks blocks, int x, int y, int z) {
        String id = blocks.solidId(x, y, z);
        return id == null || id.contains("Door") || id.contains("Gate");
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (z & 0x3FFFFFF);
    }
}
