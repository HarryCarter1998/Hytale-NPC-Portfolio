package npc;

import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;


import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Marks a harvested resource drop bound for its owning clan's nearest settlement banner.
 * The harvest is credited to settlement storage as soon as the flight launches (resources are
 * never held on a person); the item entity is then the visual of that delivery and is removed
 * when it reaches the banner. Flight fields persist so a drop saved mid-flight resumes its arc
 * instead of resting where it was unloaded.
 */
public final class ResourceDeliveryDrop implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<ResourceDeliveryDrop> CODEC;

    public static ComponentType<EntityStore, ResourceDeliveryDrop> COMPONENT_TYPE;

    @Nonnull
    private String ownerClanId = "";
    /** The player who harvested this drop, or empty for NPC-clan harvests. */
    @Nonnull
    private String harvesterPlayerId = "";
    /** True once settlement storage has been credited; guards against double-credit on reload. */
    private boolean credited;
    private double fromX;
    private double fromY;
    private double fromZ;
    private double vx;
    private double vy;
    private double vz;
    private long launchedAtMs;
    private long flightMs;
    /** Throttle for the flight trail: transient, a reload just emits on the next tick. */
    private transient long lastTrailMs;

    /** Unique stack metadata so vanilla merging never folds a delivery drop into a real stack. */
    @Nonnull
    public static ItemStack protectStack(@Nonnull ItemStack stack) {
        if (stack.getFromMetadataOrNull("CRResourceDeliveryDrop", Codec.STRING) != null) return stack;
        return stack.withMetadata("CRResourceDeliveryDrop", Codec.STRING, UUID.randomUUID().toString());
    }

    public ResourceDeliveryDrop() {
    }

    public ResourceDeliveryDrop(@Nonnull UUID ownerClanId, @Nullable UUID harvesterPlayerId) {
        this.ownerClanId = ownerClanId.toString();
        this.harvesterPlayerId = harvesterPlayerId != null ? harvesterPlayerId.toString() : "";
    }

    @Nonnull
    public static ComponentType<EntityStore, ResourceDeliveryDrop> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public UUID getOwnerClanUuid() {
        return parse(ownerClanId);
    }

    @Nullable
    public UUID getHarvesterPlayerUuid() {
        return parse(harvesterPlayerId);
    }

    public boolean isCredited() {
        return credited;
    }

    public boolean hasFlight() {
        return flightMs > 0L;
    }

    public long getLastTrailMs() {
        return lastTrailMs;
    }

    public void setLastTrailMs(long ms) {
        this.lastTrailMs = ms;
    }

    /** Records the launch: the planned arc plus that storage was credited at launch time. */
    public void launch(@Nonnull ResourceDeliveryMath.FlightPlan plan, long launchedAtMs) {
        this.fromX = plan.fromX();
        this.fromY = plan.fromY();
        this.fromZ = plan.fromZ();
        this.vx = plan.vx();
        this.vy = plan.vy();
        this.vz = plan.vz();
        this.launchedAtMs = launchedAtMs;
        this.flightMs = Math.max(1L, Math.round(plan.flightSeconds() * 1000.0));
        this.credited = true;
    }

    public boolean hasLanded(long now) {
        return hasFlight() && now - launchedAtMs >= flightMs;
    }

    @Nonnull
    public double[] positionAt(long now) {
        return ResourceDeliveryMath.positionAt(
                new ResourceDeliveryMath.FlightPlan(fromX, fromY, fromZ, vx, vy, vz, flightMs / 1000.0),
                (now - launchedAtMs) / 1000.0);
    }

    @Nullable
    private static UUID parse(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @Override
    public Component<EntityStore> clone() {
        ResourceDeliveryDrop copy = new ResourceDeliveryDrop();
        copy.ownerClanId = ownerClanId;
        copy.harvesterPlayerId = harvesterPlayerId;
        copy.credited = credited;
        copy.fromX = fromX;
        copy.fromY = fromY;
        copy.fromZ = fromZ;
        copy.vx = vx;
        copy.vy = vy;
        copy.vz = vz;
        copy.launchedAtMs = launchedAtMs;
        copy.flightMs = flightMs;
        copy.lastTrailMs = lastTrailMs;
        return copy;
    }

    static {
        CODEC = BuilderCodec.builder(ResourceDeliveryDrop.class, ResourceDeliveryDrop::new)
                .append(new KeyedCodec<>("OwnerClanId", Codec.STRING),
                        (ResourceDeliveryDrop c, String v) -> c.ownerClanId = v != null ? v : "", c -> c.ownerClanId).add()
                .append(new KeyedCodec<>("HarvesterPlayerId", Codec.STRING),
                        (ResourceDeliveryDrop c, String v) -> c.harvesterPlayerId = v != null ? v : "", c -> c.harvesterPlayerId).add()
                .append(new KeyedCodec<>("Credited", Codec.BOOLEAN),
                        (ResourceDeliveryDrop c, Boolean v) -> c.credited = v != null && v, c -> c.credited).add()
                .append(new KeyedCodec<>("FromX", Codec.DOUBLE),
                        (ResourceDeliveryDrop c, Double v) -> c.fromX = v, c -> c.fromX).add()
                .append(new KeyedCodec<>("FromY", Codec.DOUBLE),
                        (ResourceDeliveryDrop c, Double v) -> c.fromY = v, c -> c.fromY).add()
                .append(new KeyedCodec<>("FromZ", Codec.DOUBLE),
                        (ResourceDeliveryDrop c, Double v) -> c.fromZ = v, c -> c.fromZ).add()
                .append(new KeyedCodec<>("Vx", Codec.DOUBLE),
                        (ResourceDeliveryDrop c, Double v) -> c.vx = v, c -> c.vx).add()
                .append(new KeyedCodec<>("Vy", Codec.DOUBLE),
                        (ResourceDeliveryDrop c, Double v) -> c.vy = v, c -> c.vy).add()
                .append(new KeyedCodec<>("Vz", Codec.DOUBLE),
                        (ResourceDeliveryDrop c, Double v) -> c.vz = v, c -> c.vz).add()
                .append(new KeyedCodec<>("LaunchedAtMs", Codec.LONG),
                        (ResourceDeliveryDrop c, Long v) -> c.launchedAtMs = v, c -> c.launchedAtMs).add()
                .append(new KeyedCodec<>("FlightMs", Codec.LONG),
                        (ResourceDeliveryDrop c, Long v) -> c.flightMs = v, c -> c.flightMs).add()
                .build();
    }
}
