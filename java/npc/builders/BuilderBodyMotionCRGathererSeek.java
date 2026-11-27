package npc.builders;

import javax.annotation.Nonnull;

import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.movement.BodyMotionFind;
import com.hypixel.hytale.server.npc.corecomponents.movement.builders.BuilderBodyMotionFind;

/** Vanilla {@code Seek} whose route planning charges extra for swimming; same JSON keys as {@code Seek}. */
public final class BuilderBodyMotionCRGathererSeek extends BuilderBodyMotionFind {

    @Override
    @Nonnull
    public BodyMotionFind build(@Nonnull BuilderSupport support) {
        return new BodyMotionCRGathererSeek(this, support);
    }
}
