package npc.interactions;

import java.util.UUID;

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
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import npc.BuildingNpcAnchor;
import npc.DefenceBuilderNpc;
import npc.RoadBuilderNpc;
import service.BuildingNpcService;
import service.EntityUseService;
import service.RealmInstance;
import service.GameState;
import service.PluginContext;
import util.compat.PlayerRefs;
import util.text.TinyMsg;

/**
 * Custom F interaction for building NPCs (builders, storekeepers, craftsmen, ...).
 *
 * <p>The NPC entity carries an {@code Interactions} component synced by
 * {@code BuildingNpcAnchorSystem}: the prompt only exists while an eligible viewer is
 * tracked. Presses from other clans are refused here with a chat reason.
 */
public final class OpenBuildingNpcDetailsInteraction extends SimpleInstantInteraction {
    @Nonnull
    public static final BuilderCodec<OpenBuildingNpcDetailsInteraction> CODEC =
            BuilderCodec.builder(OpenBuildingNpcDetailsInteraction.class,
                    OpenBuildingNpcDetailsInteraction::new,
                    SimpleInstantInteraction.CODEC)
                    .documentation("Opens the Contested Realms building details page for a building NPC.")
                    .build();

    public OpenBuildingNpcDetailsInteraction() {
    }

    @Override
    protected void firstRun(@Nonnull InteractionType type,
                            @Nonnull InteractionContext context,
                            @Nonnull CooldownHandler cooldownHandler) {
        CommandBuffer<EntityStore> commandBuffer = context.getCommandBuffer();
        Ref<EntityStore> playerEntityRef = context.getEntity();
        Ref<EntityStore> npcRef = context.getTargetEntity();
        PluginContext ctx = PluginContext.get();
        GameState state = ctx != null ? ctx.getGameState() : null;
        if (commandBuffer == null || npcRef == null || state == null) {
            context.getState().state = InteractionState.Failed;
            return;
        }

        PlayerRef playerRef = commandBuffer.getComponent(playerEntityRef, PlayerRef.getComponentType());
        Player player = commandBuffer.getComponent(playerEntityRef, Player.getComponentType());
        BuildingNpcAnchor anchor = commandBuffer.getComponent(npcRef, BuildingNpcAnchor.getComponentType());
        if (playerRef == null || player == null || anchor == null) {
            context.getState().state = InteractionState.Failed;
            return;
        }

        var entityStore = commandBuffer.getExternalData();
        World world = entityStore != null ? entityStore.getWorld() : null;
        RealmInstance realm = world != null ? state.realmForWorld(world) : null;
        RoadBuilderNpc roadBuilder = commandBuffer.getComponent(npcRef, RoadBuilderNpc.getComponentType());
        if (roadBuilder != null) {
            UUID roadId = roadBuilder.getRoadId();
            if (world == null || realm == null || roadId == null
                    || !new EntityUseService(state).canUseRoadBuilder(realm, playerRef, roadBuilder)) {
                PlayerRefs.notify(player, TinyMsg.parse(messages.ClanUnitMessages.notYourClanBuilding()));
                context.getState().state = InteractionState.Failed;
                return;
            }
            commandBuffer.run(store ->
                    player.getPageManager().openCustomPage(playerEntityRef, store,
                            new ui.RoadBuilderPage(playerRef, state, world, roadId)));
            return;
        }
        npc.BridgeBuilderNpc bridgeBuilder = commandBuffer.getComponent(npcRef, npc.BridgeBuilderNpc.getComponentType());
        if (bridgeBuilder != null) {
            UUID bridgeId = bridgeBuilder.getBridgeId();
            if (world == null || realm == null || bridgeId == null
                    || !new EntityUseService(state).canUseBridgeBuilder(realm, playerRef, bridgeBuilder)) {
                PlayerRefs.notify(player, TinyMsg.parse(messages.ClanUnitMessages.notYourClanBuilding()));
                context.getState().state = InteractionState.Failed;
                return;
            }
            commandBuffer.run(store ->
                    player.getPageManager().openCustomPage(playerEntityRef, store,
                            new ui.BridgeBuilderPage(playerRef, state, world, bridgeId)));
            return;
        }
        DefenceBuilderNpc defenceBuilder = commandBuffer.getComponent(npcRef, DefenceBuilderNpc.getComponentType());
        if (defenceBuilder != null) {
            UUID pieceId = defenceBuilder.getPieceId();
            if (world == null || realm == null || pieceId == null
                    || !new EntityUseService(state).canUseDefenceBuilder(realm, playerRef, defenceBuilder)) {
                PlayerRefs.notify(player, TinyMsg.parse(messages.ClanUnitMessages.notYourClanBuilding()));
                context.getState().state = InteractionState.Failed;
                return;
            }
            commandBuffer.run(store ->
                    player.getPageManager().openCustomPage(playerEntityRef, store,
                            new ui.DefenceBuilderPage(playerRef, state, world, pieceId)));
            return;
        }
        if (world == null || realm == null
                || !new EntityUseService(state).canUseBuildingNpc(realm, playerRef, anchor)) {
            PlayerRefs.notify(player, TinyMsg.parse(messages.ClanUnitMessages.notYourClanBuilding()));
            context.getState().state = InteractionState.Failed;
            return;
        }

        commandBuffer.run(store -> {
            int x = anchor.getAnchorX(), y = anchor.getAnchorY(), z = anchor.getAnchorZ();
            // A building still waiting on its specialisation opens with its NPC asking, not the menu.
            // The transient construction Builder always opens the contribution page instead.
            model.PlacedStructureEntry placement =
                    BuildingNpcService.findPlacementForAnchor(realm, x, z);
            boolean isBuilder = placement != null && BuildingNpcService.isBuilderNpcPlacement(placement);
            if (!isBuilder && placement != null && placement.isBuildingDisabled()) {
                PlayerRefs.notify(player, TinyMsg.parse(messages.BuildingPlacementMessages.BUILDING_DISABLED_USE));
                return;
            }
            ui.SpecializationDialogPage dialog = isBuilder ? null : ui.SpecializationDialogPage.forWarehouse(
                    playerRef, state, world, x, y, z, store, npcRef);
            if (dialog == null && !isBuilder) {
                dialog = ui.SpecializationDialogPage.forUpgradeLine(playerRef, state, world, x, y, z, store, npcRef);
            }
            player.getPageManager().openCustomPage(playerEntityRef, store, dialog != null
                    ? dialog
                    : new ui.BuildingDetailsPage(playerRef, state, world, x, y, z));
        });
    }
}
