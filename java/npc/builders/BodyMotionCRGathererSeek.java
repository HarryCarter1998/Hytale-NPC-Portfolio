package npc.builders;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.movement.BodyMotionFind;
import com.hypixel.hytale.server.npc.corecomponents.movement.builders.BuilderBodyMotionFind;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.movement.controllers.MotionController;

import npc.NpcClanGatherer;
import service.RealmInstance;
import service.PluginContext;
import util.pathfinding.ClanUnitGatePathFilter;

public final class BodyMotionCRGathererSeek extends BodyMotionFind {

    public BodyMotionCRGathererSeek(@Nonnull BuilderBodyMotionFind builder,
                                           @Nonnull BuilderSupport support) {
        super(builder, support);
    }

    @Override
    public void deactivate(@Nonnull Ref<EntityStore> ref,
                           @Nonnull ExecutionSupport executionSupport,
                           @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        probeMoveData.setBlockCollisionFilter(null);
        super.deactivate(ref, executionSupport, componentAccessor);
    }

    @Override
    protected boolean startPathFinder(@Nonnull Ref<EntityStore> ref,
                                      @Nonnull Vector3d position,
                                      @Nonnull ExecutionSupport executionSupport,
                                      @Nonnull MotionController activeMotionController,
                                      @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        installGateFilter(ref, componentAccessor, position);
        MotionControllerCRGathererWalk walk = beginPlanning(activeMotionController, componentAccessor);
        try {
            return super.startPathFinder(ref, position, executionSupport, activeMotionController, componentAccessor);
        } finally {
            endPlanning(walk);
        }
    }

    @Override
    protected boolean continuePathFinder(@Nonnull Ref<EntityStore> ref,
                                         @Nonnull MotionController activeMotionController,
                                         @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        MotionControllerCRGathererWalk walk = beginPlanning(activeMotionController, componentAccessor);
        try {
            return super.continuePathFinder(ref, activeMotionController, componentAccessor);
        } finally {
            endPlanning(walk);
        }
    }

    /** Own-clan gates open as the gatherer approaches, so A* may route through them while shut. */
    private void installGateFilter(@Nonnull Ref<EntityStore> ref,
                                   @Nonnull ComponentAccessor<EntityStore> componentAccessor,
                                   @Nonnull Vector3d position) {
        PluginContext ctx = PluginContext.get();
        NpcClanGatherer gatherer = componentAccessor.getComponent(ref, NpcClanGatherer.getComponentType());
        EntityStore entityStore = componentAccessor.getExternalData();
        RealmInstance realm = ctx != null && entityStore != null
                ? ctx.getGameState().realmForWorld(entityStore.getWorld()) : null;
        if (realm != null && entityStore != null && gatherer != null && gatherer.getOwnerClanUuid() != null) {
            ctx.getGameState().getFortificationDoors().anticipate(entityStore.getWorld(), realm,
                    gatherer.getOwnerClanUuid(), position, getLastTargetPosition());
        }
        probeMoveData.setBlockCollisionFilter(
                realm != null && gatherer != null && gatherer.getOwnerClanUuid() != null
                        ? ClanUnitGatePathFilter.forGatherer(ctx.getGameState(), realm, gatherer.getOwnerClanUuid())
                        : null);
    }

    @Nullable
    private static MotionControllerCRGathererWalk beginPlanning(
            @Nonnull MotionController activeMotionController,
            @Nonnull ComponentAccessor<EntityStore> componentAccessor) {
        if (!(activeMotionController instanceof MotionControllerCRGathererWalk walk)) {
            return null;
        }
        EntityStore entityStore = componentAccessor.getExternalData();
        World world = entityStore != null ? entityStore.getWorld() : null;
        if (world == null) {
            return null;
        }
        walk.beginRoutePlanning(world.getChunkStore());
        return walk;
    }

    private static void endPlanning(@Nullable MotionControllerCRGathererWalk walk) {
        if (walk != null) {
            walk.endRoutePlanning();
        }
    }
}
