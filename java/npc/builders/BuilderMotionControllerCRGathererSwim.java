package npc.builders;

import javax.annotation.Nonnull;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.movement.controllers.MotionControllerDive;
import com.hypixel.hytale.server.npc.movement.controllers.builders.BuilderMotionControllerDive;

/** Surface buoyancy uses the engine's collision-tested Dive movement, including while idle. */
public final class BuilderMotionControllerCRGathererSwim extends BuilderMotionControllerDive {
    @Override @Nonnull
    public MotionControllerDive build(@Nonnull BuilderSupport support) {
        return new MotionControllerCRGathererSwim(support, this);
    }
}
