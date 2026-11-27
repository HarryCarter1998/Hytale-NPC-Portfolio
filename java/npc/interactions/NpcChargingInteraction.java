package npc.interactions;

import javax.annotation.Nonnull;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.ChargingInteraction;
import com.hypixel.hytale.server.npc.interactions.NPCInteractionSimulationHandler;

/** A held NPC click can pass through several charging stages, each with its own release limit. */
public final class NpcChargingInteraction extends ChargingInteraction {
    public static final BuilderCodec<NpcChargingInteraction> CODEC = BuilderCodec.builder(
            NpcChargingInteraction.class, NpcChargingInteraction::new, ChargingInteraction.CODEC).build();

    @Override
    protected void tick0(boolean firstRun, float time, @Nonnull InteractionType type,
                         @Nonnull InteractionContext context, @Nonnull CooldownHandler cooldown) {
        if (context.getInteractionManager().getInteractionSimulationHandler() instanceof NPCInteractionSimulationHandler) {
            // NPCs have a server-owned held click. Cap stale simulation state, but preserve
            // vanilla branching, damage timing and fork reconciliation on the server path.
            if (releaseHeldCharge(context.getClientState().chargeValue, time, highestChargeValue, allowIndefiniteHold)) {
                context.getClientState().chargeValue = highestChargeValue;
            }
        }
        super.tick0(firstRun, time, type, context, cooldown);
    }

    static boolean releaseHeldCharge(float chargeValue, float time, float maximum, boolean indefinite) {
        return chargeValue == -1f && !indefinite && maximum > 0f && time >= maximum;
    }

    @Override
    protected void simulateTick0(boolean firstRun, float time, @Nonnull InteractionType type,
                                 @Nonnull InteractionContext context, @Nonnull CooldownHandler cooldown) {
        var handler = context.getInteractionManager().getInteractionSimulationHandler();
        if (!(handler instanceof NPCInteractionSimulationHandler npc)) {
            super.simulateTick0(firstRun, time, type, context, cooldown);
            return;
        }
        float requested = npc.getChargeValue(firstRun, time, type, context, context.getEntity(), cooldown);
        npc.requestChargeTime(stageCharge(requested, highestChargeValue, allowIndefiniteHold));
        try {
            super.simulateTick0(firstRun, time, type, context, cooldown);
        } finally {
            npc.requestChargeTime(requested); // The following stage still receives the intended hold.
        }
    }

    static float stageCharge(float requested, float maximum, boolean indefinite) {
        float hold = Float.isFinite(requested) ? Math.max(0, requested) : 0;
        return !indefinite && maximum > 0 ? Math.min(hold, maximum) : hold;
    }
}
