package util.pathfinding;

import javax.annotation.Nonnull;

import com.hypixel.hytale.math.util.MathUtil;
import com.hypixel.hytale.server.core.asset.type.fluid.Fluid;
import com.hypixel.hytale.server.core.modules.collision.WorldUtil;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;

/** Reads how deep the water is at a position. World thread only. */
public final class WaterColumn {

    private static final int MAX_SCAN = 12;

    private WaterColumn() {}

    public static boolean hasFluidAt(@Nonnull ChunkStore chunkStore, double x, double y, double z) {
        return WorldUtil.getFluidIdAtPosition(chunkStore, MathUtil.floor(x), MathUtil.floor(y), MathUtil.floor(z))
                != Fluid.EMPTY_ID;
    }

    /** Top of the connected water column, or NaN when the feet are dry. */
    public static double surfaceYAt(@Nonnull ChunkStore chunkStore, double x, double y, double z) {
        int bx = MathUtil.floor(x), by = MathUtil.floor(y + 0.1), bz = MathUtil.floor(z);
        if (WorldUtil.getFluidIdAtPosition(chunkStore, bx, by, bz) == Fluid.EMPTY_ID) return Double.NaN;
        int top = by;
        while (top - by < MAX_SCAN && WorldUtil.getFluidIdAtPosition(chunkStore, bx, top + 1, bz) != Fluid.EMPTY_ID) top++;
        return top + 1.0;
    }

    /**
     * Whole water blocks in the column through the block holding {@code y}; 0 when that block is dry.
     * A worker on the bed and one floating above it in the same column read the same depth.
     */
    public static int depthAt(@Nonnull ChunkStore chunkStore, double x, double y, double z) {
        int bx = MathUtil.floor(x);
        int bz = MathUtil.floor(z);
        int by = MathUtil.floor(y + 0.1);
        if (WorldUtil.getFluidIdAtPosition(chunkStore, bx, by, bz) == Fluid.EMPTY_ID) {
            return 0;
        }
        int top = by;
        while (top - by < MAX_SCAN && WorldUtil.getFluidIdAtPosition(chunkStore, bx, top + 1, bz) != Fluid.EMPTY_ID) {
            top++;
        }
        int bottom = by;
        while (by - bottom < MAX_SCAN && WorldUtil.getFluidIdAtPosition(chunkStore, bx, bottom - 1, bz) != Fluid.EMPTY_ID) {
            bottom--;
        }
        return top - bottom + 1;
    }
}
