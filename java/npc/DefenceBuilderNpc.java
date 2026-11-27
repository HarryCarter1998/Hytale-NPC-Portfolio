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
 * Marks the builder standing beside one fortification piece under construction. The entity also
 * carries a {@link BuildingNpcAnchor} (its own standing spot) so it shares the building-NPC nametag,
 * facing, interaction and preservation rules; this component says which piece it builds.
 */
public final class DefenceBuilderNpc implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<DefenceBuilderNpc> CODEC;

    public static ComponentType<EntityStore, DefenceBuilderNpc> COMPONENT_TYPE;

    private String pieceId;

    public DefenceBuilderNpc() {
    }

    public DefenceBuilderNpc(@Nonnull UUID pieceId) {
        this.pieceId = pieceId.toString();
    }

    @Nonnull
    public static ComponentType<EntityStore, DefenceBuilderNpc> getComponentType() {
        return COMPONENT_TYPE;
    }

    /** The fortification piece this builder works on, or null for an unreadable record. */
    @Nullable
    public UUID getPieceId() {
        if (pieceId == null || pieceId.isBlank()) return null;
        try {
            return UUID.fromString(pieceId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @Override
    public Component<EntityStore> clone() {
        DefenceBuilderNpc copy = new DefenceBuilderNpc();
        copy.pieceId = pieceId;
        return copy;
    }

    static {
        CODEC = ((BuilderCodec.Builder<DefenceBuilderNpc>) BuilderCodec.builder(DefenceBuilderNpc.class, DefenceBuilderNpc::new))
                .append(new KeyedCodec<>("PieceId", Codec.STRING),
                        (DefenceBuilderNpc c, String v) -> c.pieceId = v,
                        (DefenceBuilderNpc c) -> c.pieceId)
                .add()
                .build();
    }
}
