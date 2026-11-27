package npc;

import javax.annotation.Nonnull;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

public final class UnitMapMarker implements Component<EntityStore> {
    @Nonnull
    public static final BuilderCodec<UnitMapMarker> CODEC;

    public static ComponentType<EntityStore, UnitMapMarker> COMPONENT_TYPE;

    @Nonnull
    private String markerId = "";

    public UnitMapMarker() {
    }

    public UnitMapMarker(@Nonnull String markerId) {
        this.markerId = markerId;
    }

    @Nonnull
    public static ComponentType<EntityStore, UnitMapMarker> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nonnull
    public String getMarkerId() {
        return markerId;
    }

    @Override
    public Component<EntityStore> clone() {
        return new UnitMapMarker(markerId);
    }

    static {
        CODEC = ((BuilderCodec.Builder<UnitMapMarker>) BuilderCodec.builder(UnitMapMarker.class, UnitMapMarker::new))
                .append(new KeyedCodec<>("MarkerId", Codec.STRING),
                        (UnitMapMarker component, String value) -> component.markerId = value,
                        UnitMapMarker::getMarkerId)
                .add()
                .build();
    }
}
