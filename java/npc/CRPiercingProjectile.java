package npc;

import java.util.HashSet;
import java.util.Set;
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

public final class CRPiercingProjectile implements Component<EntityStore> {
    public static final String KIND_ARROW = "Arrow";
    public static final String KIND_MAGE_BOLT = "MageBolt";
    /** Visual-only gate batter projectile; passes through all units, hits blocks only. */
    public static final String KIND_GATE = "Gate";

    @Nonnull
    public static final BuilderCodec<CRPiercingProjectile> CODEC;

    public static ComponentType<EntityStore, CRPiercingProjectile> COMPONENT_TYPE;

    @Nonnull
    private String shooterEntityId = "";
    @Nonnull
    private String projectileKind = KIND_ARROW;
    @Nonnull
    private Vector3d previousPosition = new Vector3d();
    @Nonnull
    private String hitEntityIds = "";
    private boolean structureImpactApplied;
    @Nullable
    private transient Set<UUID> hitIdCache;
    public boolean isStructureImpactApplied() { return structureImpactApplied; }
    public void markStructureImpactApplied() { structureImpactApplied=true; }

    public CRPiercingProjectile() {
    }

    public CRPiercingProjectile(@Nullable UUID shooterEntityUuid,
                                @Nonnull String projectileKind,
                                @Nonnull Vector3d previousPosition) {
        this.shooterEntityId = shooterEntityUuid != null ? shooterEntityUuid.toString() : "";
        this.projectileKind = projectileKind;
        this.previousPosition = new Vector3d(previousPosition);
    }

    @Nonnull
    public static ComponentType<EntityStore, CRPiercingProjectile> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public UUID getShooterEntityUuid() {
        return uuidFromString(shooterEntityId);
    }

    public void setShooterEntityUuid(@Nullable UUID uuid) {
        this.shooterEntityId = uuid != null ? uuid.toString() : "";
    }

    @Nonnull
    public String getProjectileKind() {
        return projectileKind;
    }

    public void setProjectileKind(@Nonnull String projectileKind) {
        this.projectileKind = projectileKind;
    }

    @Nonnull
    public Vector3d getPreviousPosition() {
        return previousPosition;
    }

    public void setPreviousPosition(@Nonnull Vector3d previousPosition) {
        this.previousPosition = new Vector3d(previousPosition);
    }

    public boolean hasHit(@Nullable UUID uuid) {
        return uuid != null && hitIds().contains(uuid);
    }

    public int hitCount() {
        return hitIds().size();
    }

    public void addHit(@Nullable UUID uuid) {
        if (uuid == null || hasHit(uuid)) {
            return;
        }
        if (hitEntityIds == null || hitEntityIds.isBlank()) {
            hitEntityIds = uuid.toString();
        } else {
            hitEntityIds = hitEntityIds + ";" + uuid;
        }
        if (hitIdCache != null) {
            hitIdCache.add(uuid);
        }
    }

    @Nonnull
    private Set<UUID> hitIds() {
        if (hitIdCache != null) {
            return hitIdCache;
        }
        if (hitEntityIds == null || hitEntityIds.isBlank()) {
            return Set.of();
        }
        Set<UUID> out = new HashSet<>();
        for (String part : hitEntityIds.split(";")) {
            UUID uuid = uuidFromString(part);
            if (uuid != null) {
                out.add(uuid);
            }
        }
        hitIdCache = out;
        return out;
    }

    @Nullable
    private static UUID uuidFromString(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @Override
    public Component<EntityStore> clone() {
        CRPiercingProjectile copy = new CRPiercingProjectile();
        copy.shooterEntityId = shooterEntityId;
        copy.projectileKind = projectileKind;
        copy.previousPosition = new Vector3d(previousPosition);
        copy.hitEntityIds = hitEntityIds;
        copy.structureImpactApplied=structureImpactApplied;
        return copy;
    }

    static {
        CODEC = BuilderCodec.builder(CRPiercingProjectile.class, CRPiercingProjectile::new)
                .append(new KeyedCodec<>("ShooterEntityId", Codec.STRING),
                        (CRPiercingProjectile c, String v) -> c.shooterEntityId = v,
                        c -> c.shooterEntityId)
                .add()
                .append(new KeyedCodec<>("ProjectileKind", Codec.STRING),
                        (CRPiercingProjectile c, String v) -> c.projectileKind = v,
                        CRPiercingProjectile::getProjectileKind)
                .add()
                .append(new KeyedCodec<>("PreviousPosition", Vector3dUtil.CODEC),
                        (CRPiercingProjectile c, Vector3d v) -> c.previousPosition = new Vector3d(v),
                        CRPiercingProjectile::getPreviousPosition)
                .add()
                .append(new KeyedCodec<>("HitEntityIds", Codec.STRING),
                        (CRPiercingProjectile c, String v) -> {
                            c.hitEntityIds = v;
                            c.hitIdCache = null;
                        },
                        c -> c.hitEntityIds)
                .add()
                .append(new KeyedCodec<>("StructureImpactApplied",Codec.BOOLEAN),
                        (CRPiercingProjectile c,Boolean value)->c.structureImpactApplied=value,
                        CRPiercingProjectile::isStructureImpactApplied)
                .add()
                .build();
    }
}
