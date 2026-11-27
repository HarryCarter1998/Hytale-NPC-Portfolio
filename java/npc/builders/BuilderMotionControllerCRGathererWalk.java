package npc.builders;

import javax.annotation.Nonnull;

import com.google.gson.JsonElement;
import com.hypixel.hytale.server.npc.asset.builder.BuilderDescriptorState;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.asset.builder.validators.DoubleSingleValidator;
import com.hypixel.hytale.server.npc.movement.controllers.MotionControllerWalk;
import com.hypixel.hytale.server.npc.movement.controllers.builders.BuilderMotionControllerWalk;

/** Walk controller for NPC clan workers that adds a water cost to route planning. */
public final class BuilderMotionControllerCRGathererWalk extends BuilderMotionControllerWalk {

    private double waterPathCostMultiplier = 1.5;

    @Nonnull
    @Override
    public MotionControllerWalk build(@Nonnull BuilderSupport builderSupport) {
        return new MotionControllerCRGathererWalk(this, builderSupport);
    }

    @Nonnull
    @Override
    public BuilderMotionControllerWalk readConfig(@Nonnull JsonElement data) {
        super.readConfig(data);
        getDouble(data, "WaterPathCostMultiplier", v -> this.waterPathCostMultiplier = v, 1.5,
                DoubleSingleValidator.greaterEqual0(), BuilderDescriptorState.Experimental,
                "Route cost of a step through deep water relative to walking (1 = no penalty)", null);
        return this;
    }

    public double getWaterPathCostMultiplier() {
        return waterPathCostMultiplier;
    }
}
