package npc.builders;

import javax.annotation.Nonnull;

import com.google.gson.JsonElement;
import com.hypixel.hytale.server.npc.asset.builder.BuilderDescriptorState;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.asset.builder.Feature;
import com.hypixel.hytale.server.npc.corecomponents.builders.BuilderSensorBase;
import com.hypixel.hytale.server.npc.instructions.Sensor;

import npc.SensorCRGateCombatTarget;

/**
 * Builder for {@link SensorCRGateCombatTarget}. Registered as the {@code CRGateCombatTarget}
 * core component type in {@code ContestedRealmsPlugin} so role JSON can reference
 * {@code "Sensor": { "Type": "CRGateCombatTarget" }}.
 */
public final class BuilderSensorCRGateCombatTarget extends BuilderSensorBase {
    @Override
    @Nonnull
    public String getShortDescription() {
        return "Provides gate position as combat target for GATE_BATTER units (MaintainDistance + Aim)";
    }

    @Override
    @Nonnull
    public String getLongDescription() {
        return getShortDescription();
    }

    @Override
    @Nonnull
    public Sensor build(@Nonnull BuilderSupport builderSupport) {
        return new SensorCRGateCombatTarget(this, builderSupport);
    }

    @Override
    @Nonnull
    public BuilderDescriptorState getBuilderDescriptorState() {
        return BuilderDescriptorState.Stable;
    }

    @Override
    @Nonnull
    public BuilderSensorCRGateCombatTarget readConfig(@Nonnull JsonElement data) {
        provideFeature(Feature.LiveEntity);
        provideFeature(Feature.Position);
        return this;
    }
}