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
 * Marks the builder standing at the start of a road under construction. The entity also carries
 * a {@link BuildingNpcAnchor} (its own standing spot) so it shares the building-NPC nametag, facing,
 * interaction and preservation rules; this component says which road it builds.
 */
public final class RoadBuilderNpc implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<RoadBuilderNpc> CODEC;

    public static ComponentType<EntityStore, RoadBuilderNpc> COMPONENT_TYPE;

    private String roadId;

    public RoadBuilderNpc() {
    }

    public RoadBuilderNpc(@Nonnull UUID roadId) {
        this.roadId = roadId.toString();
    }

    @Nonnull
    public static ComponentType<EntityStore, RoadBuilderNpc> getComponentType() {
        return COMPONENT_TYPE;
    }

    /** The road this builder works on, or null for an unreadable record. */
    @Nullable
    public UUID getRoadId() {
        if (roadId == null || roadId.isBlank()) return null;
        try {
            return UUID.fromString(roadId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @Override
    public Component<EntityStore> clone() {
        RoadBuilderNpc copy = new RoadBuilderNpc();
        copy.roadId = roadId;
        return copy;
    }

    static {
        CODEC = ((BuilderCodec.Builder<RoadBuilderNpc>) BuilderCodec.builder(RoadBuilderNpc.class, RoadBuilderNpc::new))
                .append(new KeyedCodec<>("RoadId", Codec.STRING),
                        (RoadBuilderNpc c, String v) -> c.roadId = v,
                        (RoadBuilderNpc c) -> c.roadId)
                .add()
                .build();
    }
}
