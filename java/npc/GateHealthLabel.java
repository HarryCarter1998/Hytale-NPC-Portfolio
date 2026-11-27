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
 * Legacy marker retained so saved gate label dummies can be identified and removed.
 */
public final class GateHealthLabel implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<GateHealthLabel> CODEC;

    public static ComponentType<EntityStore, GateHealthLabel> COMPONENT_TYPE;

    @Nonnull
    private String nodeId = "";
    private int placementDx;
    private int placementDz;

    public GateHealthLabel() {
    }

    public GateHealthLabel(@Nonnull UUID nodeId, int placementDx, int placementDz) {
        this.nodeId = nodeId.toString();
        this.placementDx = placementDx;
        this.placementDz = placementDz;
    }

    @Nonnull
    public static ComponentType<EntityStore, GateHealthLabel> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public UUID getNodeId() {
        try {
            return nodeId.isBlank() ? null : UUID.fromString(nodeId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public int getPlacementDx() {
        return placementDx;
    }

    public int getPlacementDz() {
        return placementDz;
    }

    public boolean matches(@Nonnull UUID otherNodeId, int dx, int dz) {
        return otherNodeId.toString().equals(nodeId) && placementDx == dx && placementDz == dz;
    }

    @Override
    public Component<EntityStore> clone() {
        GateHealthLabel copy = new GateHealthLabel();
        copy.nodeId = nodeId;
        copy.placementDx = placementDx;
        copy.placementDz = placementDz;
        return copy;
    }

    static {
        CODEC = ((BuilderCodec.Builder<GateHealthLabel>) BuilderCodec.builder(GateHealthLabel.class, GateHealthLabel::new))
                .append(new KeyedCodec<>("NodeId", Codec.STRING),
                        (GateHealthLabel c, String v) -> c.nodeId = v,
                        c -> c.nodeId)
                .add()
                .append(new KeyedCodec<>("PlacementDx", Codec.INTEGER),
                        (GateHealthLabel c, Integer v) -> c.placementDx = v,
                        GateHealthLabel::getPlacementDx)
                .add()
                .append(new KeyedCodec<>("PlacementDz", Codec.INTEGER),
                        (GateHealthLabel c, Integer v) -> c.placementDz = v,
                        GateHealthLabel::getPlacementDz)
                .add()
                .build();
    }
}
