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
import com.hypixel.hytale.math.vector.Vector3dUtil;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Persisted alongside {@link ClanUnit}, records the mod-assigned combat target and leash anchor.
 * Written by {@code ClanUnitCombatTargetSystem} (guard) and {@code SiegeCombatSystem}
 * (attacker ENGAGE). The custom {@code SensorCRCombatTarget}
 * reads the target ref to drive the vanilla Converge/Chase/Attack states, replacing vanilla
 * attitude-based detection so the mod fully owns target selection.
 *
 * <p>The {@code targetEntityId} is the entity UUID (not a live {@code Ref}) so it survives role
 * changes and chunk reloads; the ticking system re-resolves it to a {@code Ref} each tick.
 */
public final class ClanUnitCombatTarget implements Component<EntityStore> {
    @Nonnull
    public static final BuilderCodec<ClanUnitCombatTarget> CODEC;

    public static ComponentType<EntityStore, ClanUnitCombatTarget> COMPONENT_TYPE;

    /** Entity UUID of the chosen enemy clan unit, or empty when no target is assigned. */
    @Nonnull
    private String targetEntityId = "";
    /** Leash anchor: where the unit returns when it strays beyond {@link #leashRange}. */
    @Nonnull
    private Vector3d anchorPosition = new Vector3d();
    /** Horizontal distance at which the unit engages its target. */
    private double engageRange = 15.0;
    /** Horizontal distance from {@link #anchorPosition} beyond which the unit leashes home. */
    private double leashRange = 30.0;
    /** Last tick (ms) at which the target was (re)assigned. */
    private long lastAssignedMs;

    public ClanUnitCombatTarget() {
    }

    public ClanUnitCombatTarget(@Nullable UUID targetEntityId,
                                @Nonnull Vector3d anchorPosition,
                                double engageRange,
                                double leashRange,
                                long lastAssignedMs) {
        this.targetEntityId = targetEntityId != null ? targetEntityId.toString() : "";
        this.anchorPosition = new Vector3d(anchorPosition);
        this.engageRange = Math.max(0.0, engageRange);
        this.leashRange = Math.max(0.0, leashRange);
        this.lastAssignedMs = lastAssignedMs;
    }

    @Nonnull
    public static ComponentType<EntityStore, ClanUnitCombatTarget> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public UUID getTargetEntityUuid() {
        if (targetEntityId == null || targetEntityId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(targetEntityId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public boolean hasTarget() {
        return getTargetEntityUuid() != null;
    }

    public void clearTarget() {
        this.targetEntityId = "";
    }

    public void setTargetEntityUuid(@Nullable UUID uuid) {
        this.targetEntityId = uuid != null ? uuid.toString() : "";
    }

    @Nonnull
    public Vector3d getAnchorPosition() {
        return anchorPosition;
    }

    public void setAnchorPosition(@Nonnull Vector3d anchorPosition) {
        this.anchorPosition = new Vector3d(anchorPosition);
    }

    public double getEngageRange() {
        return engageRange;
    }

    public void setEngageRange(double engageRange) {
        this.engageRange = Math.max(0.0, engageRange);
    }

    public double getLeashRange() {
        return leashRange;
    }

    public void setLeashRange(double leashRange) {
        this.leashRange = Math.max(0.0, leashRange);
    }

    public long getLastAssignedMs() {
        return lastAssignedMs;
    }

    public void setLastAssignedMs(long lastAssignedMs) {
        this.lastAssignedMs = lastAssignedMs;
    }

    @Override
    public Component<EntityStore> clone() {
        ClanUnitCombatTarget copy = new ClanUnitCombatTarget();
        copy.targetEntityId = targetEntityId;
        copy.anchorPosition = new Vector3d(anchorPosition);
        copy.engageRange = engageRange;
        copy.leashRange = leashRange;
        copy.lastAssignedMs = lastAssignedMs;
        return copy;
    }

    static {
        CODEC = BuilderCodec.builder(ClanUnitCombatTarget.class, ClanUnitCombatTarget::new)
                .append(new KeyedCodec<>("TargetEntityId", Codec.STRING),
                        (ClanUnitCombatTarget c, String v) -> c.targetEntityId = v,
                        c -> c.targetEntityId)
                .add()
                .append(new KeyedCodec<>("AnchorPosition", Vector3dUtil.CODEC),
                        (ClanUnitCombatTarget c, Vector3d v) -> c.anchorPosition = new Vector3d(v),
                        ClanUnitCombatTarget::getAnchorPosition)
                .add()
                .append(new KeyedCodec<>("EngageRange", Codec.DOUBLE),
                        (ClanUnitCombatTarget c, Double v) -> c.engageRange = v,
                        ClanUnitCombatTarget::getEngageRange)
                .add()
                .append(new KeyedCodec<>("LeashRange", Codec.DOUBLE),
                        (ClanUnitCombatTarget c, Double v) -> c.leashRange = v,
                        ClanUnitCombatTarget::getLeashRange)
                .add()
                .append(new KeyedCodec<>("LastAssignedMs", Codec.LONG),
                        (ClanUnitCombatTarget c, Long v) -> c.lastAssignedMs = v,
                        ClanUnitCombatTarget::getLastAssignedMs)
                .add()
                .build();
    }
}
