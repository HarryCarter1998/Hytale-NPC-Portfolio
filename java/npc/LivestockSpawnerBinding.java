package npc;

import javax.annotation.Nonnull;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Tags livestock spawned from cow, sheep, or pig spawner blocks so death can trigger respawn at the spawner.
 */
public final class LivestockSpawnerBinding implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<LivestockSpawnerBinding> CODEC;

    public static ComponentType<EntityStore, LivestockSpawnerBinding> COMPONENT_TYPE;

    @Nonnull
    private String worldName = "";
    private int spawnerX;
    private int spawnerY;
    private int spawnerZ;
    /** Last live health as a fraction of max; -1 until tracked (older saves). */
    private float savedHealthFraction = -1f;
    /** Set once tracked after this load, so the load restore never overrides live health. */
    private transient boolean healthTracked;

    public LivestockSpawnerBinding() {
    }

    @Nonnull
    public static ComponentType<EntityStore, LivestockSpawnerBinding> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nonnull
    public String getWorldName() {
        return worldName;
    }

    public void setWorldName(@Nonnull String worldName) {
        this.worldName = worldName != null ? worldName : "";
    }

    public int getSpawnerX() {
        return spawnerX;
    }

    public int getSpawnerY() {
        return spawnerY;
    }

    public int getSpawnerZ() {
        return spawnerZ;
    }

    public void setSpawnerPosition(int x, int y, int z) {
        this.spawnerX = x;
        this.spawnerY = y;
        this.spawnerZ = z;
    }

    public float getSavedHealthFraction() {
        return savedHealthFraction;
    }

    public boolean isHealthTracked() {
        return healthTracked;
    }

    public void trackHealthFraction(float fraction) {
        this.savedHealthFraction = fraction;
        this.healthTracked = true;
    }

    @Override
    public Component<EntityStore> clone() {
        LivestockSpawnerBinding copy = new LivestockSpawnerBinding();
        copy.worldName = worldName;
        copy.spawnerX = spawnerX;
        copy.spawnerY = spawnerY;
        copy.spawnerZ = spawnerZ;
        copy.savedHealthFraction = savedHealthFraction;
        copy.healthTracked = healthTracked;
        return copy;
    }

    static {
        CODEC = ((BuilderCodec.Builder<LivestockSpawnerBinding>) BuilderCodec.builder(
                LivestockSpawnerBinding.class, LivestockSpawnerBinding::new))
                .append(new KeyedCodec<>("WorldName", Codec.STRING),
                        (LivestockSpawnerBinding c, String v) -> c.worldName = v,
                        (LivestockSpawnerBinding c) -> c.worldName)
                .add()
                .append(new KeyedCodec<>("SpawnerX", Codec.INTEGER),
                        (LivestockSpawnerBinding c, Integer v) -> c.spawnerX = v,
                        (LivestockSpawnerBinding c) -> c.spawnerX)
                .add()
                .append(new KeyedCodec<>("SpawnerY", Codec.INTEGER),
                        (LivestockSpawnerBinding c, Integer v) -> c.spawnerY = v,
                        (LivestockSpawnerBinding c) -> c.spawnerY)
                .add()
                .append(new KeyedCodec<>("SpawnerZ", Codec.INTEGER),
                        (LivestockSpawnerBinding c, Integer v) -> c.spawnerZ = v,
                        (LivestockSpawnerBinding c) -> c.spawnerZ)
                .add()
                .append(new KeyedCodec<>("SavedHealthFraction", Codec.FLOAT),
                        (LivestockSpawnerBinding c, Float v) -> c.savedHealthFraction = v != null ? v : -1f,
                        (LivestockSpawnerBinding c) -> c.savedHealthFraction)
                .add()
                .build();
    }
}
