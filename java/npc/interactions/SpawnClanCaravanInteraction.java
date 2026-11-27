package npc.interactions;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;
import org.joml.Vector3i;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.math.vector.Vector3dUtil;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.SimpleBlockInteraction;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import service.ClanNpcSpawnService;
import service.PluginContext;
import util.placement.BuildingSpawnUtil;

public class SpawnClanCaravanInteraction extends SimpleBlockInteraction {
    @Nonnull
    public static final BuilderCodec<SpawnClanCaravanInteraction> CODEC;

    private String entityId;
    @Nonnull
    private final Vector3d spawnOffset = new Vector3d();
    private float spawnYawOffset;

    @Override
    protected void interactWithBlock(@Nonnull World world,
                                     @Nonnull CommandBuffer<EntityStore> commandBuffer,
                                     @Nonnull InteractionType type,
                                     @Nonnull InteractionContext context,
                                     @Nullable ItemStack itemInHand,
                                     @Nonnull ChunkGrid chunkGrid,
                                     @Nonnull Vector3i targetBlock,
                                     @Nonnull CooldownHandler cooldownHandler) {
        PlayerRef placer = (PlayerRef) commandBuffer.getComponent(context.getEntity(), PlayerRef.getComponentType());
        commandBuffer.run(store -> spawnAtBlock(world, store, targetBlock, placer));
    }

    @Override
    protected void simulateInteractWithBlock(@Nonnull InteractionType type,
                                             @Nonnull InteractionContext context,
                                             @Nullable ItemStack itemInHand,
                                             @Nonnull World world,
                                             @Nonnull ChunkGrid chunkGrid,
                                             @Nonnull Vector3i targetBlock) {
        // As vanilla SpawnNPCInteraction: the spawn happens in interactWithBlock only; spawning from
        // the simulated tick doubles it whenever the server also runs the simulation locally.
    }

    private void spawnAtBlock(@Nonnull World world,
                              @Nonnull Store<EntityStore> store,
                              @Nonnull Vector3i targetBlock,
                              @Nullable PlayerRef placer) {
        PluginContext ctx = PluginContext.get();
        ClanNpcSpawnService service = ctx != null ? ctx.getClanNpcSpawnService() : null;
        if (service == null || entityId == null) {
            return;
        }
        BuildingSpawnUtil.BlockSpawnData spawnData = BuildingSpawnUtil.computeSpawnAtBlock(
                world,
                targetBlock.x,
                targetBlock.y,
                targetBlock.z,
                spawnOffset,
                spawnYawOffset);
        service.spawnClanCaravanAtBlock(
                world,
                store,
                entityId,
                spawnData.position(),
                spawnData.rotation(),
                placer,
                targetBlock.x,
                targetBlock.y,
                targetBlock.z);
    }

    private static void setEntityId(SpawnClanCaravanInteraction interaction, Object value) {
        interaction.entityId = (String) value;
    }

    private static String getEntityId(SpawnClanCaravanInteraction interaction) {
        return interaction.entityId;
    }

    private static void setSpawnOffset(SpawnClanCaravanInteraction interaction, Object value) {
        interaction.spawnOffset.set((Vector3d) value);
    }

    private static Vector3d getSpawnOffset(SpawnClanCaravanInteraction interaction) {
        return interaction.spawnOffset;
    }

    private static void setSpawnYawOffset(SpawnClanCaravanInteraction interaction, Object value) {
        interaction.spawnYawOffset = (Float) value;
    }

    private static Float getSpawnYawOffset(SpawnClanCaravanInteraction interaction) {
        return interaction.spawnYawOffset;
    }

    static {
        CODEC = ((BuilderCodec.Builder<SpawnClanCaravanInteraction>) BuilderCodec.builder(
                SpawnClanCaravanInteraction.class,
                SpawnClanCaravanInteraction::new,
                SimpleBlockInteraction.CODEC))
                .documentation("Spawns a caravan NPC and names it after the placing player's clan.")
                .append(new KeyedCodec<>("EntityId", Codec.STRING),
                        SpawnClanCaravanInteraction::setEntityId,
                        SpawnClanCaravanInteraction::getEntityId)
                .documentation("The caravan NPC role ID to spawn.")
                .add()
                .append(new KeyedCodec<>("SpawnOffset", Vector3dUtil.CODEC),
                        SpawnClanCaravanInteraction::setSpawnOffset,
                        SpawnClanCaravanInteraction::getSpawnOffset)
                .documentation("The offset to apply to the spawn position of the NPC, relative to the block's rotation and center.")
                .add()
                .append(new KeyedCodec<>("SpawnYawOffset", Codec.FLOAT),
                        SpawnClanCaravanInteraction::setSpawnYawOffset,
                        SpawnClanCaravanInteraction::getSpawnYawOffset)
                .documentation("The yaw rotation offset in radians to apply to the NPC rotation, relative to the block's yaw.")
                .add()
                .build();
    }
}
