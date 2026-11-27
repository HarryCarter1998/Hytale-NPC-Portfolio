package npc.builders;

import javax.annotation.Nonnull;

import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.movement.BodyMotionFind;
import com.hypixel.hytale.server.npc.corecomponents.movement.builders.BuilderBodyMotionFind;

import config.ContestedRealmsConfig;

abstract class BuilderBodyMotionCRSeekBase extends BuilderBodyMotionFind {
    static final double RETRY_AFTER_GOAL_MOVED_BLOCKS = 4.0;

    @Override
    @Nonnull
    public BodyMotionFind build(@Nonnull BuilderSupport support) {
        return new BodyMotionCRGateSeek(this, support);
    }

    @Override
    public double getRelativeSpeed(@Nonnull BuilderSupport support) {
        return 1.0;
    }

    @Override
    public double getRelativeSpeedWaypoint(@Nonnull BuilderSupport support) {
        return 1.0;
    }

    @Override
    public double getStopDistance(@Nonnull BuilderSupport support) {
        return ContestedRealmsConfig.get().clanUnitOrderStopDistance();
    }

    @Override
    public double getAbortDistance(@Nonnull BuilderSupport support) {
        return ContestedRealmsConfig.get().clanUnitSeekAbortDistance();
    }

    @Override
    public int getMaxTotalNodes(@Nonnull BuilderSupport support) {
        return ContestedRealmsConfig.get().clanUnitPathfinding().maxTotalNodes;
    }

    @Override
    public int getMaxOpenNodes(@Nonnull BuilderSupport support) {
        return ContestedRealmsConfig.get().clanUnitPathfinding().maxOpenNodes;
    }

    @Override
    public int getMaxPathLength(@Nonnull BuilderSupport support) {
        return ContestedRealmsConfig.get().clanUnitPathfinding().maxPathLength;
    }

    /**
     * After a failed search, wait for the goal to move a few blocks before trying again. The
     * engine default (1 block) retried the same hopeless search on every squad-waypoint wobble.
     */
    @Override
    public double getMinMoveDistanceWait(@Nonnull BuilderSupport support) {
        return RETRY_AFTER_GOAL_MOVED_BLOCKS;
    }

    /** Back off from the first failure rather than the engine default of the fourth. */
    @Override
    public int getThrottleIgnoreCount(@Nonnull BuilderSupport support) {
        return 1;
    }

    @Override
    public int getNodesPerTick(@Nonnull BuilderSupport support) {
        return ContestedRealmsConfig.get().clanUnitPathfinding().stepsPerTick;
    }
}
