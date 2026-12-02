package util.pathfinding;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.fluid.Fluid;
import com.hypixel.hytale.server.core.modules.collision.WorldUtil;
import com.hypixel.hytale.server.core.universe.world.World;

import config.ItemIds;
import util.compat.ChunkBlockAccess;
import util.compat.LoadedChunk;

/**
 * River bridges of one realm world, found from their planked decks. Walking units never step into
 * water, and a long A* search rarely finds the detour to a bridge, so marches that would cross a
 * river are routed over the best bridge instead (see {@link npc.TravelLegPlanner}).
 *
 * <p>Bridges are player-built, so this class only knows what it can see: a chunk scan finds deck
 * planks near the bank, clusters them into crossings and names each crossing's two ends.
 *
 * <p>Realm-owned and runtime only; world thread only. Chunks are scanned once, when first asked about;
 * one that is not in memory is loaded in the background and scanned when it arrives.
 */
public final class RiverBridges {
    /** Deck levels searched around the water surface where the line meets the river. */
    private static final int DECK_BELOW_WATER = 2, DECK_ABOVE_WATER = 10;
    /** Ends are placed this far past the over-water span, onto the bank. */
    static final double END_REACH = 3.0;
    /** Rails and posts stand this far past the deck's width on each side. */
    static final double RAIL_REACH = 1.0;
    /** Smallest over-water span that counts as a bridge rather than a stray plank. */
    static final int MIN_DECK_COLUMNS = 4;
    /** Water at least this many blocks deep is a river to bridge; shallower pools are waded. */
    public static final int RIVER_DEPTH = 2;
    /** Line samples per block when looking for water between two points. */
    private static final double SAMPLE_STEP = 1.0;
    /**
     * A search that scanned every chunk and found no bridge looks again this many times as far: a
     * realm leaves the odd longer stretch of river unbridged, and a march that gives up stands at
     * the bank.
     */
    static final double WIDER_SEARCH = 2.0;
    /** How far around where a march meets water to scan nearby decks. */
    public static final double MARCH_SEARCH_RADIUS = 64.0;
    /** Rivers a planned walk is followed across before it is taken as passable. */
    static final int MAX_PLANNED_CROSSINGS = 4;
    /** Scanned chunks are dropped after this long so a broken or rebuilt bridge is noticed. */
    private static final long CHUNK_TTL_MS = 10L * 60_000L;

    /**
     * A bridge reduced to its two bank-side ends; {@code y} is the bank walking height and
     * {@code halfWidth} how far its deck and rails reach either side of the line between the ends.
     */
    public record Bridge(double ax, double az, double bx, double bz, double y, double halfWidth) {
        /** A deck three wide with a rail each side. */
        static final double DEFAULT_HALF_WIDTH = 2.5;

        public Bridge(double ax, double az, double bx, double bz, double y) {
            this(ax, az, bx, bz, y, DEFAULT_HALF_WIDTH);
        }

        @Nonnull
        public Bridge withY(double walkingY) {
            return new Bridge(ax, az, bx, bz, walkingY, halfWidth);
        }

        /** Whether column {@code (x, z)} lies on the bridge: between its ends and within its width. */
        public boolean covers(int x, int z) {
            double cx = x + 0.5, cz = z + 0.5;
            double dx = bx - ax, dz = bz - az;
            double lengthSq = dx * dx + dz * dz;
            if (lengthSq <= 0) return false;
            double along = ((cx - ax) * dx + (cz - az) * dz) / lengthSq;
            // The ends lie on block edges, so this keeps every column of the span, ends included.
            if (along < 0 || along > 1) return false;
            double across = Math.abs((cx - ax) * dz - (cz - az) * dx) / Math.sqrt(lengthSq);
            return across < halfWidth;
        }

        @Nonnull
        Vector3d a() {
            return new Vector3d(ax, y, az);
        }

        @Nonnull
        Vector3d b() {
            return new Vector3d(bx, y, bz);
        }
    }

    private record ChunkDecks(long scannedAtMs, int minY, int maxY, @Nonnull List<int[]> columns) {
    }

    /** Columns whose deck is still being built: a half-finished bridge leads nowhere. */
    @FunctionalInterface
    public interface UnfinishedColumns {
        boolean contains(int x, int z);
    }

    private final Map<Long, ChunkDecks> chunks = new HashMap<>();
    private final Set<Long> loading = new HashSet<>();
    private final UnfinishedColumns unfinished;

    public RiverBridges() {
        this((x, z) -> false);
    }

    /** {@code unfinished} columns are left out of deck scans until {@link #forget} is called for them. */
    public RiverBridges(@Nonnull UnfinishedColumns unfinished) {
        this.unfinished = unfinished;
    }
    /** Whether the last {@link #near} scanned every chunk it covered (none still loading). */
    private boolean lastSearchComplete;

    /**
     * The two points to walk through to cross the river between {@code from} and {@code to}; an
     * empty array when the line meets water but no bridge is known near the crossing; {@code null}
     * when the straight line stays dry (as far as loaded chunks show).
     */
    @Nullable
    public Vector3d[] route(@Nonnull World world, @Nonnull Vector3d from, @Nonnull Vector3d to,
                            double searchRadius, long now) {
        Vector3d wet = firstWater(world, from, to);
        if (wet == null) {
            return null;
        }
        // The near end must be walkable from here: a bridge whose end lies across other water (a bend or
        // a second channel) drew marches into the river.
        java.util.function.Predicate<Vector3d> reachable = end -> firstWater(world, from, end) == null;
        int waterY = (int) wet.y;
        List<Bridge> candidates = new ArrayList<>(near(world, wet.x, wet.z, waterY, searchRadius, now));
        Vector3d[] route = choose(candidates, from, to, reachable);
        if (route == null && lastSearchComplete) {
            route = choose(near(world, wet.x, wet.z, waterY, searchRadius * WIDER_SEARCH, now),
                    from, to, reachable);
        }
        // Still water (a lake or pond) is walked round; a river longer than the detour search
        // still needs a bridge. Whichever walk is shorter wins.
        Vector3d[] detour = detour(world, from, to, now);
        if (detour != null && (route == null || walk(from, detour, to) < walk(from, route, to))) {
            route = detour;
        }
        return route != null ? route : new Vector3d[0];
    }

    /** Detours are shared by everyone walking from about here to about there for this long. */
    static final long DETOUR_TTL_MS = 30_000L;
    /** Blocks that count as "about here" for sharing a detour. */
    private static final int DETOUR_SHARE_BLOCKS = 8;
    private record Detour(long atMs, @Nullable Vector3d[] points) { }
    private final Map<Long, Detour> detours = new HashMap<>();

    /** Points round the water between {@code from} and {@code to} ({@link WaterDetour}), or null. */
    @Nullable
    private Vector3d[] detour(@Nonnull World world, @Nonnull Vector3d from, @Nonnull Vector3d to, long now) {
        long key = (((long) Math.floorDiv((int) from.x, DETOUR_SHARE_BLOCKS) & 0xFFFFL) << 48)
                | (((long) Math.floorDiv((int) from.z, DETOUR_SHARE_BLOCKS) & 0xFFFFL) << 32)
                | (((long) Math.floorDiv((int) to.x, DETOUR_SHARE_BLOCKS) & 0xFFFFL) << 16)
                | ((long) Math.floorDiv((int) to.z, DETOUR_SHARE_BLOCKS) & 0xFFFFL);
        Detour cached = detours.get(key);
        if (cached != null && now - cached.atMs() < DETOUR_TTL_MS) return cached.points();
        if (detours.size() > 256) detours.values().removeIf(d -> now - d.atMs() >= DETOUR_TTL_MS);
        var chunkStore = world.getChunkStore();
        var points = WaterDetour.around(from.x, from.z, to.x, to.z, (x, z) -> deepWaterAt(world, chunkStore, x, z));
        Vector3d[] out = null;
        if (points != null) {
            out = new Vector3d[points.size()];
            for (int i = 0; i < out.length; i++) {
                double[] p = points.get(i);
                out[i] = new Vector3d(p[0], walkingY(world, (int) Math.floor(p[0]), (int) Math.floor(p[1]), from.y), p[1]);
            }
        }
        detours.put(key, new Detour(now, out));
        return out;
    }

    /** Water a walker would have to swim at a column; ground not in memory counts as dry. */
    private static boolean deepWaterAt(@Nonnull World world, @Nonnull com.hypixel.hytale.server.core.universe.world.storage.ChunkStore chunkStore,
                                       int x, int z) {
        LoadedChunk chunk = ChunkBlockAccess.chunkAt(world, x, z);
        if (chunk == null) return false;
        int top = chunk.height(x & ChunkUtil.SIZE_MASK, z & ChunkUtil.SIZE_MASK);
        for (int y = top; y <= top + 1; y++) {
            if (WorldUtil.getFluidIdAtPosition(chunkStore, x, y, z) != Fluid.EMPTY_ID
                    && WaterColumn.depthAt(chunkStore, x, y, z) >= RIVER_DEPTH) {
                return true;
            }
        }
        return false;
    }

    /** Standing height on a column: one above its top block, or {@code fallback} when not loaded. */
    private static double walkingY(@Nonnull World world, int x, int z, double fallback) {
        LoadedChunk chunk = ChunkBlockAccess.chunkAt(world, x, z);
        return chunk != null ? chunk.height(x & ChunkUtil.SIZE_MASK, z & ChunkUtil.SIZE_MASK) + 1 : fallback;
    }

    /** Horizontal length of {@code from → points... → to}. */
    private static double walk(@Nonnull Vector3d from, @Nonnull Vector3d[] points, @Nonnull Vector3d to) {
        double total = 0.0;
        Vector3d at = from;
        for (Vector3d p : points) {
            total += horizontal(at, p);
            at = p;
        }
        return total + horizontal(at, to);
    }

    /**
     * Whether a march from {@code from} to {@code to} would stand at a bank: the way meets a river
     * that no known bridge crosses. Walking units never swim, so such a target cannot be reached on
     * foot until someone bridges the river. Ground not in memory counts as passable, as it does for
     * the march itself.
     */
    public boolean walkMeetsUnbridgedRiver(@Nonnull World world, @Nonnull Vector3d from, @Nonnull Vector3d to, long now) {
        Vector3d at = from;
        for (int i = 0; i < MAX_PLANNED_CROSSINGS; i++) {
            Vector3d[] route = route(world, at, to, MARCH_SEARCH_RADIUS, now);
            if (route == null) return false;
            if (route.length == 0) return true;
            at = route[route.length - 1];
        }
        return false;
    }

    /**
     * Picks the bridge and crossing direction with the shortest walk {@code from → end → end → to}.
     */
    @Nullable
    static Vector3d[] choose(@Nonnull List<Bridge> bridges, @Nonnull Vector3d from, @Nonnull Vector3d to) {
        return choose(bridges, from, to, end -> true);
    }

    /** As {@link #choose(List, Vector3d, Vector3d)}, only entering a bridge at an end {@code reachable} accepts. */
    @Nullable
    static Vector3d[] choose(@Nonnull List<Bridge> bridges, @Nonnull Vector3d from, @Nonnull Vector3d to,
                             @Nonnull java.util.function.Predicate<Vector3d> reachable) {
        Vector3d[] best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (Bridge bridge : bridges) {
            Vector3d a = bridge.a();
            Vector3d b = bridge.b();
            double ab = horizontal(from, a) + horizontal(b, to);
            double ba = horizontal(from, b) + horizontal(a, to);
            if (!reachable.test(a)) ab = Double.POSITIVE_INFINITY;
            if (!reachable.test(b)) ba = Double.POSITIVE_INFINITY;
            if (ab <= ba && ab < bestCost) {
                bestCost = ab;
                best = new Vector3d[]{a, b};
            } else if (ba < ab && ba < bestCost) {
                bestCost = ba;
                best = new Vector3d[]{b, a};
            }
        }
        return best;
    }

    /**
     * Drops the cached deck scans of every chunk the area touches, so a bridge just built there
     * (or a broken one) is seen on the next look rather than after the scan expires.
     */
    public void forget(int minX, int maxX, int minZ, int maxZ) {
        for (int cx = ChunkUtil.chunkCoordinate(minX); cx <= ChunkUtil.chunkCoordinate(maxX); cx++) {
            for (int cz = ChunkUtil.chunkCoordinate(minZ); cz <= ChunkUtil.chunkCoordinate(maxZ); cz++) {
                chunks.remove(ChunkUtil.indexChunk(cx, cz));
            }
        }
    }

    /** First point on the line whose surface is water, with {@code y} the water surface; null if dry. */
    @Nullable
    /** Whether a march would have to swim at a column (the test {@link #firstWater} makes); false for unloaded ground. */
    public static boolean swimAt(@Nonnull World world, int x, int z) {
        LoadedChunk chunk = ChunkBlockAccess.chunkAt(world, x, z);
        if (chunk == null) {
            return false;
        }
        var chunkStore = world.getChunkStore();
        int top = chunk.height(x & ChunkUtil.SIZE_MASK, z & ChunkUtil.SIZE_MASK);
        for (int y = top; y <= top + 1; y++) {
            if (WorldUtil.getFluidIdAtPosition(chunkStore, x, y, z) != Fluid.EMPTY_ID
                    && WaterColumn.depthAt(chunkStore, x, y, z) >= RIVER_DEPTH) {
                return true;
            }
        }
        return false;
    }

    public static Vector3d firstWater(@Nonnull World world, @Nonnull Vector3d from, @Nonnull Vector3d to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        double length = Math.sqrt(dx * dx + dz * dz);
        int steps = (int) Math.ceil(length / SAMPLE_STEP);
        var chunkStore = world.getChunkStore();
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            int x = (int) Math.floor(from.x + dx * t);
            int z = (int) Math.floor(from.z + dz * t);
            LoadedChunk chunk = ChunkBlockAccess.chunkAt(world, x, z);
            if (chunk == null) {
                return null; // unknown ground ahead: let the normal search handle it
            }
            int top = chunk.height(x & ChunkUtil.SIZE_MASK, z & ChunkUtil.SIZE_MASK);
            for (int y = top; y <= top + 1; y++) {
                // Units wade through ankle-deep pools; only a channel they would have to swim stops them.
                if (WorldUtil.getFluidIdAtPosition(chunkStore, x, y, z) != Fluid.EMPTY_ID
                        && WaterColumn.depthAt(chunkStore, x, y, z) >= RIVER_DEPTH) {
                    return new Vector3d(x + 0.5, y, z + 0.5);
                }
            }
        }
        return null;
    }

    @Nonnull
    private List<Bridge> near(@Nonnull World world, double x, double z, int waterY, double radius, long now) {
        int minY = waterY - DECK_BELOW_WATER;
        int maxY = waterY + DECK_ABOVE_WATER;
        List<int[]> columns = new ArrayList<>();
        boolean complete = true;
        int minCx = ChunkUtil.chunkCoordinate((int) Math.floor(x - radius));
        int maxCx = ChunkUtil.chunkCoordinate((int) Math.floor(x + radius));
        int minCz = ChunkUtil.chunkCoordinate((int) Math.floor(z - radius));
        int maxCz = ChunkUtil.chunkCoordinate((int) Math.floor(z + radius));
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                ChunkDecks decks = decks(world, cx, cz, minY, maxY, now);
                if (decks != null) {
                    columns.addAll(decks.columns());
                } else {
                    complete = false;
                }
            }
        }
        lastSearchComplete = complete;
        List<Bridge> bridges = cluster(columns);
        if (bridges.isEmpty()) {
            return bridges;
        }
        List<Bridge> corrected = new ArrayList<>(bridges.size());
        for (Bridge bridge : bridges) {
            corrected.add(bridge.withY(bankWalkingY(world, bridge)));
        }
        return corrected;
    }

    /**
     * The bridge deck arches above the banks, so the deck's highest plank is not a good
     * waypoint. Use the dry bank at each end instead; falls back to the detected deck height
     * when a chunk is not available.
     */
    private static double bankWalkingY(@Nonnull World world, @Nonnull Bridge bridge) {
        int a = groundY(world, bridge.ax(), bridge.az());
        int b = groundY(world, bridge.bx(), bridge.bz());
        if (a == Integer.MIN_VALUE || b == Integer.MIN_VALUE) {
            return bridge.y();
        }
        return Math.max(a, b) + 1.0;
    }

    private static int groundY(@Nonnull World world, double x, double z) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        LoadedChunk chunk = ChunkBlockAccess.chunkAt(world, bx, bz);
        return chunk == null ? Integer.MIN_VALUE
                : chunk.height(bx & ChunkUtil.SIZE_MASK, bz & ChunkUtil.SIZE_MASK);
    }

    @Nullable
    private ChunkDecks decks(@Nonnull World world, int cx, int cz, int minY, int maxY, long now) {
        long key = ChunkUtil.indexChunk(cx, cz);
        ChunkDecks cached = chunks.get(key);
        if (cached != null && now - cached.scannedAtMs() < CHUNK_TTL_MS
                && cached.minY() <= minY && cached.maxY() >= maxY) {
            return cached;
        }
        ChunkDecks scanned = scan(world, key, cx, cz, minY, maxY, now);
        if (scanned == null && loading.add(key)) {
            // Not in memory (common with no player nearby): load it and scan on arrival, so the
            // planner's next look finds the bridge.
            world.getChunkStore().getChunkReferenceAsync(key).whenCompleteAsync((ref, error) -> {
                loading.remove(key);
                if (error == null && ref != null && ref.isValid()) {
                    scan(world, key, cx, cz, minY, maxY, System.currentTimeMillis());
                }
            }, world);
        }
        return scanned;
    }

    @Nullable
    private ChunkDecks scan(@Nonnull World world, long key, int cx, int cz, int minY, int maxY, long now) {
        int baseX = cx << ChunkUtil.BITS;
        int baseZ = cz << ChunkUtil.BITS;
        LoadedChunk chunk = ChunkBlockAccess.chunkAt(world, baseX, baseZ);
        if (chunk == null) {
            return null;
        }
        Set<Integer> deckIds = new HashSet<>();
        for (String blockId : ItemIds.BRIDGE_DECK_BLOCK_IDS) {
            int index = BlockType.getAssetMap().getIndex(blockId);
            if (index != Integer.MIN_VALUE) {
                deckIds.add(index);
            }
        }
        if (deckIds.isEmpty()) {
            return null;
        }
        List<int[]> columns = new ArrayList<>();
        for (int lx = 0; lx < ChunkUtil.SIZE; lx++) {
            for (int lz = 0; lz < ChunkUtil.SIZE; lz++) {
                int wx = baseX + lx;
                int wz = baseZ + lz;
                if (unfinished.contains(wx, wz)) continue;
                for (int y = maxY; y >= minY; y--) {
                    if (!deckIds.contains(chunk.block(wx, y, wz))) {
                        continue;
                    }
                    // A deck spans open water or a dry bed; plank floors in settlements sit on ground.
                    if (chunk.block(wx, y - 1, wz) == BlockType.EMPTY_ID) {
                        columns.add(new int[]{wx, y, wz});
                    }
                    break;
                }
            }
        }
        ChunkDecks scanned = new ChunkDecks(now, minY, maxY, List.copyOf(columns));
        chunks.put(key, scanned);
        return scanned;
    }

    /** Deck pieces this close (blocks) are one bridge: humped bridges break their planks up with stairs. */
    static final int PIECE_GAP = 3;

    /** One group of touching deck columns. */
    private static final class Piece {
        int count, minX, maxX, minZ, maxZ, deckY;

        Piece(int x, int y, int z) {
            count = 1;
            minX = maxX = x;
            minZ = maxZ = z;
            deckY = y;
        }

        void add(@Nonnull Piece other) {
            count += other.count;
            minX = Math.min(minX, other.minX);
            maxX = Math.max(maxX, other.maxX);
            minZ = Math.min(minZ, other.minZ);
            maxZ = Math.max(maxZ, other.maxZ);
            deckY = Math.max(deckY, other.deckY);
        }

        boolean near(@Nonnull Piece other) {
            return minX - PIECE_GAP <= other.maxX && other.minX - PIECE_GAP <= maxX
                    && minZ - PIECE_GAP <= other.maxZ && other.minZ - PIECE_GAP <= maxZ;
        }
    }

    /** Groups deck columns into bridges; each bridge's ends lie past its long axis. */
    @Nonnull
    public static List<Bridge> cluster(@Nonnull List<int[]> columns) {
        Map<Long, int[]> byColumn = new HashMap<>();
        for (int[] c : columns) {
            byColumn.put(columnKey(c[0], c[2]), c);
        }
        List<Piece> pieces = new ArrayList<>();
        ArrayDeque<int[]> open = new ArrayDeque<>();
        while (!byColumn.isEmpty()) {
            int[] seed = byColumn.values().iterator().next();
            byColumn.remove(columnKey(seed[0], seed[2]));
            open.add(seed);
            Piece piece = new Piece(seed[0], seed[1], seed[2]);
            piece.count = 0;
            while (!open.isEmpty()) {
                int[] c = open.poll();
                piece.add(new Piece(c[0], c[1], c[2]));
                for (int ox = -1; ox <= 1; ox++) {
                    for (int oz = -1; oz <= 1; oz++) {
                        int[] next = byColumn.remove(columnKey(c[0] + ox, c[2] + oz));
                        if (next != null) {
                            open.add(next);
                        }
                    }
                }
            }
            pieces.add(piece);
        }
        // A humped bridge's plank runs are split by stairs (and rails); join pieces that nearly touch.
        boolean merged = true;
        while (merged) {
            merged = false;
            for (int i = 0; i < pieces.size() && !merged; i++) {
                for (int j = i + 1; j < pieces.size() && !merged; j++) {
                    if (pieces.get(i).near(pieces.get(j))) {
                        pieces.get(i).add(pieces.remove(j));
                        merged = true;
                    }
                }
            }
        }
        List<Bridge> bridges = new ArrayList<>();
        for (Piece piece : pieces) {
            if (piece.count < MIN_DECK_COLUMNS) {
                continue;
            }
            double midX = (piece.minX + piece.maxX + 1) / 2.0;
            double midZ = (piece.minZ + piece.maxZ + 1) / 2.0;
            double y = piece.deckY + 1.0;
            // Deck columns span the width; the rails stand one block further out each side.
            if (piece.maxZ - piece.minZ >= piece.maxX - piece.minX) {
                double halfWidth = (piece.maxX - piece.minX + 1) / 2.0 + RAIL_REACH;
                bridges.add(new Bridge(midX, piece.minZ - END_REACH, midX, piece.maxZ + 1 + END_REACH, y, halfWidth));
            } else {
                double halfWidth = (piece.maxZ - piece.minZ + 1) / 2.0 + RAIL_REACH;
                bridges.add(new Bridge(piece.minX - END_REACH, midZ, piece.maxX + 1 + END_REACH, midZ, y, halfWidth));
            }
        }
        return bridges;
    }

    private static long columnKey(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }

    private static double horizontal(@Nonnull Vector3d a, @Nonnull Vector3d b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }
}
