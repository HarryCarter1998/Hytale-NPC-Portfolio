package npc;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Present on a clan unit while it rides a spawned travel mount during the travelfield phase.
 * Drives {@link systems.ClanUnitMountSystem}; also suppresses the rider's own order-seek
 * (see {@link SensorCROrderTarget}) so the mount carries it.
 */
public final class UnitMount implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<UnitMount> CODEC;

    public static ComponentType<EntityStore, UnitMount> COMPONENT_TYPE;

    /** Runtime-only reference to the spawned mount entity; not persisted. */
    @Nullable
    private Ref<EntityStore> mountRef;
    /** Speed-upgrade level (1–4) that selected the active mount. */
    private int level;

    public UnitMount() {
    }

    @Nonnull
    public static ComponentType<EntityStore, UnitMount> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public Ref<EntityStore> getMountRef() {
        return mountRef;
    }

    public void setMountRef(@Nullable Ref<EntityStore> mountRef) {
        this.mountRef = mountRef;
    }

    public int getLevel() {
        return level;
    }

    public void setLevel(int level) {
        this.level = level;
    }

    @Override
    public Component<EntityStore> clone() {
        UnitMount copy = new UnitMount();
        copy.mountRef = mountRef;
        copy.level = level;
        return copy;
    }

    static {
        CODEC = BuilderCodec.builder(UnitMount.class, UnitMount::new)
                .append(new KeyedCodec<>("Level", Codec.INTEGER),
                        (UnitMount component, Integer value) -> component.level = value,
                        (UnitMount component) -> component.level)
                .add()
                .build();
    }
}
