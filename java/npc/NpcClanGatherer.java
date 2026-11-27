package npc;

import java.util.UUID;
import org.joml.Vector3d;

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
 * Marks a non-combat NPC clan gatherer: walks harvest rings and depletes resources with
 * player-looking tool animations. Not a {@link ClanUnit} — never joins sieges.
 */
public final class NpcClanGatherer implements Component<EntityStore> {

    public enum Job {
        IDLE,
        SEEKING,
        HARVESTING
    }

    @Nonnull
    public static final BuilderCodec<NpcClanGatherer> CODEC;

    public static ComponentType<EntityStore, NpcClanGatherer> COMPONENT_TYPE;

    @Nonnull
    private String ownerClanId = "";
    @Nonnull
    private String job = Job.IDLE.name();
    private int targetX;
    private int targetY;
    private int targetZ;
    private long harvestImpactAtMs;
    /** Remaining block health in [0,1] while HARVESTING (player BlockHealth scale). */
    private float remainingBlockHealth = 1.0f;
    /** Per-hit damage for the equipped tool against the current target (realm-unscaled). */
    private float harvestDamagePerHit;
    private double homeX;
    private double homeY;
    private double homeZ;
    private long jobAssignedAtMs;
    /** Clan ingredient id for the current resource node (crops/wood/metal). */
    @Nonnull
    private String focusResourceId = "";
    private int focusSeedX;
    private int focusSeedY;
    private int focusSeedZ;
    private boolean hasFocus;
    // Runtime-only entity refs must never survive world reloads.
    @Nullable
    private Ref<EntityStore> animalTarget;
    /** Runtime-only pacing for weaving in charged thrusts (not persisted). */
    private long lastThrustAtMs;
    // Runtime navigation: old saves fall back to the block target until the next assignment.
    private boolean returningHome;
    private long returnStartedAtMs;
    private int returnFailures;
    private long nextRecoveryAttemptMs;
    private int consecutiveSeekFailures;
    private String lastFailure = "";
    @Nullable private Vector3d failedStand;
    private boolean alternateStandTried;
    public boolean isReturningHome() { return returningHome; }
    public void finishReturningHome() {
        returningHome = false; returnStartedAtMs = 0; returnFailures = 0; consecutiveSeekFailures = 0; nextRecoveryAttemptMs = 0L;
    }
    public void beginReturningHome(long now) {
        clearJob(); clearFocus(); waterExit = null; climbingBank = false;
        // The failures that sent the worker home must not also bar finishing the return:
        // the at-home check requires fewer than three, and no seek failures accrue while idle.
        consecutiveSeekFailures = 0;
        returningHome = true; returnStartedAtMs = now; returnFailures = 0; nextRecoveryAttemptMs = 0L;
    }
    public boolean returnRecoveryDue(long now, boolean stalled, long timeoutMs) {
        if (returnStartedAtMs == 0L) returnStartedAtMs = now; // Legacy / restarted return.
        if (stalled) { returnFailures++; lastProgressAtMs = 0L; }
        boolean due = returnFailures >= 3 || now - returnStartedAtMs >= timeoutMs;
        if (!due || now < nextRecoveryAttemptMs) return false;
        nextRecoveryAttemptMs = now + 5_000L;
        return true;
    }
    public void noteSeekFailure(String reason) {
        lastFailure = reason; consecutiveSeekFailures++; failedStand = stand != null ? new Vector3d(stand) : null;
    }
    public int getConsecutiveSeekFailures() { return consecutiveSeekFailures; }
    public String getLastFailure() { return lastFailure; }
    public boolean acceptsStand(Vector3d candidate) { return failedStand == null || failedStand.distanceSquared(candidate) > 0.25; }
    public boolean hasTriedAlternateStand() { return alternateStandTried; }
    public void retryStand(Vector3d next, long now) {
        failedStand = stand != null ? new Vector3d(stand) : null;
        setStand(next); alternateStandTried = true; lastProgressAtMs = 0L; seekDeadlineMs = 0L; jobAssignedAtMs = now;
    }
    public void noteHarvestSuccess() { consecutiveSeekFailures = 0; failedStand = null; lastFailure = ""; }
    @Nullable private Vector3d stand;
    @Nullable private Vector3d waterExit;
    private long lastProgressAtMs;
    private double progressX, progressY, progressZ;
    /** Runtime-only: when the current walk to a block gives up (0 until the first seek tick). */
    private long seekDeadlineMs;

    public long getSeekDeadlineMs() { return seekDeadlineMs; }
    public void setSeekDeadlineMs(long deadlineMs) { seekDeadlineMs = deadlineMs; }

    public void setStand(@Nullable Vector3d next) { stand = next != null ? new Vector3d(next) : null; }
    @Nullable public Vector3d getStand() { return stand; }
    private boolean climbingBank;

    public void setWaterExit(@Nullable Vector3d next) {
        waterExit = next != null ? new Vector3d(next) : null; climbingBank = false;
    }
    /** The exit is the bank stand itself: the worker is hauling out of the water onto it. */
    public void setBankClimb(@Nonnull Vector3d bank) { waterExit = new Vector3d(bank); climbingBank = true; }
    public boolean isClimbingBank() { return climbingBank && waterExit != null; }
    @Nullable public Vector3d getWaterExit() { return waterExit; }
    // Runtime-only: leave our own walls through a gate before heading for the target. A direct
    // A* from inside floods the courtyard and runs out of nodes before it finds the gate.
    @Nullable private Vector3d gateExit;
    @Nullable private UUID gateExitNodeId;
    public void setGateExit(@Nonnull UUID nodeId, @Nonnull Vector3d exit) { gateExitNodeId = nodeId; gateExit = new Vector3d(exit); }
    public void clearGateExit() { gateExit = null; gateExitNodeId = null; }
    @Nullable public Vector3d getGateExit() { return gateExit; }
    @Nullable public UUID getGateExitNodeId() { return gateExitNodeId; }
    public boolean updateHome(double x, double y, double z) {
        if (Math.abs(homeX - x) < 0.01 && Math.abs(homeZ - z) < 0.01 && Math.abs(homeY - y) < 0.01) return false;
        homeX = x; homeY = y; homeZ = z;
        beginReturningHome(System.currentTimeMillis());
        return true;
    }
    /** Only actual movement resets the timer; hunting targets moving away do not. */
    public boolean stalled(double x, double y, double z, long now) {
        double dx = x - progressX, dy = y - progressY, dz = z - progressZ;
        if (lastProgressAtMs == 0 || dx * dx + dy * dy + dz * dz >= 1.0) {
            progressX = x; progressY = y; progressZ = z; lastProgressAtMs = now;
        }
        return now - lastProgressAtMs >= config.ContestedRealmsConfig.get().npcClanGathererStallMs();
    }

    public long getLastThrustAtMs() { return lastThrustAtMs; }

    public void setLastThrustAtMs(long ms) { this.lastThrustAtMs = ms; }

    @Nullable
    public Ref<EntityStore> getAnimalTarget() { return animalTarget; }

    public void assignAnimal(@Nonnull Ref<EntityStore> target, int x, int y, int z, long now) {
        assignSeek(x, y, z, config.ItemIds.INGREDIENT_MEAT, now);
        animalTarget = target;
    }

    public void updateTarget(int x, int y, int z) {
        targetX = x;
        targetY = y;
        targetZ = z;
    }

    public NpcClanGatherer() {
    }

    public NpcClanGatherer(@Nonnull UUID ownerClanId, double homeX, double homeY, double homeZ) {
        this.ownerClanId = ownerClanId.toString();
        this.homeX = homeX;
        this.homeY = homeY;
        this.homeZ = homeZ;
    }

    @Nonnull
    public static ComponentType<EntityStore, NpcClanGatherer> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public UUID getOwnerClanUuid() {
        if (ownerClanId == null || ownerClanId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(ownerClanId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public void setOwnerClanUuid(@Nonnull UUID clanId) {
        this.ownerClanId = clanId.toString();
    }

    @Nonnull
    public Job getJob() {
        try {
            return Job.valueOf(job);
        } catch (IllegalArgumentException ignored) {
            return Job.IDLE;
        }
    }

    public void setJob(@Nonnull Job next) {
        this.job = next.name();
    }

    public boolean isIdle() {
        return getJob() == Job.IDLE;
    }

    public int getTargetX() {
        return targetX;
    }

    public int getTargetY() {
        return targetY;
    }

    public int getTargetZ() {
        return targetZ;
    }

    public void assignSeek(int x, int y, int z, @Nonnull String resourceId, long nowMs) {
        animalTarget = null;
        this.targetX = x;
        this.targetY = y;
        this.targetZ = z;
        this.job = Job.SEEKING.name();
        this.jobAssignedAtMs = nowMs;
        this.lastProgressAtMs = 0L;
        this.seekDeadlineMs = 0L;
        this.stand = null;
        this.alternateStandTried = false;
        clearGateExit();
        this.harvestImpactAtMs = 0L;
        this.remainingBlockHealth = 1.0f;
        this.harvestDamagePerHit = 0.0f;
        if (!hasFocus || !focusResourceId.equals(resourceId)) {
            this.focusResourceId = resourceId;
            this.focusSeedX = x;
            this.focusSeedY = y;
            this.focusSeedZ = z;
            this.hasFocus = true;
        }
    }

    public void beginHarvesting(float damagePerHit, long firstImpactAtMs) {
        this.job = Job.HARVESTING.name();
        this.harvestDamagePerHit = Math.max(0.0f, damagePerHit);
        this.remainingBlockHealth = 1.0f;
        this.harvestImpactAtMs = firstImpactAtMs;
    }

    public void scheduleNextSwing(long impactAtMs) {
        this.harvestImpactAtMs = impactAtMs;
    }

    public void applyHarvestHit(float realmScaledDamage) {
        this.remainingBlockHealth -= Math.max(0.0f, realmScaledDamage);
    }

    public boolean isBlockDestroyed() {
        return remainingBlockHealth <= 0.0f || Math.abs(remainingBlockHealth) < 1.0e-4f;
    }

    public void clearJob() {
        stand = null;
        clearGateExit();
        lastProgressAtMs = 0L;
        seekDeadlineMs = 0L;
        animalTarget = null;
        this.job = Job.IDLE.name();
        this.harvestImpactAtMs = 0L;
        this.jobAssignedAtMs = 0L;
        this.remainingBlockHealth = 1.0f;
        this.harvestDamagePerHit = 0.0f;
    }

    public void clearFocus() {
        this.hasFocus = false;
        this.focusResourceId = "";
    }

    public boolean hasFocus() {
        return hasFocus && focusResourceId != null && !focusResourceId.isBlank();
    }

    @Nonnull
    public String getFocusResourceId() {
        return focusResourceId != null ? focusResourceId : "";
    }

    public int getFocusSeedX() {
        return focusSeedX;
    }

    public int getFocusSeedY() {
        return focusSeedY;
    }

    public int getFocusSeedZ() {
        return focusSeedZ;
    }

    public long getHarvestImpactAtMs() {
        return harvestImpactAtMs;
    }

    public float getRemainingBlockHealth() {
        return remainingBlockHealth;
    }

    public float getHarvestDamagePerHit() {
        return harvestDamagePerHit;
    }

    public long getJobAssignedAtMs() {
        return jobAssignedAtMs;
    }

    public double getHomeX() {
        return homeX;
    }

    public double getHomeY() {
        return homeY;
    }

    public double getHomeZ() {
        return homeZ;
    }

    public double targetCenterX() {
        return targetX + 0.5;
    }

    public double targetCenterY() {
        return targetY + 0.5;
    }

    public double targetCenterZ() {
        return targetZ + 0.5;
    }

    @Override
    public Component<EntityStore> clone() {
        NpcClanGatherer copy = new NpcClanGatherer();
        copy.ownerClanId = ownerClanId;
        copy.job = job;
        copy.targetX = targetX;
        copy.targetY = targetY;
        copy.targetZ = targetZ;
        copy.harvestImpactAtMs = harvestImpactAtMs;
        copy.remainingBlockHealth = remainingBlockHealth;
        copy.harvestDamagePerHit = harvestDamagePerHit;
        copy.homeX = homeX;
        copy.homeY = homeY;
        copy.homeZ = homeZ;
        copy.jobAssignedAtMs = jobAssignedAtMs;
        copy.focusResourceId = focusResourceId;
        copy.focusSeedX = focusSeedX;
        copy.focusSeedY = focusSeedY;
        copy.focusSeedZ = focusSeedZ;
        copy.hasFocus = hasFocus;
        copy.animalTarget = animalTarget;
        copy.lastThrustAtMs = lastThrustAtMs;
        copy.returningHome = returningHome;
        copy.returnStartedAtMs = returnStartedAtMs; copy.returnFailures = returnFailures;
        copy.nextRecoveryAttemptMs = nextRecoveryAttemptMs;
        copy.consecutiveSeekFailures = consecutiveSeekFailures; copy.lastFailure = lastFailure;
        copy.failedStand = failedStand != null ? new Vector3d(failedStand) : null;
        copy.alternateStandTried = alternateStandTried;
        copy.stand = stand != null ? new Vector3d(stand) : null;
        copy.waterExit = waterExit != null ? new Vector3d(waterExit) : null;
        copy.climbingBank = climbingBank;
        copy.gateExit = gateExit != null ? new Vector3d(gateExit) : null;
        copy.gateExitNodeId = gateExitNodeId;
        copy.lastProgressAtMs = lastProgressAtMs;
        copy.seekDeadlineMs = seekDeadlineMs;
        copy.progressX = progressX; copy.progressY = progressY; copy.progressZ = progressZ;
        return copy;
    }

    static {
        CODEC = ((BuilderCodec.Builder<NpcClanGatherer>) BuilderCodec.builder(
                        NpcClanGatherer.class, NpcClanGatherer::new))
                .append(new KeyedCodec<>("OwnerClanId", Codec.STRING),
                        (c, v) -> c.ownerClanId = v != null ? v : "",
                        c -> c.ownerClanId)
                .add()
                .append(new KeyedCodec<>("ReturningHome", Codec.BOOLEAN),
                        (c, v) -> c.returningHome = Boolean.TRUE.equals(v), c -> c.returningHome)
                .add()
                .append(new KeyedCodec<>("Job", Codec.STRING),
                        (c, v) -> c.job = v != null ? v : Job.IDLE.name(),
                        c -> c.job)
                .add()
                .append(new KeyedCodec<>("TargetX", Codec.INTEGER),
                        (c, v) -> c.targetX = v,
                        c -> c.targetX)
                .add()
                .append(new KeyedCodec<>("TargetY", Codec.INTEGER),
                        (c, v) -> c.targetY = v,
                        c -> c.targetY)
                .add()
                .append(new KeyedCodec<>("TargetZ", Codec.INTEGER),
                        (c, v) -> c.targetZ = v,
                        c -> c.targetZ)
                .add()
                .append(new KeyedCodec<>("HarvestImpactAtMs", Codec.LONG),
                        (c, v) -> c.harvestImpactAtMs = v,
                        c -> c.harvestImpactAtMs)
                .add()
                .append(new KeyedCodec<>("RemainingBlockHealth", Codec.FLOAT),
                        (c, v) -> c.remainingBlockHealth = v,
                        c -> c.remainingBlockHealth)
                .add()
                .append(new KeyedCodec<>("HarvestDamagePerHit", Codec.FLOAT),
                        (c, v) -> c.harvestDamagePerHit = v,
                        c -> c.harvestDamagePerHit)
                .add()
                .append(new KeyedCodec<>("HomeX", Codec.DOUBLE),
                        (c, v) -> c.homeX = v,
                        c -> c.homeX)
                .add()
                .append(new KeyedCodec<>("HomeY", Codec.DOUBLE),
                        (c, v) -> c.homeY = v,
                        c -> c.homeY)
                .add()
                .append(new KeyedCodec<>("HomeZ", Codec.DOUBLE),
                        (c, v) -> c.homeZ = v,
                        c -> c.homeZ)
                .add()
                .append(new KeyedCodec<>("JobAssignedAtMs", Codec.LONG),
                        (c, v) -> c.jobAssignedAtMs = v,
                        c -> c.jobAssignedAtMs)
                .add()
                .append(new KeyedCodec<>("FocusResourceId", Codec.STRING),
                        (c, v) -> c.focusResourceId = v != null ? v : "",
                        c -> c.focusResourceId)
                .add()
                .append(new KeyedCodec<>("FocusSeedX", Codec.INTEGER),
                        (c, v) -> c.focusSeedX = v,
                        c -> c.focusSeedX)
                .add()
                .append(new KeyedCodec<>("FocusSeedY", Codec.INTEGER),
                        (c, v) -> c.focusSeedY = v,
                        c -> c.focusSeedY)
                .add()
                .append(new KeyedCodec<>("FocusSeedZ", Codec.INTEGER),
                        (c, v) -> c.focusSeedZ = v,
                        c -> c.focusSeedZ)
                .add()
                .append(new KeyedCodec<>("HasFocus", Codec.BOOLEAN),
                        (c, v) -> c.hasFocus = v,
                        c -> c.hasFocus)
                .add()
                .build();
    }
}
