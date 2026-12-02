package util.pathfinding;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * One realm's walking map: for every scanned block column, the height a walker stands at and
 * whether it is deep water. Everything that walks asks this one map, so a lake, a cliff or a bridge
 * is the same fact for a unit, a caravan, a gatherer and a clan brain.
 *
 * <p>Stored per chunk and filled in as chunks are scanned; a column nobody has scanned reads
 * {@link #UNKNOWN} and is taken as open ground until it is. Chunks are replaced whole, never
 * edited, so any thread may read while the world thread scans.
 *
 * <p>A cell is a short: the standing height in the low bits plus {@link #WATER} or {@link #ROUGH}. The other flags
 * ({@link #WALL}, {@link #FLAT}, {@link #BREAK}) are never stored here; a search lays them over
 * the terrain for whoever is asking (see {@link NavSearch.Source}).
 */
public final class NavGrid {
    /** Blocks along a chunk's side, and the shift and mask that go with it. */
    public static final int CHUNK_BITS = 5, CHUNK = 1 << CHUNK_BITS, CHUNK_MASK = CHUNK - 1;
    public static final int CHUNK_CELLS = CHUNK * CHUNK;

    /** A column nobody has scanned yet: open ground of unknown height. */
    public static final short UNKNOWN = Short.MIN_VALUE;
    /** Standing height (the block a walker's feet are in). */
    public static final int HEIGHT_MASK = 0x03FF;
    /** Water a walker would have to swim. */
    public static final int WATER = 0x0400;
    /** A standing wall, or a doorway shut to the walker asking. */
    public static final int WALL = 0x0800;
    /** A doorway or breach: level ground whatever the scanned height says. */
    public static final int FLAT = 0x1000;
    /** A wall or shut door the walker asking can break through, at a price. */
    public static final int BREAK = 0x2000;
    /**
     * Slow going: water shallow enough to wade, or a fence to climb over. Open, but nobody crosses
     * it for choice.
     */
    public static final int ROUGH = 0x4000;

    /** {@code changedAt}: the map's {@link #version()} when a scan last changed what this chunk says. */
    private record Chunk(@Nonnull short[] cells, long scannedAtMs, boolean stale, long changedAt) { }

    private final ConcurrentHashMap<Long, Chunk> chunks = new ConcurrentHashMap<>();
    private final AtomicLong version = new AtomicLong();

    public static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }

    public static int keyX(long key) {
        return (int) (key >> 32);
    }

    public static int keyZ(long key) {
        return (int) key;
    }

    /** The cell at a block column, or {@link #UNKNOWN}. */
    public short cell(int x, int z) {
        Chunk chunk = chunks.get(chunkKey(x >> CHUNK_BITS, z >> CHUNK_BITS));
        return chunk == null ? UNKNOWN : chunk.cells()[((z & CHUNK_MASK) << CHUNK_BITS) | (x & CHUNK_MASK)];
    }

    /** A scanned chunk's cells (row by row, z then x), or null. Never write to the array. */
    @Nullable
    public short[] chunk(int chunkX, int chunkZ) {
        Chunk chunk = chunks.get(chunkKey(chunkX, chunkZ));
        return chunk == null ? null : chunk.cells();
    }

    /** Stores a freshly scanned chunk. The array belongs to the grid from here on. */
    public void put(int chunkX, int chunkZ, @Nonnull short[] cells, long nowMs) {
        if (cells.length != CHUNK_CELLS) throw new IllegalArgumentException("chunk cells: " + cells.length);
        long key = chunkKey(chunkX, chunkZ);
        Chunk old = chunks.get(key);
        boolean changed = old == null || !java.util.Arrays.equals(old.cells(), cells);
        chunks.put(key, new Chunk(cells, nowMs, false, changed ? version.incrementAndGet() : old.changedAt()));
    }

    /** Blocks changed in this chunk: what is stored is served until the next scan replaces it. */
    public void markStale(int chunkX, int chunkZ) {
        chunks.computeIfPresent(chunkKey(chunkX, chunkZ),
                (key, chunk) -> chunk.stale() ? chunk : new Chunk(chunk.cells(), chunk.scannedAtMs(), true, chunk.changedAt()));
    }

    /** True when the chunk has never been scanned, was marked changed, or was scanned before {@code oldestMs}. */
    public boolean needsScan(int chunkX, int chunkZ, long oldestMs) {
        Chunk chunk = chunks.get(chunkKey(chunkX, chunkZ));
        return chunk == null || chunk.stale() || chunk.scannedAtMs() < oldestMs;
    }

    public boolean known(int chunkX, int chunkZ) {
        return chunks.containsKey(chunkKey(chunkX, chunkZ));
    }

    /** Whether a scan has changed what this chunk says since the map was at {@code version}. */
    public boolean changedSince(long chunkKey, long version) {
        Chunk chunk = chunks.get(chunkKey);
        return chunk != null && chunk.changedAt() > version;
    }

    /** Goes up whenever a scan changed what the map says. */
    public long version() {
        return version.get();
    }

    public int chunkCount() {
        return chunks.size();
    }

    public void clear() {
        chunks.clear();
        version.incrementAndGet();
    }

    public static boolean unknown(short cell) {
        return cell == UNKNOWN;
    }

    public static int height(short cell) {
        return cell & HEIGHT_MASK;
    }

    public static short cell(int standY, boolean water) {
        return cell(standY, water, false);
    }

    /** {@code rough}: shallow water over the ground or a fence across it, when it is not deep {@code water}. */
    public static short cell(int standY, boolean water, boolean rough) {
        return (short) (Math.max(0, Math.min(HEIGHT_MASK, standY)) | (water ? WATER : rough ? ROUGH : 0));
    }
}
