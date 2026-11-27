package npc;

import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Marks the builder standing at the bank of a river bridge under construction, where clan members
 * contribute materials. Like {@link RoadBuilderNpc}, the entity also carries a
 * {@link BuildingNpcAnchor} for the shared nametag, facing, interaction and preservation rules.
 */
public final class BridgeBuilderNpc implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<BridgeBuilderNpc> CODEC;

    public static ComponentType<EntityStore, BridgeBuilderNpc> COMPONENT_TYPE;

    private String bridgeId;

    public BridgeBuilderNpc() {
    }

    public BridgeBuilderNpc(@Nonnull UUID bridgeId) {
        this.bridgeId = bridgeId.toString();
    }

    @Nonnull
    public static ComponentType<EntityStore, BridgeBuilderNpc> getComponentType() {
        return COMPONENT_TYPE;
    }

    /** The bridge this builder works on, or null for an unreadable record. */
    @Nullable
    public UUID getBridgeId() {
        if (bridgeId == null || bridgeId.isBlank()) return null;
        try {
            return UUID.fromString(bridgeId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @Override
    public Component<EntityStore> clone() {
        BridgeBuilderNpc copy = new BridgeBuilderNpc();
        copy.bridgeId = bridgeId;
        return copy;
    }

    static {
        CODEC = ((BuilderCodec.Builder<BridgeBuilderNpc>) BuilderCodec.builder(BridgeBuilderNpc.class, BridgeBuilderNpc::new))
                .append(new KeyedCodec<>("BridgeId", Codec.STRING),
                        (BridgeBuilderNpc c, String v) -> c.bridgeId = v,
                        (BridgeBuilderNpc c) -> c.bridgeId)
                .add()
                .build();
    }
}
