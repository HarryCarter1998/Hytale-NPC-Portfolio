package util.pathfinding;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.Predicate;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import config.ItemIds;

/**
 * Pure rules for lifting a marching unit out of a spot it cannot walk out of: the desert's dry
 * riverbed (two-block walls, units can drop in but not climb out) or a perch with nothing under
 * its centre, such as a bridge railing (on top of it, or wedged against it on the deck's outer ledge). Block access goes through {@link Blocks} so the rules
 * stay testable.
 */
public final class StrandedStand {
    /** Columns searched for a stand, in blocks from the unit. */
    public static final int SEARCH_RADIUS = 10;
    /** Stand floors this far below or above the unit's feet are considered. */
    static final int SEARCH_DOWN = 3;
    static final int SEARCH_UP = 4;
    /** Weight of "closer to the destination" against "closer to the unit". */
    static final double TOWARD_DESTINATION_WEIGHT = 0.5;

    private StrandedStand() {
    }

    public interface Blocks {
        /** Block id when the block is solid, else null (air, plants, unloaded). */
        @Nullable
        String solidId(int x, int y, int z);

        boolean fluid(int x, int y, int z);

        /** False for loaded-but-unusable columns (settlements, unloaded chunks). */
        boolean allowed(int x, int floorY, int z);

        /** False when the column's chunk is not in memory, so nothing can be said about it. */
        default boolean loaded(int x, int z) {
            return true;
        }
    }

    /** Ground a walker can cover out to this many blocks is open country, not a hollow. */
    public static final int HOLLOW_RADIUS = 24;
    /** Columns followed before giving up and calling the ground open. */
    static final int MAX_HOLLOW_COLUMNS = 2_500;
    /** Walkers climb one block at a time; a caravan drops a few. */
    static final int STEP_UP = 1;
    public static final int MAX_DROP = 4;
    /**
     * A clan unit never walks off a 2-block fall (its walk's MaxDropHeight is 1.5, and the walking
     * map steps one block): a ledge two blocks over the field is as shut in as a pit.
     */
    public static final int UNIT_DROP = 1;
    /** A rim stand may be this far above the unit's feet (a cave shaft's floor to the surface). */
    static final int RIM_RISE = 16;

    public enum Reason { NONE, DRY_RIVERBED, PERCHED }

    /**
     * The Wadi floor is gravel sand over dry mud (see NodeFootprintTerrainService#isDryRiverbed).
     * Bed ore replaces that top gravel, so an ore block there still stands for the bed's surface.
     */
    public static boolean isDryRiverbedPair(@Nullable String surfaceId, @Nullable String belowId) {
        boolean bedSurface = ItemIds.REALM_SOIL_GRAVEL_SAND.equals(surfaceId)
                || (surfaceId != null && ItemIds.isOreBlockId(surfaceId));
        return bedSurface && ItemIds.REALM_SOIL_MUD_DRY.equals(belowId);
    }

    /** Fences, walls and gates are standable in physics but not something a march can leave from. */
    static boolean isBarrier(@Nonnull String id) {
        return id.contains("Fence") || id.contains("Wall") || id.contains("Gate");
    }

    /**
     * Why the unit at {@code pos} cannot walk on, or {@link Reason#NONE}. A column whose chunk can't be read
     * says nothing about the ground (it would read as air), so it is {@link Reason#NONE}, never perched.
     */
    @Nonnull
    public static Reason classify(@Nonnull Blocks blocks, @Nonnull Vector3d pos) {
        int x = (int) Math.floor(pos.x);
        int z = (int) Math.floor(pos.z);
        if (!blocks.loaded(x, z)) return Reason.NONE;
        int feet = (int) Math.floor(pos.y + 0.01);
        // Wedged against a thin railing on the deck's outer ledge: the fence shares the unit's column.
        String atFeet = blocks.solidId(x, feet, z);
        if (atFeet != null && isBarrier(atFeet)) return Reason.PERCHED;
        // Partway up a block in its own cell (a stair's lower tread, a slab): that block is its floor.
        // Not a lily pad on the water (solid, 0.05 high), which only looks like a floor.
        if (atFeet != null && pos.y - feet > 0.01 && !blocks.fluid(x, feet, z) && !blocks.fluid(x, feet - 1, z)) {
            return Reason.NONE;
        }
        for (int y = feet - 1; y >= feet - 2; y--) {
            String id = blocks.solidId(x, y, z);
            if (id == null) continue;
            if (isBarrier(id)) return Reason.PERCHED;
            return isDryRiverbedPair(id, blocks.solidId(x, y - 1, z)) ? Reason.DRY_RIVERBED : Reason.NONE;
        }
        return Reason.PERCHED;
    }

    /**
     * Nearest walkable stand around {@code from}, leaning toward {@code destination}: a solid,
     * non-barrier floor that is not dry riverbed, with two free cells and no fluid above it.
     * {@code bodyFits} is the engine collision check for the unit's body at the stand.
     */
    @Nullable
    public static Vector3d findStand(@Nonnull Blocks blocks,
                                     @Nonnull Vector3d from,
                                     @Nullable Vector3d destination,
                                     @Nonnull Predicate<Vector3d> bodyFits) {
        return findStand(blocks, from, destination, bodyFits, null);
    }

    /**
     * As {@link #findStand(Blocks, Vector3d, Vector3d, Predicate)}, preferring a stand a walker
     * dropping at most {@code maxDrop} can walk away from: a step in a cliff face fits a body but
     * keeps it, so it is taken only when no nearby stand is open. Floods ground round each try, so
     * only for a lone stranded walker out in the field (a walled town reads as shut in).
     */
    @Nullable
    public static Vector3d findOpenStand(@Nonnull Blocks blocks,
                                         @Nonnull Vector3d from,
                                         @Nullable Vector3d destination,
                                         @Nonnull Predicate<Vector3d> bodyFits,
                                         int maxDrop) {
        return findStand(blocks, from, destination, bodyFits, maxDrop);
    }

    @Nullable
    private static Vector3d findStand(@Nonnull Blocks blocks,
                                      @Nonnull Vector3d from,
                                      @Nullable Vector3d destination,
                                      @Nonnull Predicate<Vector3d> bodyFits,
                                      @Nullable Integer maxDrop) {
        int cx = (int) Math.floor(from.x);
        int cz = (int) Math.floor(from.z);
        int feet = (int) Math.floor(from.y + 0.01);
        double fromToDest = destination != null ? horizontal(from.x, from.z, destination) : 0.0;
        List<double[]> candidates = new ArrayList<>();
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                double reach = Math.sqrt((double) dx * dx + (double) dz * dz);
                if (reach > SEARCH_RADIUS) continue;
                int x = cx + dx;
                int z = cz + dz;
                int floor = floorIn(blocks, x, z, feet);
                if (floor == Integer.MIN_VALUE || !blocks.allowed(x, floor, z)) continue;
                double sx = x + 0.5;
                double sz = z + 0.5;
                double score = reach;
                if (destination != null) {
                    score += TOWARD_DESTINATION_WEIGHT * (horizontal(sx, sz, destination) - fromToDest);
                }
                candidates.add(new double[] { score, sx, floor + 1, sz });
            }
        }
        candidates.sort((a, b) -> Double.compare(a[0], b[0]));
        Vector3d shutIn = null;
        int tried = 0;
        for (double[] c : candidates) {
            Vector3d stand = new Vector3d(c[1], c[2], c[3]);
            if (!bodyFits.test(stand)) continue;
            if (maxDrop == null || hollow(blocks, stand, maxDrop) == null) return stand;
            if (shutIn == null) shutIn = stand;
            if (++tried >= MAX_RIM_TRIES) break;
        }
        return shutIn;
    }

    /** As {@link #hollow(Blocks, Vector3d, int)} for a caravan's drop. */
    @Nullable
    public static Map<Long, Integer> hollow(@Nonnull Blocks blocks, @Nonnull Vector3d pos) {
        return hollow(blocks, pos, MAX_DROP);
    }

    /**
     * The ground a walker at {@code pos} can cover, as column key to floor height, when it is a
     * hollow: walled in by climbs of more than {@link #STEP_UP}, swimming water, drops beyond
     * {@code maxDrop} or barriers, never reaching {@link #HOLLOW_RADIUS} blocks away. Returns null
     * for open ground, or when an unloaded or settlement column is in reach (it may be the way out).
     * Units drop into a cave mouth or quarry but cannot climb out, as in the dry riverbed; a unit
     * knocked onto a step in a cliff face can neither climb on nor walk down.
     *
     * <p>Columns farthest from the unit are followed first, so open ground is recognised after a
     * few dozen columns; only a real hollow is filled completely.
     */
    @Nullable
    public static Map<Long, Integer> hollow(@Nonnull Blocks blocks, @Nonnull Vector3d pos, int maxDrop) {
        int cx = (int) Math.floor(pos.x);
        int cz = (int) Math.floor(pos.z);
        int feet = (int) Math.floor(pos.y + 0.01);
        int start = Integer.MIN_VALUE;
        for (int y = feet - 1; y >= feet - 2; y--) {
            if (blocks.solidId(cx, y, cz) != null) {
                start = y;
                break;
            }
        }
        if (start == Integer.MIN_VALUE) return null;
        Map<Long, Integer> floors = new HashMap<>();
        PriorityQueue<int[]> open = new PriorityQueue<>((a, b) -> Integer.compare(b[3], a[3]));
        floors.put(key(cx, cz), start);
        open.add(new int[] { cx, cz, start, 0 });
        int radiusSq = HOLLOW_RADIUS * HOLLOW_RADIUS;
        while (!open.isEmpty()) {
            int[] at = open.poll();
            if (at[3] >= radiusSq) return null;
            for (int[] d : SIDES) {
                int x = at[0] + d[0];
                int z = at[1] + d[1];
                long k = key(x, z);
                if (floors.containsKey(k)) continue;
                if (!blocks.loaded(x, z)) return null;
                int floor = stepFloor(blocks, x, z, at[2], maxDrop);
                if (floor == Integer.MIN_VALUE) continue;
                if (!blocks.allowed(x, floor, z)) return null;
                floors.put(k, floor);
                if (floors.size() > MAX_HOLLOW_COLUMNS) return null;
                int dx = x - cx;
                int dz = z - cz;
                open.add(new int[] { x, z, floor, dx * dx + dz * dz });
            }
        }
        return floors;
    }

    /** As {@link #findRimStand(Blocks, Vector3d, Map, Vector3d, Predicate, int)} for a caravan's drop. */
    @Nullable
    public static Vector3d findRimStand(@Nonnull Blocks blocks,
                                        @Nonnull Vector3d from,
                                        @Nonnull Map<Long, Integer> hollow,
                                        @Nullable Vector3d destination,
                                        @Nonnull Predicate<Vector3d> bodyFits) {
        return findRimStand(blocks, from, hollow, destination, bodyFits, MAX_DROP);
    }

    /**
     * Nearest stand outside {@code hollow}, leaning toward {@code destination}: the lowest walkable
     * floor of a column the hollow does not cover (or one above the hollow's own floor there, such
     * as the ground over a cave's overhang), up to {@link #RIM_RISE} above the unit. A stand that is
     * itself shut in for a walker dropping at most {@code maxDrop} (a rock pillar inside the pit) is
     * passed over.
     */
    @Nullable
    public static Vector3d findRimStand(@Nonnull Blocks blocks,
                                        @Nonnull Vector3d from,
                                        @Nonnull Map<Long, Integer> hollow,
                                        @Nullable Vector3d destination,
                                        @Nonnull Predicate<Vector3d> bodyFits,
                                        int maxDrop) {
        int cx = (int) Math.floor(from.x);
        int cz = (int) Math.floor(from.z);
        int feet = (int) Math.floor(from.y + 0.01);
        double fromToDest = destination != null ? horizontal(from.x, from.z, destination) : 0.0;
        List<double[]> candidates = new ArrayList<>();
        for (int dx = -HOLLOW_RADIUS; dx <= HOLLOW_RADIUS; dx++) {
            for (int dz = -HOLLOW_RADIUS; dz <= HOLLOW_RADIUS; dz++) {
                double reach = Math.sqrt((double) dx * dx + (double) dz * dz);
                if (reach > HOLLOW_RADIUS) continue;
                int x = cx + dx;
                int z = cz + dz;
                Integer inside = hollow.get(key(x, z));
                int floor = lowestFloorAbove(blocks, x, z, inside != null ? inside + STEP_UP + 1 : feet - SEARCH_DOWN,
                        feet + RIM_RISE);
                if (floor == Integer.MIN_VALUE || !blocks.allowed(x, floor, z)) continue;
                double score = reach;
                if (destination != null) {
                    score += TOWARD_DESTINATION_WEIGHT * (horizontal(x + 0.5, z + 0.5, destination) - fromToDest);
                }
                candidates.add(new double[] { score, x + 0.5, floor + 1, z + 0.5 });
            }
        }
        candidates.sort((a, b) -> Double.compare(a[0], b[0]));
        int tried = 0;
        for (double[] c : candidates) {
            Vector3d stand = new Vector3d(c[1], c[2], c[3]);
            if (!bodyFits.test(stand)) continue;
            if (hollow(blocks, stand, maxDrop) == null) return stand;
            if (++tried >= MAX_RIM_TRIES) break;
        }
        return null;
    }

    /** Shut-in stands looked past before giving up on lifting the unit this time. */
    static final int MAX_RIM_TRIES = 12;

    private static final int[][] SIDES = { {1, 0}, {-1, 0}, {0, 1}, {0, -1} };

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    /**
     * Floor a walker standing on {@code from} reaches in the next column: one block up or up to
     * {@code maxDrop} down, with two free cells above and no water deeper than a wade.
     */
    static int stepFloor(@Nonnull Blocks blocks, int x, int z, int from, int maxDrop) {
        for (int y = from + STEP_UP; y >= from - maxDrop; y--) {
            String id = blocks.solidId(x, y, z);
            if (id == null) continue;
            if (isBarrier(id) || blocks.solidId(x, y + 1, z) != null || blocks.solidId(x, y + 2, z) != null) {
                return Integer.MIN_VALUE;
            }
            if (blocks.fluid(x, y + 1, z) && blocks.fluid(x, y + 2, z)) return Integer.MIN_VALUE;
            return y;
        }
        return Integer.MIN_VALUE;
    }

    /** Lowest standable floor in {@code [lowY, highY]}: solid, two free dry cells above, not a barrier. */
    static int lowestFloorAbove(@Nonnull Blocks blocks, int x, int z, int lowY, int highY) {
        for (int y = lowY; y <= highY; y++) {
            String id = blocks.solidId(x, y, z);
            if (id == null || blocks.solidId(x, y + 1, z) != null || blocks.solidId(x, y + 2, z) != null) continue;
            if (isBarrier(id) || isDryRiverbedPair(id, blocks.solidId(x, y - 1, z)) || blocks.fluid(x, y + 1, z)) {
                return Integer.MIN_VALUE;
            }
            return y;
        }
        return Integer.MIN_VALUE;
    }

    /**
     * Feet height of a walkable stand in column ({@code x}, {@code z}) within the search band
     * around {@code feet}, or NaN when the column is blocked, wet, a barrier or not allowed.
     */
    public static double standFeetY(@Nonnull Blocks blocks, int x, int z, int feet) {
        int floor = floorIn(blocks, x, z, feet);
        if (floor == Integer.MIN_VALUE || !blocks.allowed(x, floor, z)) return Double.NaN;
        return floor + 1.0;
    }

    /** Columns a caller may use on top of the loaded-chunk check. */
    public interface ColumnFilter {
        boolean allowed(int x, int floorY, int z);
    }

    /** Live world blocks: solid blocks by material, fluid from the chunk store. World thread only. */
    @Nonnull
    public static Blocks worldBlocks(@Nonnull com.hypixel.hytale.server.core.universe.world.World world,
                                     @Nonnull ColumnFilter filter) {
        return new Blocks() {
            @Override
            public String solidId(int x, int y, int z) {
                var type = util.compat.ChunkBlockAccess.blockTypeAt(world, x, y, z);
                return type != null && type.getMaterial() == com.hypixel.hytale.protocol.BlockMaterial.Solid
                        ? type.getId() : null;
            }

            @Override
            public boolean fluid(int x, int y, int z) {
                return WaterColumn.hasFluidAt(world.getChunkStore(), x + 0.5, y + 0.5, z + 0.5);
            }

            @Override
            public boolean allowed(int x, int floorY, int z) {
                return util.compat.ChunkBlockAccess.chunkAt(world, x, z) != null && filter.allowed(x, floorY, z);
            }

            @Override
            public boolean loaded(int x, int z) {
                return util.compat.ChunkBlockAccess.chunkAt(world, x, z) != null;
            }
        };
    }

    /** Highest usable floor in the column within the search band, or MIN_VALUE. */
    static int floorIn(@Nonnull Blocks blocks, int x, int z, int feet) {
        for (int y = feet + SEARCH_UP - 1; y >= feet - SEARCH_DOWN - 1; y--) {
            String id = blocks.solidId(x, y, z);
            if (id == null) continue;
            if (isBarrier(id) || isDryRiverbedPair(id, blocks.solidId(x, y - 1, z))) return Integer.MIN_VALUE;
            if (blocks.solidId(x, y + 1, z) != null || blocks.solidId(x, y + 2, z) != null
                    || blocks.fluid(x, y + 1, z)) {
                return Integer.MIN_VALUE;
            }
            return y;
        }
        return Integer.MIN_VALUE;
    }

    private static double horizontal(double x, double z, @Nonnull Vector3d to) {
        return Math.hypot(x - to.x, z - to.z);
    }
}
