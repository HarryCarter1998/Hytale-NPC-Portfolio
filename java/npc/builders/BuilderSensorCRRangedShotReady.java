package npc.builders;

import javax.annotation.Nonnull;

import com.google.gson.JsonElement;
import com.hypixel.hytale.server.npc.asset.builder.BuilderDescriptorState;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.asset.builder.Feature;
import com.hypixel.hytale.server.npc.corecomponents.builders.BuilderSensorBase;
import com.hypixel.hytale.server.npc.instructions.Sensor;

import npc.SensorCRRangedShotReady;

public final class BuilderSensorCRRangedShotReady extends BuilderSensorBase {
    @Override
    @Nonnull
    public String getShortDescription() {
        return "True when a ranged clan unit can shoot: horizontal cap + world-ray LoS";
    }

    @Override
    @Nonnull
    public String getLongDescription() {
        return getShortDescription();
    }

    @Override
    @Nonnull
    public Sensor build(@Nonnull BuilderSupport builderSupport) {
        return new SensorCRRangedShotReady(this, builderSupport);
    }

    @Override
    @Nonnull
    public BuilderDescriptorState getBuilderDescriptorState() {
        return BuilderDescriptorState.Stable;
    }

    @Override
    @Nonnull
    public BuilderSensorCRRangedShotReady readConfig(@Nonnull JsonElement data) {
        provideFeature(Feature.LiveEntity);
        provideFeature(Feature.Position);
        return this;
    }
}
