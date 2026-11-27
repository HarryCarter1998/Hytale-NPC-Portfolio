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
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import npc.ClanUnit;
import service.EntityUseService;
import service.RealmInstance;
import service.GameState;
import service.PluginContext;
import ui.ClanUnitControlPage;
import util.compat.PlayerRefs;
import util.text.TinyMsg;

public final class OpenClanUnitControlsInteraction extends SimpleInstantInteraction {
    @Nonnull
    public static final BuilderCodec<OpenClanUnitControlsInteraction> CODEC =
            BuilderCodec.builder(OpenClanUnitControlsInteraction.class,
                    OpenClanUnitControlsInteraction::new,
                    SimpleInstantInteraction.CODEC)
                    .documentation("Opens the Contested Realms clan unit controls page.")
                    .build();

    public OpenClanUnitControlsInteraction() {
    }

    @Override
    protected void firstRun(@Nonnull InteractionType type,
                            @Nonnull InteractionContext context,
                            @Nonnull CooldownHandler cooldownHandler) {
        CommandBuffer<EntityStore> commandBuffer = context.getCommandBuffer();
        Ref<EntityStore> playerEntityRef = context.getEntity();
        Ref<EntityStore> unitRef = context.getTargetEntity();
        PluginContext ctx = PluginContext.get();
        GameState state = ctx != null ? ctx.getGameState() : null;
        if (commandBuffer == null || unitRef == null || state == null) {
            context.getState().state = InteractionState.Failed;
            return;
        }

        PlayerRef playerRef = commandBuffer.getComponent(playerEntityRef, PlayerRef.getComponentType());
        Player player = commandBuffer.getComponent(playerEntityRef, Player.getComponentType());
        ClanUnit clanUnit = commandBuffer.getComponent(unitRef, ClanUnit.getComponentType());
        if (playerRef == null || player == null || clanUnit == null) {
            context.getState().state = InteractionState.Failed;
            return;
        }

        var entityStore = commandBuffer.getExternalData();
        RealmInstance realm = entityStore != null && entityStore.getWorld() != null
                ? state.realmForWorld(entityStore.getWorld())
                : null;
        TransformComponent transform = commandBuffer.getComponent(unitRef, TransformComponent.getComponentType());
        if (realm == null || transform == null
                || !new EntityUseService(state).canManageUnit(realm, playerRef, clanUnit, transform)) {
            PlayerRefs.notify(player, TinyMsg.parse(messages.ClanUnitMessages.notYourClanUnit()));
            context.getState().state = InteractionState.Failed;
            return;
        }

        commandBuffer.run(store ->
                player.getPageManager().openCustomPage(playerEntityRef, store,
                        new ClanUnitControlPage(playerRef, state, unitRef)));
    }
}
