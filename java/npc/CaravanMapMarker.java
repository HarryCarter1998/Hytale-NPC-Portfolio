package npc;

import javax.annotation.Nonnull;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

public final class CaravanMapMarker implements Component<EntityStore> {
    @Nonnull
    public static final BuilderCodec<CaravanMapMarker> CODEC;

    public static ComponentType<EntityStore, CaravanMapMarker> COMPONENT_TYPE;

    @Nonnull
    private String markerId = "";

    public CaravanMapMarker() {
    }

    public CaravanMapMarker(@Nonnull String markerId) {
        this.markerId = markerId;
    }

    @Nonnull
    public static ComponentType<EntityStore, CaravanMapMarker> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nonnull
    public String getMarkerId() {
        return markerId;
    }

    @Override
    public Component<EntityStore> clone() {
        return new CaravanMapMarker(markerId);
    }

    static {
        CODEC = ((BuilderCodec.Builder<CaravanMapMarker>) BuilderCodec.builder(CaravanMapMarker.class, CaravanMapMarker::new))
                .append(new KeyedCodec<>("MarkerId", Codec.STRING),
                        (CaravanMapMarker component, String value) -> component.markerId = value,
                        CaravanMapMarker::getMarkerId)
                .add()
                .build();
    }
}
