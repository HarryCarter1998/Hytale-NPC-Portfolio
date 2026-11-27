package npc.builders;

import javax.annotation.Nonnull;

import com.google.gson.JsonElement;
import com.hypixel.hytale.server.npc.asset.builder.BuilderDescriptorState;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.asset.builder.Feature;
import com.hypixel.hytale.server.npc.corecomponents.builders.BuilderSensorBase;
import com.hypixel.hytale.server.npc.instructions.Sensor;

import npc.SensorCRGathererTarget;

public final class BuilderSensorCRGathererTarget extends BuilderSensorBase {
    private boolean hunting;

    public boolean isHunting() {
        return hunting;
    }

    @Override
    @Nonnull
    public String getShortDescription() {
        return "Provides the NPC clan gatherer harvest-block target position";
    }

    @Override
    @Nonnull
    public String getLongDescription() {
        return getShortDescription();
    }

    @Override
    @Nonnull
    public Sensor build(@Nonnull BuilderSupport builderSupport) {
        return new SensorCRGathererTarget(this, builderSupport);
    }

    @Override
    @Nonnull
    public BuilderDescriptorState getBuilderDescriptorState() {
        return BuilderDescriptorState.Stable;
    }

    @Override
    @Nonnull
    public BuilderSensorCRGathererTarget readConfig(@Nonnull JsonElement data) {
        getBoolean(data, "Hunting", v -> hunting = v, false, BuilderDescriptorState.Stable,
                "Match only animal-chasing jobs (true) or only block harvest jobs (false)", null);
        provideFeature(Feature.Position);
        return this;
    }
}
