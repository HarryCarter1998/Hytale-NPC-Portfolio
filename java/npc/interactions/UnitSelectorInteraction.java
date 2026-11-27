package npc.interactions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;
import org.joml.Vector3i;

import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.protocol.BlockPosition;
import com.hypixel.hytale.protocol.InteractionState;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.SoundCategory;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.soundevent.config.SoundEvent;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.SimpleInstantInteraction;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.SoundUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.core.util.TargetUtil;

import config.ItemIds;
import model.Clan;
import model.Node;
import npc.ClanUnit;
import npc.UnitTravelOrder;
import service.RealmInstance;
import service.GameState;
import service.ManageModeService;
import service.PluginContext;
import service.UnitSelectorService;
import service.WallGuardStance;
import util.ManagedEntityTargeting;
import util.compat.ChunkBlockAccess;
import util.compat.PlayerRefs;
import service.ClanService;

/**
 * Manage Mode Unit Selector clicks. Entity Primary and tool Secondary arrive as item
 * interactions, not reliable mouse-button packets, so both live here:
 * {@link InteractionType#Primary} (left) toggles clipboard selection,
 * {@link InteractionType#Secondary} (right) orders the clipboard to a block.
 */
public final class UnitSelectorInteraction extends SimpleInstantInteraction {
    @Nonnull
    public static final BuilderCodec<UnitSelectorInteraction> CODEC = BuilderCodec.builder(
            UnitSelectorInteraction.class,
            UnitSelectorInteraction::new,
            SimpleInstantInteraction.CODEC)
            .documentation("Selects owned units (left) and sets settlement targets (right).")
            .build();

    private static final String CLICK_SOUND_ID = "SFX_ContestedRealms_UI_ButtonClick";

    public UnitSelectorInteraction() {
    }

    @Override
    protected void firstRun(@Nonnull InteractionType type,
                            @Nonnull InteractionContext context,
                            @Nonnull CooldownHandler cooldownHandler) {
        try {
            if (type == InteractionType.Primary) {
                handleSelect(context);
            } else if (type == InteractionType.Secondary) {
                handleTarget(context);
            }
        } finally {
            context.getState().state = InteractionState.Finished;
        }
    }

    private void handleSelect(@Nonnull InteractionContext context) {
        CommandBuffer<EntityStore> buffer = context.getCommandBuffer();
        Ref<EntityStore> playerEntityRef = context.getEntity();
        PluginContext ctx = PluginContext.get();
        GameState gameState = ctx != null ? ctx.getGameState() : null;
        UnitSelectorService selectorService = ctx != null ? ctx.getUnitSelectorService() : null;
        if (buffer == null || playerEntityRef == null || !playerEntityRef.isValid()
                || gameState == null || selectorService == null) {
            return;
        }
        Player player = buffer.getComponent(playerEntityRef, Player.getComponentType());
        PlayerRef playerRef = buffer.getComponent(playerEntityRef, PlayerRef.getComponentType());
        if (player == null || playerRef == null) {
            return;
        }
        ManageModeService manageModeService = gameState.getManageModeService();
        if (manageModeService == null || !manageModeService.isInManageMode(playerRef.getUuid())) {
            return;
        }
        if (!heldSelector(buffer, playerEntityRef)) {
            return;
        }
        EntityStore entityStore = buffer.getExternalData();
        World world = entityStore != null ? entityStore.getWorld() : null;
        RealmInstance realm = world != null ? gameState.realmForWorld(world) : null;
        if (realm == null) {
            return;
        }

        Ref<EntityStore> targetRef = context.getTargetEntity();
        UnitSelectorService.LiveTarget target = targetRef != null && targetRef.isValid()
                ? UnitSelectorService.resolveLiveSelection(
                        buffer, targetRef, null, playerRef.getUuid(), realm, gameState)
                : null;
        if (target == null) {
            // Client entity targeting stops near ~8 blocks; server-raycast at selector reach.
            var look = TargetUtil.getLook(playerEntityRef, buffer);
            ManagedEntityTargeting.Hit hit = ManagedEntityTargeting.find(
                    gameState, playerRef, playerEntityRef, buffer, world,
                    look.getPosition(), look.getDirection(),
                    UnitSelectorService.selectorReach(), true);
            if (hit != null && hit.eligible() && hit.entity().isValid()) {
                target = UnitSelectorService.resolveLiveSelection(
                        buffer, hit.entity(), null, playerRef.getUuid(), realm, gameState);
            }
        }
        if (target == null) {
            // Left-click miss (empty air or ground under the crosshair) clears the clipboard.
            // Settlement floors still report a block target; that must clear the same as open ground.
            selectorService.clear(playerRef.getUuid());
            playClick(buffer, playerRef);
            return;
        }

        if (selectorService.toggle(playerRef.getUuid(), target.settlement().getNodeId(),
                target.selection()) == UnitSelectorService.AddResult.INVALID) {
            selectorService.clear(playerRef.getUuid());
        }
        playClick(buffer, playerRef);
    }

    private void handleTarget(@Nonnull InteractionContext context) {
        CommandBuffer<EntityStore> buffer = context.getCommandBuffer();
        Ref<EntityStore> playerEntityRef = context.getEntity();
        PluginContext ctx = PluginContext.get();
        GameState gameState = ctx != null ? ctx.getGameState() : null;
        UnitSelectorService selectorService = ctx != null ? ctx.getUnitSelectorService() : null;
        if (buffer == null || playerEntityRef == null || !playerEntityRef.isValid()
                || gameState == null || selectorService == null) {
            return;
        }
        Player player = buffer.getComponent(playerEntityRef, Player.getComponentType());
        PlayerRef playerRef = buffer.getComponent(playerEntityRef, PlayerRef.getComponentType());
        if (player == null || playerRef == null) {
            return;
        }
        ManageModeService manageModeService = gameState.getManageModeService();
        if (manageModeService == null || !manageModeService.isInManageMode(playerRef.getUuid())) {
            return;
        }
        if (!heldSelector(buffer, playerEntityRef)) {
            return;
        }

        UnitSelectorService.Clipboard clipboard = selectorService.get(playerRef.getUuid());
        BlockPosition block = resolveTargetBlock(context, playerEntityRef, buffer);
        if (clipboard == null || block == null) {
            return;
        }

        EntityStore entityStore = buffer.getExternalData();
        World world = entityStore != null ? entityStore.getWorld() : null;
        RealmInstance realm = world != null ? gameState.realmForWorld(world) : null;
        Node targetSettlement = realm != null
                ? gameState.getNodeWhoseSettlementContains(realm, block.x, block.y, block.z).orElse(null)
                : null;
        UUID viewerClanId = realm != null
                ? ClanService.getClanByPlayer(realm, playerRef.getUuid()).map(Clan::getClanId).orElse(null)
                : null;
        if (realm == null || targetSettlement == null
                || !targetSettlement.getNodeId().equals(clipboard.settlementId())
                || viewerClanId == null || !viewerClanId.equals(targetSettlement.getOwnerClanId())) {
            return;
        }

        // Query the live store now; CommandBuffer.run only queues and would leave retain empty.
        Store<EntityStore> store = buffer.getStore();
        if (store == null) {
            return;
        }
        Vector3d clickCenter = UnitSelectorService.targetPositionForBlock(block.x, block.y, block.z);
        List<UnitSelectorService.Selection> liveSelections = new ArrayList<>();
        List<Ref<EntityStore>> liveRefs = new ArrayList<>();
        UUID playerId = playerRef.getUuid();
        Map<UnitSelectorService.Selection, Ref<EntityStore>> resolvedRefs =
                UnitSelectorService.resolveSelections(store, clipboard.selections());
        for (UnitSelectorService.Selection selection : clipboard.selections()) {
            Ref<EntityStore> entityRef = resolvedRefs.get(selection);
            UnitSelectorService.LiveTarget live = entityRef != null
                    ? UnitSelectorService.resolveLiveSelection(
                            store, entityRef, selection, playerId, realm, gameState)
                    : null;
            if (live == null || !targetSettlement.getNodeId().equals(live.settlement().getNodeId())) {
                continue;
            }
            liveRefs.add(entityRef);
            liveSelections.add(selection);
        }
        int feetY = block.y + 1;
        List<Vector3d> stands = UnitSelectorService.standPositionsOnGround(
                clickCenter, liveSelections, (x, z) ->
                        targetSettlement.getNodeId().equals(gameState.getNodeWhoseSettlementContains(
                                realm, x, block.y, z).map(Node::getNodeId).orElse(null))
                                && isStandable(world, x, feetY, z));
        List<UnitSelectorService.Selection> orderedSelections = new ArrayList<>();
        for (int i = 0; i < liveRefs.size(); i++) {
            Vector3d stand = stands.get(i);
            if (stand == null) {
                continue;
            }
            buffer.putComponent(liveRefs.get(i), UnitTravelOrder.getComponentType(),
                    new UnitTravelOrder(clipboard.settlementId(), clipboard.settlementId(),
                            UnitTravelOrder.Action.GOTO, stand,
                            UnitSelectorService.TARGET_ARRIVAL_RADIUS, i));
            // Sent onto a wall or tower deck: guard that spot. Anywhere else: mobile again.
            ClanUnit unit = store.getComponent(liveRefs.get(i), ClanUnit.getComponentType());
            ClanUnit stance = unit != null
                    ? WallGuardStance.forMove(unit, WallGuardStance.onFortification(realm, targetSettlement, stand), stand)
                    : null;
            if (stance != null) {
                buffer.putComponent(liveRefs.get(i), ClanUnit.getComponentType(), stance);
            }
            orderedSelections.add(liveSelections.get(i));
        }
        // Keep live selections for subsequent orders.
        selectorService.retain(playerId, liveSelections);
        if (!orderedSelections.isEmpty()) {
            realm.markDirty();
            playClick(buffer, playerRef);
        }
    }

    private static void playClick(@Nonnull CommandBuffer<EntityStore> buffer, @Nonnull PlayerRef playerRef) {
        Store<EntityStore> store = buffer.getStore();
        Ref<EntityStore> ref = playerRef.getReference();
        int soundIndex = SoundEvent.getAssetMap().getIndex(CLICK_SOUND_ID);
        if (store == null || ref == null || soundIndex < 0) {
            return;
        }
        SoundUtil.playSoundEvent2d(ref, soundIndex, SoundCategory.UI, store);
    }

    private static boolean isStandable(@Nonnull World world, int x, int feetY, int z) {
        // In-memory reads only: never synchronously load a chunk from an interaction callback.
        BlockType floor = ChunkBlockAccess.blockTypeAt(world, x, feetY - 1, z);
        BlockType feet = ChunkBlockAccess.blockTypeAt(world, x, feetY, z);
        BlockType head = ChunkBlockAccess.blockTypeAt(world, x, feetY + 1, z);
        return floor != null && floor.getMaterial() == BlockMaterial.Solid
                && (feet == null || feet.getMaterial() != BlockMaterial.Solid)
                && (head == null || head.getMaterial() != BlockMaterial.Solid);
    }

    private static boolean heldSelector(@Nonnull CommandBuffer<EntityStore> buffer,
                                        @Nonnull Ref<EntityStore> playerEntityRef) {
        try {
            var held = buffer.getComponent(playerEntityRef,
                    com.hypixel.hytale.server.core.inventory.InventoryComponent.Hotbar.getComponentType());
            if (held == null) {
                return false;
            }
            var stack = held.getActiveItem();
            return stack != null && !stack.isEmpty()
                    && ItemIds.UNIT_SELECTOR.equals(stack.getItemId());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * Client block targets stop near the shared interaction reach (~8). Fall back to a
     * server look-ray at {@link UnitSelectorService#selectorReach()} so right-click orders
     * work at the same distance as unit selection.
     */
    @Nullable
    private static BlockPosition resolveTargetBlock(@Nonnull InteractionContext context,
                                                    @Nonnull Ref<EntityStore> playerEntityRef,
                                                    @Nonnull CommandBuffer<EntityStore> buffer) {
        BlockPosition block = context.getTargetBlock();
        if (block != null) {
            return block;
        }
        EntityStore entityStore = buffer.getExternalData();
        World world = entityStore != null ? entityStore.getWorld() : null;
        if (world == null) {
            return null;
        }
        var look = TargetUtil.getLook(playerEntityRef, buffer);
        var origin = look.getPosition();
        var direction = look.getDirection();
        Vector3i hit = TargetUtil.getTargetBlock(
                world.getChunkStore(),
                (blockId, fluidId) -> {
                    BlockType type = BlockType.getAssetMap().getAsset(blockId);
                    return type != null
                            && type.getMaterial() != null
                            && type.getMaterial() != BlockMaterial.Empty;
                },
                origin.x(), origin.y(), origin.z(),
                direction.x(), direction.y(), direction.z(),
                UnitSelectorService.selectorReach());
        return hit != null ? new BlockPosition(hit.x(), hit.y(), hit.z()) : null;
    }
}
