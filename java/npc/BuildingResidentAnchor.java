package npc;

import javax.annotation.Nonnull;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Tags an NPC a building's finished prefab stands in it (the Stables' goats) with that building's plot
 * anchor, so it is cleared with the building's manager. Persisted, so the tag survives a restart.
 */
public final class BuildingResidentAnchor implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<BuildingResidentAnchor> CODEC;

    public static ComponentType<EntityStore, BuildingResidentAnchor> COMPONENT_TYPE;

    private int anchorX;
    private int anchorZ;

    public BuildingResidentAnchor() {
    }

    public BuildingResidentAnchor(int anchorX, int anchorZ) {
        this.anchorX = anchorX;
        this.anchorZ = anchorZ;
    }

    @Nonnull
    public static ComponentType<EntityStore, BuildingResidentAnchor> getComponentType() {
        return COMPONENT_TYPE;
    }

    public int getAnchorX() {
        return anchorX;
    }

    public int getAnchorZ() {
        return anchorZ;
    }

    @Override
    public Component<EntityStore> clone() {
        return new BuildingResidentAnchor(anchorX, anchorZ);
    }

    static {
        CODEC = ((BuilderCodec.Builder<BuildingResidentAnchor>) BuilderCodec.builder(
                BuildingResidentAnchor.class, BuildingResidentAnchor::new))
                .append(new KeyedCodec<>("AnchorX", Codec.INTEGER),
                        (BuildingResidentAnchor c, Integer v) -> c.anchorX = v,
                        BuildingResidentAnchor::getAnchorX)
                .add()
                .append(new KeyedCodec<>("AnchorZ", Codec.INTEGER),
                        (BuildingResidentAnchor c, Integer v) -> c.anchorZ = v,
                        BuildingResidentAnchor::getAnchorZ)
                .add()
                .build();
    }
}
