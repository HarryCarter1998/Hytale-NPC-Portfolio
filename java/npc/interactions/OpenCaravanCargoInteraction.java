package npc.interactions;

import javax.annotation.Nonnull;

import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.protocol.InteractionState;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.SimpleInstantInteraction;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import model.Clan;
import npc.CaravanCargo;
import service.EntityUseService;
import service.RealmInstance;
import service.GameState;
import service.PluginContext;
import ui.CaravanCargoPage;
import util.compat.PlayerRefs;
import util.text.TinyMsg;
import service.ClanService;

/**
 * Custom F interaction for clan caravans: talking to the driver opens the cargo page (mirrors
 * {@code OpenClanUnitControlsInteraction}).
 *
 * <p>The caravan is one entity and its driver is a model attachment on the wagon bench, so the
 * prompt targets the driver's seat ({@code ManagedEntityTargeting}). The entity's {@code Interactions}
 * component is synced by {@code EntityInteractionSyncSystem}. Presses from other clans are refused
 * here with a chat reason.
 */
public final class OpenCaravanCargoInteraction extends SimpleInstantInteraction {
    @Nonnull
    public static final BuilderCodec<OpenCaravanCargoInteraction> CODEC =
            BuilderCodec.builder(OpenCaravanCargoInteraction.class,
                    OpenCaravanCargoInteraction::new,
                    SimpleInstantInteraction.CODEC)
                    .documentation("Opens the Contested Realms caravan cargo page.")
                    .build();

    public OpenCaravanCargoInteraction() {
    }

    @Override
    protected void firstRun(@Nonnull InteractionType type,
                            @Nonnull InteractionContext context,
                            @Nonnull CooldownHandler cooldownHandler) {
        CommandBuffer<EntityStore> commandBuffer = context.getCommandBuffer();
        Ref<EntityStore> playerEntityRef = context.getEntity();
        Ref<EntityStore> caravanRef = context.getTargetEntity();
        PluginContext ctx = PluginContext.get();
        GameState state = ctx != null ? ctx.getGameState() : null;
        if (commandBuffer == null || caravanRef == null || state == null) {
            context.getState().state = InteractionState.Failed;
            return;
        }

        PlayerRef playerRef = commandBuffer.getComponent(playerEntityRef, PlayerRef.getComponentType());
        Player player = commandBuffer.getComponent(playerEntityRef, Player.getComponentType());
        CaravanCargo cargo = commandBuffer.getComponent(caravanRef, CaravanCargo.getComponentType());
        if (playerRef == null || player == null || cargo == null) {
            context.getState().state = InteractionState.Failed;
            return;
        }

        var entityStore = commandBuffer.getExternalData();
        RealmInstance realm = entityStore != null && entityStore.getWorld() != null
                ? state.realmForWorld(entityStore.getWorld())
                : null;
        if (realm == null) {
            context.getState().state = InteractionState.Failed;
            return;
        }

        EntityUseService useService = new EntityUseService(state);
        if (!useService.canManageCaravan(realm, playerRef, cargo)) {
            Clan clan = ClanService.getClanByPlayer(realm, playerRef.getUuid()).orElse(null);
            String message = clan == null
                    ? messages.MenuMessages.mustBeInClan()
                    : messages.MenuMessages.caravanBelongsToAnotherClan();
            PlayerRefs.notify(player, TinyMsg.parse(messages.MenuMessages.warning(message)));
            context.getState().state = InteractionState.Failed;
            return;
        }

        commandBuffer.run(store ->
                player.getPageManager().openCustomPage(playerEntityRef, store,
                        new CaravanCargoPage(playerRef, state, caravanRef)));
    }
}
