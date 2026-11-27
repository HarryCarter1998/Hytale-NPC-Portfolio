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

/** Tags a thrown Squire pickup: only the intended target may consume it. */
public final class SquireBuffDrop implements Component<EntityStore> {
    @Nonnull public static final BuilderCodec<SquireBuffDrop> CODEC;
    public static ComponentType<EntityStore, SquireBuffDrop> COMPONENT_TYPE;

    @Nonnull private String ownerClanId = "";
    @Nonnull private String squireEntityId = "";
    @Nonnull private String targetEntityId = "";
    @Nonnull private String kind = SquireSupportMath.Action.HEAL.name();
    private double potency = 1.0;
    /** Glow gear piece this drop puts on the target (HEALTH drops only). */
    @Nonnull private String gearSlug = "";
    /** Glow level (Armoury damage level 0-4) snapshotted from the throwing Squire; gold for old drops. */
    private int glowLevel = 4;
    private long expiresAtMs;
    private transient long lastGlowMs;
    /** Planned throw arc, flown kinematically so blocks never stop it; null once reloaded from a save. */
    @Nullable private transient Flight flight;

    /** Launch point, velocity, gravity and timing of a throw. */
    public record Flight(double fromX, double fromY, double fromZ, double vx, double vy, double vz,
                         double gravity, long launchedAtMs, long flightMs) {
        public boolean landed(long now) { return now - launchedAtMs >= flightMs; }

        @Nonnull
        public double[] positionAt(long now) {
            return SquireSupportMath.arcPosition(fromX, fromY, fromZ, vx, vy, vz, gravity,
                    (now - launchedAtMs) / 1000.0, flightMs / 1000.0);
        }
    }

    public SquireBuffDrop() {
    }

    public SquireBuffDrop(@Nonnull UUID ownerClanId, @Nonnull UUID squireId, @Nonnull UUID targetId,
                          @Nonnull SquireSupportMath.Action kind, double potency, long expiresAtMs) {
        this.ownerClanId = ownerClanId.toString();
        this.squireEntityId = squireId.toString();
        this.targetEntityId = targetId.toString();
        this.kind = kind.name();
        this.potency = Math.max(1.0, potency);
        this.glowLevel = SquireSupportMath.GlowTier.fromPotency(this.potency).level();
        this.expiresAtMs = expiresAtMs;
    }

    @Nonnull
    public SquireBuffDrop withFlight(@Nonnull Flight flight) {
        this.flight = flight;
        return this;
    }

    @Nonnull
    public SquireBuffDrop withGearSlug(@Nonnull String slug) {
        this.gearSlug = slug;
        return this;
    }

    /** Unique stack metadata so vanilla merging never folds a buff drop into a real stack. */
    @Nonnull
    public static ItemStack protectStack(@Nonnull ItemStack stack) {
        if (stack.getFromMetadataOrNull("CRSquireBuffDrop", Codec.STRING) != null) return stack;
        return stack.withMetadata("CRSquireBuffDrop", Codec.STRING, UUID.randomUUID().toString());
    }

    /** True for a stack made by {@link #protectStack}: a Squire pickup, never a real item. */
    public static boolean isProtected(@Nonnull ItemStack stack) {
        return stack.getFromMetadataOrNull("CRSquireBuffDrop", Codec.STRING) != null;
    }

    @Nonnull
    public static ComponentType<EntityStore, SquireBuffDrop> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable public UUID getOwnerClanUuid() { return parse(ownerClanId); }
    @Nullable public UUID getSquireEntityUuid() { return parse(squireEntityId); }
    @Nullable public UUID getTargetEntityUuid() { return parse(targetEntityId); }

    @Nonnull
    public SquireSupportMath.Action getKind() {
        try {
            return SquireSupportMath.Action.valueOf(kind);
        } catch (IllegalArgumentException ignored) {
            return SquireSupportMath.Action.HEAL;
        }
    }

    public double getPotency() { return Math.max(1.0, potency); }
    @Nonnull public SquireSupportMath.GlowTier getGlowTier() {
        return SquireSupportMath.GlowTier.fromLevel(glowLevel);
    }
    @Nonnull public String getGearSlug() { return gearSlug; }
    public long getExpiresAtMs() { return expiresAtMs; }
    public boolean isExpired(long now) { return now >= expiresAtMs; }
    public long getLastGlowMs() { return lastGlowMs; }
    public void setLastGlowMs(long ms) { this.lastGlowMs = ms; }
    @Nullable public Flight getFlight() { return flight; }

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
        SquireBuffDrop copy = new SquireBuffDrop();
        copy.ownerClanId = ownerClanId;
        copy.squireEntityId = squireEntityId;
        copy.targetEntityId = targetEntityId;
        copy.kind = kind;
        copy.potency = potency;
        copy.expiresAtMs = expiresAtMs;
        copy.gearSlug = gearSlug;
        copy.glowLevel = glowLevel;
        copy.flight = flight;
        return copy;
    }

    static {
        CODEC = BuilderCodec.builder(SquireBuffDrop.class, SquireBuffDrop::new)
                .append(new KeyedCodec<>("OwnerClanId", Codec.STRING),
                        (SquireBuffDrop c, String v) -> c.ownerClanId = v != null ? v : "", c -> c.ownerClanId).add()
                .append(new KeyedCodec<>("SquireEntityId", Codec.STRING),
                        (SquireBuffDrop c, String v) -> c.squireEntityId = v != null ? v : "", c -> c.squireEntityId).add()
                .append(new KeyedCodec<>("TargetEntityId", Codec.STRING),
                        (SquireBuffDrop c, String v) -> c.targetEntityId = v != null ? v : "", c -> c.targetEntityId).add()
                .append(new KeyedCodec<>("Kind", Codec.STRING),
                        (SquireBuffDrop c, String v) -> c.kind = v != null ? v : "", c -> c.kind).add()
                .append(new KeyedCodec<>("Potency", Codec.DOUBLE),
                        (SquireBuffDrop c, Double v) -> c.potency = v, c -> c.potency).add()
                .append(new KeyedCodec<>("ExpiresAtMs", Codec.LONG),
                        (SquireBuffDrop c, Long v) -> c.expiresAtMs = v, c -> c.expiresAtMs).add()
                .append(new KeyedCodec<>("GearSlug", Codec.STRING),
                        (SquireBuffDrop c, String v) -> c.gearSlug = v != null ? v : "", c -> c.gearSlug).add()
                .append(new KeyedCodec<>("GlowLevel", Codec.INTEGER),
                        (SquireBuffDrop c, Integer v) -> c.glowLevel = v != null ? v : 4, c -> c.glowLevel).add()
                .build();
    }
}
