package npc.builders;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3dc;

import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.movement.controllers.MotionControllerWalk;
import com.hypixel.hytale.server.npc.movement.controllers.ProbeMoveData;

import npc.GathererSwimPolicy;
import util.pathfinding.WaterColumn;

/**
 * Walk controller for NPC clan workers. While the gatherer seek is planning a route, steps through
 * deep water cost more so the route-finder only swims when it beats walking around.
 *
 * <p>The extra cost applies to {@link #waypointDistance(Vector3dc, Vector3dc)} only between
 * {@link #beginRoutePlanning} and {@link #endRoutePlanning}, and never inside {@link #probeMove}:
 * the route-finder compares probe distances with step lengths to detect blocked moves.
 */
public final class MotionControllerCRGathererWalk extends MotionControllerWalk {

    private final double waterPathCostMultiplier;

    @Nullable
    private ChunkStore planningChunkStore;
    private boolean insideProbe;

    public MotionControllerCRGathererWalk(@Nonnull BuilderMotionControllerCRGathererWalk builder,
                                                 @Nonnull BuilderSupport builderSupport) {
        super(builder, builderSupport);
        this.waterPathCostMultiplier = builder.getWaterPathCostMultiplier();
    }

    public void beginRoutePlanning(@Nonnull ChunkStore chunkStore) {
        this.planningChunkStore = chunkStore;
    }

    public void endRoutePlanning() {
        this.planningChunkStore = null;
    }

    @Override
    public double probeMove(@Nonnull Ref<EntityStore> ref,
                            @Nonnull ProbeMoveData probeMoveData,
                            @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        boolean wasInside = insideProbe;
        insideProbe = true;
        try {
            return super.probeMove(ref, probeMoveData, componentAccessor);
        } finally {
            insideProbe = wasInside;
        }
    }

    @Override
    public double waypointDistance(@Nonnull Vector3dc p, @Nonnull Vector3dc q) {
        double distance = super.waypointDistance(p, q);
        ChunkStore chunkStore = planningChunkStore;
        if (chunkStore == null || insideProbe || waterPathCostMultiplier <= 1.0
                || distance > GathererSwimPolicy.MAX_COSTED_STEP) {
            return distance;
        }
        double midX = (p.x() + q.x()) * 0.5;
        double midY = (p.y() + q.y()) * 0.5 + GathererSwimPolicy.CHEST_HEIGHT;
        double midZ = (p.z() + q.z()) * 0.5;
        boolean deep = WaterColumn.hasFluidAt(chunkStore, midX, midY, midZ);
        return distance * GathererSwimPolicy.stepCostFactor(deep, waterPathCostMultiplier);
    }
}
