package npc;

import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import model.PlacedStructureEntry;

public final class ClanUnit implements Component<EntityStore> {
    public enum UnitKind {
        WARRIOR,
        ARCHER,
        MAGE,
        BRUTE,
        SQUIRE;

        public boolean isRanged() {
            return this == ARCHER || this == MAGE;
        }
    }

    @Nonnull
    public static final BuilderCodec<ClanUnit> CODEC;

    public static ComponentType<EntityStore, ClanUnit> COMPONENT_TYPE;

    @Nonnull
    private String ownerClanId = "";
    @Nonnull
    private String unitKind = UnitKind.WARRIOR.name();
    private int unitNumber;
    @Nonnull
    private String lockedNodeId = "";
    @Nonnull
    private String siegeSourceNodeId = "";
    /** Field party this unit belongs to ("" when unaffiliated — ordinary garrison unit). */
    @Nonnull
    private String partyId = "";
    private float damageMultiplier = 1.0f;
    private int speedUpgradeLevel;
    private boolean holdPost;
    private double holdX;
    private double holdY;
    private double holdZ;
    /** Stationary battlement slit guard: not player-manageable and does not block siege victory. */
    private boolean garrisonGuard;
    /** One-shot flag consumed after the role's live health maximum is available. */
    private boolean healthRestorePending;
    /**
     * Live health as of the last tick, saved with the unit; negative when unknown (older saves).
     * Chunk loads bring units back clamped to the shared Health base, so this restores them.
     */
    private float savedHealth = -1f;
    /** False on a unit just decoded from a chunk; true once this object has tracked live health. */
    private transient boolean healthTracked;
    /** Catch-up sprint from the march blob. Not saved; 1 when the unit is not straggling. */
    private transient double marchSpeedFactor = 1.0;
    /** Realm combat-health multiplier already folded into this unit's health modifier; 0 when unknown. */
    private double appliedRealmHealthMultiplier;

    public ClanUnit() {
    }

    @Nonnull
    public static ComponentType<EntityStore, ClanUnit> getComponentType() {
        return COMPONENT_TYPE;
    }

    public boolean hasOwnerClan() {
        return ownerClanId != null && !ownerClanId.isBlank();
    }

    public UUID getOwnerClanUuid() {
        if (!hasOwnerClan()) {
            return null;
        }
        try {
            return UUID.fromString(ownerClanId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public void setOwnerClanUuid(UUID clanId) {
        this.ownerClanId = clanId != null ? clanId.toString() : "";
    }

    @Nonnull
    public UnitKind getUnitKind() {
        if ("TRAPPER".equals(unitKind)) {
            return UnitKind.SQUIRE;
        }
        try {
            return UnitKind.valueOf(unitKind);
        } catch (IllegalArgumentException ignored) {
            return UnitKind.WARRIOR;
        }
    }

    public void setUnitKind(@Nonnull UnitKind kind) {
        this.unitKind = kind.name();
    }

    public int getUnitNumber() {
        return Math.max(0, unitNumber);
    }

    public void setUnitNumber(int unitNumber) {
        this.unitNumber = Math.max(0, unitNumber);
    }

    @Nullable
    public UUID getLockedNodeUuid() {
        return parseUuid(lockedNodeId);
    }

    public boolean isLockedToNode(@Nullable UUID nodeId) {
        UUID locked = getLockedNodeUuid();
        return locked != null && locked.equals(nodeId);
    }

    public void setLockedNodeUuid(@Nullable UUID nodeId) {
        this.lockedNodeId = nodeId != null ? nodeId.toString() : "";
    }

    /** Node this unit set out from when ordered to attack; used to send it home after a won siege. */
    @Nullable
    public UUID getSiegeSourceNodeUuid() {
        return parseUuid(siegeSourceNodeId);
    }

    public void setSiegeSourceNodeUuid(@Nullable UUID nodeId) {
        this.siegeSourceNodeId = nodeId != null ? nodeId.toString() : "";
    }

    /** Field party this unit belongs to, or null when unaffiliated. */
    @Nullable
    public UUID getPartyUuid() {
        return parseUuid(partyId);
    }

    public void setPartyUuid(@Nullable UUID partyId) {
        this.partyId = partyId != null ? partyId.toString() : "";
    }

    public boolean isInParty() {
        return getPartyUuid() != null;
    }

    public float getDamageMultiplier() {
        return damageMultiplier;
    }

    public void setDamageMultiplier(float damageMultiplier) {
        this.damageMultiplier = Math.max(1.0f, damageMultiplier);
    }

    /** Unit speed-upgrade level (0-4) snapshotted at spawn; selects the travel mount. */
    public int getSpeedUpgradeLevel() {
        return clampUpgradeLevel(speedUpgradeLevel);
    }

    public void setSpeedUpgradeLevel(int speedUpgradeLevel) {
        this.speedUpgradeLevel = clampUpgradeLevel(speedUpgradeLevel);
    }

    public double getMarchSpeedFactor() {
        return marchSpeedFactor > 0.0 ? marchSpeedFactor : 1.0;
    }

    public void setMarchSpeedFactor(double marchSpeedFactor) {
        this.marchSpeedFactor = marchSpeedFactor > 0.0 ? marchSpeedFactor : 1.0;
    }

    public boolean isHoldPost() {
        return holdPost;
    }

    /** True for battlement slit guards spawned by the slit upgrade garrison. */
    public boolean isGarrisonGuard() {
        return garrisonGuard;
    }

    public void setGarrisonGuard(boolean garrisonGuard) {
        this.garrisonGuard = garrisonGuard;
    }

    public boolean isHealthRestorePending() {
        return healthRestorePending;
    }

    public void setHealthRestorePending(boolean healthRestorePending) {
        this.healthRestorePending = healthRestorePending;
    }

    public double getAppliedRealmHealthMultiplier() {
        return appliedRealmHealthMultiplier;
    }

    public void setAppliedRealmHealthMultiplier(double appliedRealmHealthMultiplier) {
        this.appliedRealmHealthMultiplier = appliedRealmHealthMultiplier;
    }

    public float getSavedHealth() {
        return savedHealth;
    }

    public boolean isHealthTracked() {
        return healthTracked;
    }

    /** Records live health in place; serialization reads this object, so no component swap is needed. */
    public void trackHealth(float health) {
        this.savedHealth = health;
        this.healthTracked = true;
    }

    public void snapHoldPost(@Nonnull Vector3d position) {
        this.holdPost = true;
        this.holdX = position.x;
        this.holdY = position.y;
        this.holdZ = position.z;
    }

    public void clearHoldPost() {
        this.holdPost = false;
    }

    @Nonnull
    public Vector3d getHoldPosition() {
        return new Vector3d(holdX, holdY, holdZ);
    }

    /** How far a guard may stand above or below its post: a step or slab on the deck, never a stair down. */
    public static final double HOLD_VERTICAL_LEASH = 1.5;

    /**
     * Outside the guard's room: more than {@code leash} across, or more than
     * {@link #HOLD_VERTICAL_LEASH} up or down. Free to shuffle along a deck for a firing line,
     * but a stair down leaves the post even while it stays close across.
     */
    public boolean isOutsideHoldLeash(@Nonnull Vector3d position, double leash) {
        if (!holdPost || leash <= 0.0) {
            return false;
        }
        double dx = position.x - holdX;
        double dz = position.z - holdZ;
        return (dx * dx) + (dz * dz) > leash * leash || Math.abs(position.y - holdY) > HOLD_VERTICAL_LEASH;
    }

    private static int clampUpgradeLevel(int level) {
        return Math.max(0, Math.min(PlacedStructureEntry.MAX_PURCHASED_UPGRADE_LEVEL, level));
    }

    @Override
    public Component<EntityStore> clone() {
        ClanUnit copy = new ClanUnit();
        copy.ownerClanId = ownerClanId;
        copy.unitKind = unitKind;
        copy.unitNumber = unitNumber;
        copy.lockedNodeId = lockedNodeId;
        copy.siegeSourceNodeId = siegeSourceNodeId;
        copy.partyId = partyId;
        copy.damageMultiplier = damageMultiplier;
        copy.speedUpgradeLevel = speedUpgradeLevel;
        copy.holdPost = holdPost;
        copy.holdX = holdX;
        copy.holdY = holdY;
        copy.holdZ = holdZ;
        copy.garrisonGuard = garrisonGuard;
        copy.healthRestorePending = healthRestorePending;
        copy.savedHealth = savedHealth;
        copy.healthTracked = healthTracked;
        // The march pace is not copied: the squad pass that set it restores it by the old ref, so a
        // replacement (role change) would keep a stale sprint or crawl; it re-applies within a pass.
        copy.appliedRealmHealthMultiplier = appliedRealmHealthMultiplier;
        return copy;
    }

    @Nullable
    private static UUID parseUuid(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    static {
        CODEC = BuilderCodec.builder(ClanUnit.class, ClanUnit::new)
                .append(new KeyedCodec<>("OwnerClanId", Codec.STRING),
                        (ClanUnit component, String value) -> component.ownerClanId = value,
                        (ClanUnit component) -> component.ownerClanId)
                .add()
                .append(new KeyedCodec<>("UnitKind", Codec.STRING),
                        (ClanUnit component, String value) -> component.unitKind = value,
                        (ClanUnit component) -> component.unitKind)
                .add()
                .append(new KeyedCodec<>("UnitNumber", Codec.INTEGER),
                        (ClanUnit component, Integer value) -> component.unitNumber = value,
                        (ClanUnit component) -> component.unitNumber)
                .add()
                .append(new KeyedCodec<>("LockedNodeId", Codec.STRING),
                        (ClanUnit component, String value) -> component.lockedNodeId = value,
                        (ClanUnit component) -> component.lockedNodeId)
                .add()
                .append(new KeyedCodec<>("SiegeSourceNodeId", Codec.STRING),
                        (ClanUnit component, String value) -> component.siegeSourceNodeId = value,
                        (ClanUnit component) -> component.siegeSourceNodeId)
                .add()
                .append(new KeyedCodec<>("PartyId", Codec.STRING),
                        (ClanUnit component, String value) -> component.partyId = value != null ? value : "",
                        (ClanUnit component) -> component.partyId)
                .add()
                .append(new KeyedCodec<>("DamageMultiplier", Codec.FLOAT),
                        (ClanUnit component, Float value) -> component.damageMultiplier = value,
                        (ClanUnit component) -> component.damageMultiplier)
                .add()
                .append(new KeyedCodec<>("SpeedUpgradeLevel", Codec.INTEGER),
                        (ClanUnit component, Integer value) -> component.speedUpgradeLevel = value,
                        (ClanUnit component) -> component.speedUpgradeLevel)
                .add()
                .append(new KeyedCodec<>("HoldPost", Codec.BOOLEAN),
                        (ClanUnit component, Boolean value) -> component.holdPost = value,
                        (ClanUnit component) -> component.holdPost)
                .add()
                .append(new KeyedCodec<>("HoldX", Codec.DOUBLE),
                        (ClanUnit component, Double value) -> component.holdX = value,
                        (ClanUnit component) -> component.holdX)
                .add()
                .append(new KeyedCodec<>("HoldY", Codec.DOUBLE),
                        (ClanUnit component, Double value) -> component.holdY = value,
                        (ClanUnit component) -> component.holdY)
                .add()
                .append(new KeyedCodec<>("HoldZ", Codec.DOUBLE),
                        (ClanUnit component, Double value) -> component.holdZ = value,
                        (ClanUnit component) -> component.holdZ)
                .add()
                .append(new KeyedCodec<>("GarrisonGuard", Codec.BOOLEAN),
                        (ClanUnit component, Boolean value) -> component.garrisonGuard = value != null && value,
                        (ClanUnit component) -> component.garrisonGuard)
                .add()
                .append(new KeyedCodec<>("HealthRestorePending", Codec.BOOLEAN),
                        (ClanUnit component, Boolean value) -> component.healthRestorePending = value != null && value,
                        (ClanUnit component) -> component.healthRestorePending)
                .add()
                .append(new KeyedCodec<>("SavedHealth", Codec.FLOAT),
                        (ClanUnit component, Float value) -> component.savedHealth = value != null ? value : -1f,
                        (ClanUnit component) -> component.savedHealth)
                .add()
                .append(new KeyedCodec<>("AppliedRealmHealthMultiplier", Codec.DOUBLE),
                        (ClanUnit component, Double value) -> component.appliedRealmHealthMultiplier = value != null ? value : 0,
                        (ClanUnit component) -> component.appliedRealmHealthMultiplier)
                .add()
                .build();
    }
}
