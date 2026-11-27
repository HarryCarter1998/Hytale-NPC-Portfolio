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
 * Marks an entity as a spawned travel mount carrying a clan unit. The mount holds a mirrored
 * {@link UnitTravelOrder} purely to pathfind via the Sovereign order-seek; the marker lets
 * {@link systems.UnitTravelArrivalSystem} skip it so only the rider drives order promotion.
 */
public final class TravelMount implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<TravelMount> CODEC;

    public static ComponentType<EntityStore, TravelMount> COMPONENT_TYPE;

    /** Runtime-only reference back to the rider unit; not persisted. */
    @Nullable
    private Ref<EntityStore> riderRef;
    /** Speed-upgrade level (1–4) of the rider that spawned this mount. */
    private int level;
    /** Catch-up sprint from the march blob. Not saved; 1 when the mount is not straggling. */
    private transient double marchSpeedFactor = 1.0;

    public TravelMount() {
    }

    @Nonnull
    public static ComponentType<EntityStore, TravelMount> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public Ref<EntityStore> getRiderRef() {
        return riderRef;
    }

    public void setRiderRef(@Nullable Ref<EntityStore> riderRef) {
        this.riderRef = riderRef;
    }

    public int getLevel() {
        return level;
    }

    public void setLevel(int level) {
        this.level = level;
    }

    public double getMarchSpeedFactor() {
        return marchSpeedFactor > 0.0 ? marchSpeedFactor : 1.0;
    }

    public void setMarchSpeedFactor(double marchSpeedFactor) {
        this.marchSpeedFactor = marchSpeedFactor > 0.0 ? marchSpeedFactor : 1.0;
    }

    @Override
    public Component<EntityStore> clone() {
        TravelMount copy = new TravelMount();
        copy.riderRef = riderRef;
        copy.level = level;
        // The march pace is not copied: the squad pass that set it restores it by the old ref, so a
        // replacement (role change) would keep a stale sprint or crawl; it re-applies within a pass.
        return copy;
    }

    static {
        CODEC = BuilderCodec.builder(TravelMount.class, TravelMount::new)
                .append(new KeyedCodec<>("Level", Codec.INTEGER),
                        (TravelMount component, Integer value) -> component.level = value,
                        (TravelMount component) -> component.level)
                .add()
                .build();
    }
}
