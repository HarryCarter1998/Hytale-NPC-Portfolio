package npc.interactions;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.joml.Vector3d;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.AddReason;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.asset.type.projectile.config.Projectile;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.entities.ProjectileComponent;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.modules.entity.DespawnComponent;
import com.hypixel.hytale.server.core.modules.entity.component.HeadRotation;
import com.hypixel.hytale.server.core.modules.entity.component.ModelComponent;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.SimpleInstantInteraction;
import com.hypixel.hytale.server.core.modules.projectile.config.BallisticData;
import com.hypixel.hytale.server.core.modules.projectile.config.BallisticDataProvider;
import com.hypixel.hytale.server.core.modules.time.TimeResource;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.core.util.TargetUtil;

import config.GameConfig;
import config.ContestedRealmsConfig;
import npc.ClanUnit;
import npc.CRPiercingProjectile;
import service.GateDoorService;
import util.combat.BallisticAimUtil;
import util.combat.BallisticAimUtil.AimSolution;
import util.combat.ShotClearanceProbe;
import util.spawn.ClanUnitSpawnCosmeticsUtil;
import util.text.CombatLog;
import util.text.SiegeDirectiveLog;

@SuppressWarnings("deprecation")
public final class LaunchPiercingProjectileInteraction extends SimpleInstantInteraction implements BallisticDataProvider {
    @Nonnull
    public static final BuilderCodec<LaunchPiercingProjectileInteraction> CODEC;

    private static final String MAGE_BOLT_ID = "SiegeMage_Bolt";
    private static final String MAGE_GATE_BOLT_ID = "SiegeMage_Gate_Bolt";
    private static final String ARCHER_ARROW_ID = "SiegeArcher_Arrow";
    private static final String ARCHER_GATE_ARROW_ID = "SiegeArcher_Gate_Arrow";
    private static final float DEFAULT_DESPAWN_SECONDS = 60.0f;
    private static final double PROJECTILE_LIFECYCLE_MARGIN_SECONDS = 0.25;
    private static final HytaleLogger LOG = HytaleLogger.forEnclosingClass();

    @Nullable
    private String projectileId;
    @Nonnull
    private String projectileKind = CRPiercingProjectile.KIND_ARROW;

    @Nullable
    @Override
    public BallisticData getBallisticData() {
        String resolved = resolveProjectileId(null, null, projectileId, projectileKind);
        return resolved != null ? Projectile.getAssetMap().getAsset(resolved) : null;
    }

    @Override
    protected void firstRun(@Nonnull InteractionType type,
                            @Nonnull InteractionContext context,
                            @Nonnull CooldownHandler cooldownHandler) {
        // Every skip below completes quietly instead of setting InteractionState.Failed: the chain
        // is queued server-side and simulateFirstRun does nothing, so failing it here
        // desynchronises the interaction simulation and the engine deletes the shooter.
        var commandBuffer = context.getCommandBuffer();
        if (commandBuffer == null) {
            return;
        }

        var sourceRef = context.getEntity();
        String resolvedProjectileId = resolveProjectileId(commandBuffer, sourceRef, projectileId, projectileKind);
        if (resolvedProjectileId == null || resolvedProjectileId.isBlank()) {
            skipShot(commandBuffer, sourceRef, projectileKind, "no-projectile-id", projectileId);
            return;
        }

        var sourceUuidComponent = commandBuffer.getComponent(sourceRef, UUIDComponent.getComponentType());
        if (sourceUuidComponent == null) {
            skipShot(commandBuffer, sourceRef, projectileKind, "no-uuid", resolvedProjectileId);
            return;
        }

        Projectile projectileConfig = Projectile.getAssetMap().getAsset(resolvedProjectileId);
        AimSolution aim = resolveLaunchAim(commandBuffer, sourceRef, projectileKind, projectileConfig);
        if (aim == null) {
            // Unreachable target (or missing geometry): complete quietly rather than failing the
            // chain mid-tick, which desynchronises the interaction simulation and deletes the NPC.
            traceShot(commandBuffer, sourceRef, projectileKind, "no-aim");
            return;
        }
        // Last-line corridor guard: positions shift during the bow wind-up, so re-probe the actual
        // launch geometry before spawning. A blocked corridor skips the shot instead of clipping
        // the parapet or beam. Gate-batter shots aim at doors and stay on GateShotLos.
        if ((CRPiercingProjectile.KIND_ARROW.equals(projectileKind)
                || CRPiercingProjectile.KIND_MAGE_BOLT.equals(projectileKind))
                && projectileConfig != null
                && !combatShotClear(commandBuffer, sourceRef, aim, projectileConfig)) {
            // Complete quietly instead of setting InteractionState.Failed: the chain was queued
            // server-side, and failing it mid-chain desynchronises the interaction simulation
            // ("Simulation and server tick are not in sync ... Root: SiegeArcher_Bow_Shoot"),
            // which makes the engine delete the shooter. No projectile spawns either way.
            traceShot(commandBuffer, sourceRef, projectileKind, "blocked");
            return;
        }

        // Subtle launch spread applied after the corridor check: units can miss, and their shots
        // are not locked onto the same beam edge when firing through embrasures.
        aim = applyShotSpread(aim);
        traceShot(commandBuffer, sourceRef, projectileKind, "launched");

        if (SiegeDirectiveLog.isTracing()) {
            ClanUnit shooter = commandBuffer.getComponent(sourceRef, ClanUnit.getComponentType());
            SiegeDirectiveLog.throttled("Fire", sourceUuidComponent.getUuid(),
                    shooter != null ? shooter.getUnitKind() : null, "launched",
                    "projectile=" + resolvedProjectileId
                            + " pos=" + SiegeDirectiveLog.fmtPos(new Vector3d(aim.eyeX(), aim.eyeY(), aim.eyeZ()))
                            + String.format(" yaw=%.3f pitch=%.3f", aim.yaw(), aim.pitch()),
                    500L);
        }

        Vector3d spawnPosition = BallisticAimUtil.positionFromAim(aim);
        Rotation3f spawnRotation = BallisticAimUtil.rotationFromAim(aim.pitch(), aim.yaw());

        var timeResource = commandBuffer.getResource(TimeResource.getResourceType());
        var holder = ProjectileComponent.assembleDefaultProjectile(
                timeResource, resolvedProjectileId, spawnPosition, spawnRotation);
        var projectileComponent = holder.getComponent(ProjectileComponent.getComponentType());
        if (projectileComponent == null) {
            skipShot(commandBuffer, sourceRef, projectileKind, "no-projectile-component", resolvedProjectileId);
            return;
        }

        if (projectileComponent.getProjectile() == null && !projectileComponent.initialize()) {
            skipShot(commandBuffer, sourceRef, projectileKind, "init-failed", resolvedProjectileId);
            return;
        }

        Projectile initializedProjectile = projectileComponent.getProjectile();
        float despawnSeconds = computeDespawnSeconds(
                commandBuffer, sourceRef, projectileKind, initializedProjectile, aim.pitch());
        holder.putComponent(DespawnComponent.getComponentType(),
                DespawnComponent.despawnInSeconds(timeResource, despawnSeconds));

        projectileComponent.shoot(
                holder, sourceUuidComponent.getUuid(),
                aim.eyeX(), aim.eyeY(), aim.eyeZ(), aim.yaw(), aim.pitch());
        var projectileTransform = holder.getComponent(TransformComponent.getComponentType());
        Vector3d trackedSpawn = projectileTransform != null
                ? projectileTransform.getPosition()
                : new Vector3d(spawnPosition);
        holder.putComponent(CRPiercingProjectile.getComponentType(),
                new CRPiercingProjectile(sourceUuidComponent.getUuid(), projectileKind, trackedSpawn));
        commandBuffer.addEntity(holder, AddReason.SPAWN);
    }

    /** A shot that cannot be built (bad id or projectile asset): warn rate-limited, spawn nothing. */
    private static void skipShot(@Nonnull CommandBuffer<EntityStore> commandBuffer,
                                 @Nonnull Ref<EntityStore> sourceRef,
                                 @Nonnull String projectileKind,
                                 @Nonnull String reason,
                                 @Nullable String projectile) {
        LOG.at(Level.WARNING).atMostEvery(1, TimeUnit.MINUTES).log(
                "[Projectile] shot skipped: %s (kind=%s projectile=%s)", reason, projectileKind, projectile);
        traceShot(commandBuffer, sourceRef, projectileKind, reason);
    }

    /** {@code [CombatTrace] shot}: every combat arrow or bolt the AI looses, including skipped ones. */
    private static void traceShot(@Nonnull CommandBuffer<EntityStore> commandBuffer,
                                  @Nonnull Ref<EntityStore> sourceRef,
                                  @Nonnull String projectileKind,
                                  @Nonnull String result) {
        if (!CombatLog.isTracing() || !(CRPiercingProjectile.KIND_ARROW.equals(projectileKind)
                || CRPiercingProjectile.KIND_MAGE_BOLT.equals(projectileKind))) {
            return;
        }
        Ref<EntityStore> targetRef = BallisticAimUtil.resolveCombatTargetRef(commandBuffer, sourceRef);
        TransformComponent from = commandBuffer.getComponent(sourceRef, TransformComponent.getComponentType());
        TransformComponent to = targetRef != null && targetRef.isValid()
                ? commandBuffer.getComponent(targetRef, TransformComponent.getComponentType()) : null;
        String dist = from != null && to != null
                ? CombatLog.tenth(Math.hypot(to.getPosition().x() - from.getPosition().x(),
                        to.getPosition().z() - from.getPosition().z()))
                : "none";
        World world = commandBuffer.getExternalData().getWorld();
        CombatLog.trace("shot",
                "world", world != null ? world.getName() : null,
                "shooter", CombatLog.who(commandBuffer.getStore(), sourceRef, null).text(),
                "target", CombatLog.who(commandBuffer.getStore(), targetRef, null).text(),
                "dist", dist, "result", result);
    }

    @Nullable
    private static AimSolution resolveLaunchAim(@Nonnull CommandBuffer<EntityStore> commandBuffer,
                                                @Nonnull Ref<EntityStore> sourceRef,
                                                @Nonnull String projectileKind,
                                                @Nullable Projectile projectileConfig) {
        boolean gateBatter = CRPiercingProjectile.KIND_GATE.equals(projectileKind);
        boolean combatKind = CRPiercingProjectile.KIND_ARROW.equals(projectileKind)
                || CRPiercingProjectile.KIND_MAGE_BOLT.equals(projectileKind);

        HeadRotation headRotation = commandBuffer.getComponent(sourceRef, HeadRotation.getComponentType());
        TransformComponent transform = commandBuffer.getComponent(sourceRef, TransformComponent.getComponentType());

        if (combatKind) {
            Ref<EntityStore> targetRef = BallisticAimUtil.resolveCombatTargetRef(commandBuffer, sourceRef);
            if (targetRef != null) {
                AimSolution combatAim = BallisticAimUtil.computeBallisticAim(
                        commandBuffer, sourceRef, targetRef, projectileConfig);
                if (combatAim != null) {
                    logProjectileAim(sourceRef, commandBuffer, projectileKind, "combatBallistic", combatAim);
                    return combatAim;
                }
                // No arc reaches this target: do not fall through to the straight-line head/look
                // aim (the projectile would drop short). Skip the shot entirely.
                if (BallisticAimUtil.targetOutOfBallisticReach(
                        commandBuffer, sourceRef, targetRef, projectileConfig)) {
                    logUnreachableShot(sourceRef, commandBuffer, projectileKind);
                    return null;
                }
            }
        }

        if ((gateBatter || combatKind)
                && headRotation != null
                && transform != null
                && Math.abs(headRotation.getRotation().pitch()) > 0.01f) {
            AimSolution headAim = aimFromHead(commandBuffer, sourceRef, headRotation, transform);
            if (headAim != null) {
                logProjectileAim(sourceRef, commandBuffer, projectileKind,
                        gateBatter ? "gateHead" : "headFallback", headAim);
                return headAim;
            }
        }

        var look = TargetUtil.getLook(sourceRef, commandBuffer);
        var position = look.getPosition();
        var rotation = look.getRotation();
        AimSolution lookAim = new AimSolution(
                position.x(), position.y(), position.z(),
                rotation.yaw(), rotation.pitch(),
                0.0, 0.0, 0.0);
        logProjectileAim(sourceRef, commandBuffer, projectileKind, "bodyLook", lookAim);
        return lookAim;
    }

    /**
     * Fail-open corridor re-check for an aimed combat shot. Returns true when the flight tube from
     * the launch eye to the target's chest is clear, or when the check cannot run (missing world,
     * transform, or lock — sighted checks already gated the fire decision).
     */
    private static boolean combatShotClear(@Nonnull CommandBuffer<EntityStore> commandBuffer,
                                           @Nonnull Ref<EntityStore> sourceRef,
                                           @Nonnull AimSolution aim,
                                           @Nonnull Projectile projectileConfig) {
        Ref<EntityStore> targetRef = BallisticAimUtil.resolveCombatTargetRef(commandBuffer, sourceRef);
        if (targetRef == null) {
            return true;
        }
        var external = commandBuffer.getExternalData();
        World world = external != null ? external.getWorld() : null;
        TransformComponent targetTransform =
                commandBuffer.getComponent(targetRef, TransformComponent.getComponentType());
        if (world == null || targetTransform == null) {
            return true;
        }
        Vector3d targetPos = targetTransform.getPosition();
        ClanUnit shooter = commandBuffer.getComponent(sourceRef, ClanUnit.getComponentType());
        Vector3d aimPoint = new Vector3d(targetPos.x,
                targetPos.y + BallisticAimUtil.targetAimHeight(commandBuffer, targetRef,
                        shooter != null ? shooter.getUnitKind() : null),
                targetPos.z);
        double tubeScale = shooter != null && shooter.isGarrisonGuard()
                ? util.combat.RangedShotEval.GARRISON_TUBE_SCALE : 1.0;
        ShotClearanceProbe.Probe probe = ShotClearanceProbe.probe(
                world, aim.eyeX(), aim.eyeY(), aim.eyeZ(), aimPoint,
                projectileConfig.getMuzzleVelocity(), projectileConfig.getGravity(), tubeScale);
        if (!probe.clear() && SiegeDirectiveLog.isTracing()) {
            UUIDComponent shooterId = commandBuffer.getComponent(sourceRef, UUIDComponent.getComponentType());
            SiegeDirectiveLog.throttled(
                    "Fire",
                    shooterId != null ? shooterId.getUuid() : null,
                    shooter != null ? shooter.getUnitKind() : null,
                    "corridor-blocked",
                    "reason=" + probe.reason()
                            + " eye=" + SiegeDirectiveLog.fmtPos(new Vector3d(aim.eyeX(), aim.eyeY(), aim.eyeZ()))
                            + " target=" + SiegeDirectiveLog.fmtPos(aimPoint),
                    1000L);
        }
        return probe.clear();
    }

    /**
     * Random cone deviation applied to every clan-unit ranged shot at launch: a circular cone of
     * up to {@code RangedShotSpreadDegrees} around the aim, sampled in both yaw and pitch. The
     * deviation magnitude is uniform between 0 and the cone edge, so a perfect (0-degree) shot
     * stays possible and thick embrasure beams can still be threaded; worst case the shot is off
     * by the full cone. Configured by {@code RangedShotSpreadDegrees} (0 disables).
     */
    @Nonnull
    private static AimSolution applyShotSpread(@Nonnull AimSolution aim) {
        double coneDegrees = Math.max(0.0, ContestedRealmsConfig.get().rangedShotSpreadDegrees());
        if (coneDegrees <= 0.0) {
            return aim;
        }
        double[] offsets = sampleSpreadOffsets(
                Math.toRadians(coneDegrees), ThreadLocalRandom.current());
        float yaw = aim.yaw() + (float) offsets[0];
        float pitch = aim.pitch() + (float) offsets[1];
        return new AimSolution(
                aim.eyeX(), aim.eyeY(), aim.eyeZ(),
                yaw, pitch,
                aim.horizontal(), aim.dy(), aim.targetDist());
    }

    /**
     * Samples a {yaw, pitch} deviation inside a circular cone of the given half-angle. The
     * magnitude is uniform in [0, cone]: every deviation up to the cone edge is equally likely,
     * rather than rim-weighted, so near-perfect shots remain possible through narrow slits.
     */
    @Nonnull
    static double[] sampleSpreadOffsets(double coneRadians, @Nonnull java.util.Random random) {
        double magnitude = coneRadians * random.nextDouble();
        double azimuth = random.nextDouble(0.0, Math.PI * 2.0);
        return new double[]{magnitude * Math.cos(azimuth), magnitude * Math.sin(azimuth)};
    }

    @Nullable
    private static AimSolution aimFromHead(@Nonnull CommandBuffer<EntityStore> commandBuffer,
                                           @Nonnull Ref<EntityStore> sourceRef,
                                           @Nonnull HeadRotation headRotation,
                                           @Nonnull TransformComponent transform) {
        Vector3d bodyPos = transform.getPosition();
        float eyeHeight = 0.0f;
        ModelComponent modelComponent = commandBuffer.getComponent(sourceRef, ModelComponent.getComponentType());
        if (modelComponent != null) {
            eyeHeight = modelComponent.getModel().getEyeHeight(sourceRef, commandBuffer);
        }
        Rotation3f headRot = headRotation.getRotation();
        return new AimSolution(
                bodyPos.x, bodyPos.y + eyeHeight, bodyPos.z,
                headRot.yaw(), headRot.pitch(),
                0.0, 0.0, 0.0);
    }

    /** Tracing line when the locked target is beyond the projectile's ballistic arc. */
    private static void logUnreachableShot(@Nonnull Ref<EntityStore> sourceRef,
                                           @Nonnull CommandBuffer<EntityStore> commandBuffer,
                                           @Nonnull String projectileKind) {
        if (!SiegeDirectiveLog.isTracing()) {
            return;
        }
        UUIDComponent uuidComponent = commandBuffer.getComponent(sourceRef, UUIDComponent.getComponentType());
        ClanUnit shooter = commandBuffer.getComponent(sourceRef, ClanUnit.getComponentType());
        SiegeDirectiveLog.throttled("Fire",
                uuidComponent != null ? uuidComponent.getUuid() : null,
                shooter != null ? shooter.getUnitKind() : null,
                "unreachable",
                "kind=" + projectileKind,
                1000L);
    }

    private static void logProjectileAim(@Nonnull Ref<EntityStore> sourceRef,
                                         @Nonnull CommandBuffer<EntityStore> commandBuffer,
                                         @Nonnull String projectileKind,
                                         @Nonnull String aimSource,
                                         @Nonnull AimSolution aim) {
        if (!SiegeDirectiveLog.isTracing()) {
            return;
        }
        UUIDComponent uuidComponent = commandBuffer.getComponent(sourceRef, UUIDComponent.getComponentType());
        UUID unitId = uuidComponent != null ? uuidComponent.getUuid() : null;
        String tag = CRPiercingProjectile.KIND_GATE.equals(projectileKind) ? "gateProjectile" : "combatProjectile";
        SiegeDirectiveLog.info(String.format(
                "comp=%s unit=%s kind=%s aim=%s yaw=%.2f pitch=%.2f horizontal=%.2f dy=%.2f dist=%.2f",
                tag, shortId(unitId), projectileKind, aimSource,
                aim.yaw(), aim.pitch(), aim.horizontal(), aim.dy(), aim.targetDist()));
    }

    @Override
    protected void simulateFirstRun(@Nonnull InteractionType type,
                                    @Nonnull InteractionContext context,
                                    @Nonnull CooldownHandler cooldownHandler) {
    }

    /**
     * Gate projectiles use longer-lived tiered assets ({@code SiegeMage_Gate_Bolt},
     * {@code SiegeArcher_Gate_Arrow}) so bolts/arrows survive standoff range. Combat uses
     * {@code SiegeMage_Bolt} / {@code SiegeArcher_Arrow}. {@link CRPiercingProjectile#getProjectileKind()}
     * controls gate vs combat behaviour in {@link systems.PiercingProjectileSystem}.
     */
    @Nullable
    public static String resolveProjectileId(@Nullable CommandBuffer<EntityStore> commandBuffer,
                                             @Nullable Ref<EntityStore> sourceRef,
                                             @Nullable String configuredId,
                                             @Nonnull String projectileKind) {
        if (configuredId == null || configuredId.isBlank()) {
            return null;
        }
        if (CRPiercingProjectile.KIND_GATE.equals(projectileKind)) {
            String gateBaseId = configuredId;
            if (MAGE_BOLT_ID.equals(configuredId)) {
                gateBaseId = MAGE_GATE_BOLT_ID;
            } else if (ARCHER_ARROW_ID.equals(configuredId)) {
                gateBaseId = ARCHER_GATE_ARROW_ID;
            }
            if (MAGE_GATE_BOLT_ID.equals(gateBaseId) || ARCHER_GATE_ARROW_ID.equals(gateBaseId)) {
                int tier = tierFromShooterHotbar(commandBuffer, sourceRef);
                return gateBaseId + "_T" + tier;
            }
            return configuredId;
        }
        int tier = tierFromShooterHotbar(commandBuffer, sourceRef);
        return configuredId + "_T" + tier;
    }

    private static float computeDespawnSeconds(@Nonnull CommandBuffer<EntityStore> commandBuffer,
                                               @Nonnull Ref<EntityStore> sourceRef,
                                               @Nonnull String projectileKind,
                                               @Nullable Projectile projectileConfig,
                                               float launchPitch) {
        if (projectileConfig == null) {
            return DEFAULT_DESPAWN_SECONDS;
        }
        double velocity = projectileConfig.getMuzzleVelocity();
        if (velocity <= 0.0) {
            double jsonTtl = projectileConfig.getTimeToLive();
            return jsonTtl > 0.0 ? (float) jsonTtl : DEFAULT_DESPAWN_SECONDS;
        }

        ContestedRealmsConfig config = ContestedRealmsConfig.get();
        double margin = Math.max(0.0, config.projectileRangeMargin());
        double flightDistance;
        if (CRPiercingProjectile.KIND_GATE.equals(projectileKind)) {
            ClanUnit shooter = commandBuffer.getComponent(sourceRef, ClanUnit.getComponentType());
            if (shooter != null) {
                flightDistance = GateDoorService.gateBatterDamageRange(shooter.getUnitKind())
                        + Math.max(0.0, config.projectileGateStructureReach())
                        + margin;
            } else {
                flightDistance = config.siegeRangedEngageRange() + margin;
            }
        } else {
            ClanUnit shooter = commandBuffer.getComponent(sourceRef, ClanUnit.getComponentType());
            ClanUnit.UnitKind kind = shooter != null ? shooter.getUnitKind() : ClanUnit.UnitKind.ARCHER;
            boolean garrisonGuard = shooter != null && shooter.isGarrisonGuard();
            TransformComponent shooterTransform =
                    commandBuffer.getComponent(sourceRef, TransformComponent.getComponentType());
            Ref<EntityStore> targetRef = BallisticAimUtil.resolveCombatTargetRef(commandBuffer, sourceRef);
            TransformComponent targetTransform = targetRef != null
                    ? commandBuffer.getComponent(targetRef, TransformComponent.getComponentType())
                    : null;
            if (shooterTransform != null && targetTransform != null) {
                flightDistance = GameConfig.siegeWeaponEngageRange(kind, garrisonGuard,
                        shooterTransform.getPosition().y, targetTransform.getPosition().y) + margin;
            } else {
                flightDistance = GameConfig.siegeWeaponEngageRange(kind, garrisonGuard) + margin;
            }
        }
        double horizontalVelocity = Math.abs(velocity * Math.cos(launchPitch));
        if (horizontalVelocity < 0.01) {
            horizontalVelocity = velocity;
        }
        double seconds = flightDistance / horizontalVelocity + PROJECTILE_LIFECYCLE_MARGIN_SECONDS;
        if (CRPiercingProjectile.KIND_MAGE_BOLT.equals(projectileKind)) {
            seconds *= config.mageBoltLifetimeMultiplier();
        }
        return (float) seconds;
    }

    private static int tierFromShooterHotbar(@Nullable CommandBuffer<EntityStore> commandBuffer,
                                             @Nullable Ref<EntityStore> sourceRef) {
        if (commandBuffer == null || sourceRef == null || !sourceRef.isValid()) {
            return ClanUnitSpawnCosmeticsUtil.MIN_COSMETIC_TIER;
        }
        InventoryComponent.Hotbar hotbarComponent = commandBuffer.getComponent(sourceRef, InventoryComponent.Hotbar.getComponentType());
        if (hotbarComponent == null) {
            return ClanUnitSpawnCosmeticsUtil.MIN_COSMETIC_TIER;
        }
        ItemContainer hotbar = hotbarComponent.getInventory();
        if (hotbar == null) {
            return ClanUnitSpawnCosmeticsUtil.MIN_COSMETIC_TIER;
        }
        ItemStack weapon = hotbar.getItemStack((short) 0);
        if (weapon == null || weapon.isEmpty()) {
            return ClanUnitSpawnCosmeticsUtil.MIN_COSMETIC_TIER;
        }
        return ClanUnitSpawnCosmeticsUtil.tierFromWeaponItemId(weapon.getItemId());
    }

    @Nonnull
    private static String shortId(@Nullable UUID id) {
        if (id == null) {
            return "null";
        }
        String text = id.toString();
        return text.length() <= 8 ? text : text.substring(0, 8);
    }

    private static void setProjectileId(LaunchPiercingProjectileInteraction interaction, Object value) {
        interaction.projectileId = (String) value;
    }

    @Nullable
    private static String getProjectileId(LaunchPiercingProjectileInteraction interaction) {
        return interaction.projectileId;
    }

    private static void setProjectileKind(LaunchPiercingProjectileInteraction interaction, Object value) {
        interaction.projectileKind = (String) value;
    }

    @Nonnull
    private static String getProjectileKind(LaunchPiercingProjectileInteraction interaction) {
        return interaction.projectileKind;
    }

    static {
        CODEC = ((BuilderCodec.Builder<LaunchPiercingProjectileInteraction>) BuilderCodec.builder(
                LaunchPiercingProjectileInteraction.class,
                LaunchPiercingProjectileInteraction::new,
                SimpleInstantInteraction.CODEC))
                .documentation("Launches a Contested Realms clan-unit projectile that ignores non-enemy unit hitboxes.")
                .append(new KeyedCodec<>("ProjectileId", Codec.STRING),
                        LaunchPiercingProjectileInteraction::setProjectileId,
                        LaunchPiercingProjectileInteraction::getProjectileId)
                .addValidator(Projectile.VALIDATOR_CACHE.getValidator().late())
                .add()
                .append(new KeyedCodec<>("ProjectileKind", Codec.STRING),
                        LaunchPiercingProjectileInteraction::setProjectileKind,
                        LaunchPiercingProjectileInteraction::getProjectileKind)
                .documentation("Arrow, MageBolt, or Gate.")
                .add()
                .build();
    }
}
