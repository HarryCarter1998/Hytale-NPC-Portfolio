package npc;

import javax.annotation.Nonnull;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

public final class BuildingNpcAnchor implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<BuildingNpcAnchor> CODEC;

    public static ComponentType<EntityStore, BuildingNpcAnchor> COMPONENT_TYPE;

    private int anchorX;
    private int anchorY;
    private int anchorZ;
    private float defaultYaw;

    public BuildingNpcAnchor() {
    }

    public BuildingNpcAnchor(int anchorX, int anchorY, int anchorZ, float defaultYaw) {
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.defaultYaw = defaultYaw;
    }

    @Nonnull
    public static ComponentType<EntityStore, BuildingNpcAnchor> getComponentType() {
        return COMPONENT_TYPE;
    }

    public int getAnchorX() {
        return anchorX;
    }

    public int getAnchorY() {
        return anchorY;
    }

    public int getAnchorZ() {
        return anchorZ;
    }

    public float getDefaultYaw() {
        return defaultYaw;
    }

    @Override
    public Component<EntityStore> clone() {
        return new BuildingNpcAnchor(anchorX, anchorY, anchorZ, defaultYaw);
    }

    static {
        CODEC = ((BuilderCodec.Builder<BuildingNpcAnchor>) BuilderCodec.builder(BuildingNpcAnchor.class, BuildingNpcAnchor::new))
                .append(new KeyedCodec<>("AnchorX", Codec.INTEGER),
                        (BuildingNpcAnchor c, Integer v) -> c.anchorX = v,
                        BuildingNpcAnchor::getAnchorX)
                .add()
                .append(new KeyedCodec<>("AnchorY", Codec.INTEGER),
                        (BuildingNpcAnchor c, Integer v) -> c.anchorY = v,
                        BuildingNpcAnchor::getAnchorY)
                .add()
                .append(new KeyedCodec<>("AnchorZ", Codec.INTEGER),
                        (BuildingNpcAnchor c, Integer v) -> c.anchorZ = v,
                        BuildingNpcAnchor::getAnchorZ)
                .add()
                .append(new KeyedCodec<>("DefaultYaw", Codec.FLOAT),
                        (BuildingNpcAnchor c, Float v) -> c.defaultYaw = v,
                        BuildingNpcAnchor::getDefaultYaw)
                .add()
                .build();
    }
}
