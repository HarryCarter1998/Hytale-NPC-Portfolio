package npc.builders;

import javax.annotation.Nonnull;

import com.google.gson.JsonElement;
import com.hypixel.hytale.server.npc.asset.builder.BuilderDescriptorState;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.asset.builder.Feature;
import com.hypixel.hytale.server.npc.corecomponents.builders.BuilderSensorBase;
import com.hypixel.hytale.server.npc.instructions.Sensor;

import npc.SensorCRCombatTarget;

/**
 * Builder for {@link SensorCRCombatTarget}. Registered as the {@code CRCombatTarget}
 * core component type in {@code ContestedRealmsPlugin} so role JSON can reference
 * {@code "Sensor": { "Type": "CRCombatTarget" }}.
 */
public final class BuilderSensorCRCombatTarget extends BuilderSensorBase {
    @Override
    @Nonnull
    public String getShortDescription() {
        return "Provides the mod-assigned Contested Realms combat target (LockedTarget slot)";
    }

    @Override
    @Nonnull
    public String getLongDescription() {
        return getShortDescription();
    }

    @Override
    @Nonnull
    public Sensor build(@Nonnull BuilderSupport builderSupport) {
        return new SensorCRCombatTarget(this, builderSupport);
    }

    @Override
    @Nonnull
    public BuilderDescriptorState getBuilderDescriptorState() {
        return BuilderDescriptorState.Stable;
    }

    @Override
    @Nonnull
    public BuilderSensorCRCombatTarget readConfig(@Nonnull JsonElement data) {
        provideFeature(Feature.LiveEntity);
        provideFeature(Feature.Position);
        return this;
    }
}
