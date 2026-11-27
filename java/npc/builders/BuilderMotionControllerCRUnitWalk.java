package npc.builders;

import javax.annotation.Nonnull;

import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.movement.controllers.MotionControllerWalk;
import com.hypixel.hytale.server.npc.movement.controllers.builders.BuilderMotionControllerWalk;

/** The vanilla walk, building {@link MotionControllerCRUnitWalk} (caravans keep their own nav box and turning circle). */
public final class BuilderMotionControllerCRUnitWalk extends BuilderMotionControllerWalk {

    @Nonnull
    @Override
    public MotionControllerWalk build(@Nonnull BuilderSupport builderSupport) {
        return new MotionControllerCRUnitWalk(this, builderSupport);
    }
}
