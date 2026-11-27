package npc;

import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.codecs.array.ArrayCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.math.vector.Vector3dUtil;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

public final class UnitTravelOrder implements Component<EntityStore> {
    public enum Action {
        MOVE,
        ATTACK,
        /** Walk to the source node footprint border before cross-map travel. */
        EXIT_NODE,
        /** After reaching a friendly destination border, walk in RealTime toward hub-front arrival. */
        ENTER_NODE,
        /**
         * Victory banner walk. Source = conquered node, target = home/source node, position = banner.
         * Early arrivals keep this order and stand still until every living waiter is at the hub
         * (or {@code bannerClaimWaitTimeoutMs}). Then outpost claimers idle at the hub; stronghold
         * claimers promote into {@code EXIT_NODE}/{@code MOVE}/{@code ENTER_NODE}.
         */
        CLAIM_BANNER,
        /**
         * Siege approach: path toward a live objective (enemy gate, then a defender) set by
         * {@code SiegeCombatSystem}. Never "arrives" and is never auto-dropped; the siege system
         * removes it once the unit is in engage range so the native combat AI takes over.
         */
        SIEGE_SEEK,
        /**
         * Holding at gate-batter standoff: no sovereign seek (see {@link npc.SensorCROrderTarget}),
         * but the order must remain so idle-anchor logic does not teleport the unit home.
         */
        GATE_BATTER,
        /**
         * Intra-settlement point order from the Manage Mode Unit Selector: walk to a
         * player-picked block inside the same settlement. It never leaves the settlement, and
         * the destination is static. Arrives on horizontal proximity
         * (see {@code UnitTravelArrivalSystem}) and never participates in exit/enter promotion.
         */
        GOTO,
        /**
         * Field-party journey leg: walk to this member's formation slot at an arbitrary world
         * destination (carried on {@code targetPosition}; no target node). Arrives on
         * horizontal proximity like {@link #GOTO}, then the member holds position on its idle
         * anchor. When the destination sits inside an own-clan settlement the unit promotes to
         * {@link #ENTER_NODE} at the border instead.
         */
        FIELD_MOVE,
        /**
         * Field-party pursuit leg: the party ticker retargets {@code targetPosition} at the
         * quarry's live position each pass. Never radius-arrives â€” the pursuit ends on contact,
         * siege conversion, cancel, or crop insufficiency (see {@code PartyService}).
         */
        PURSUIT
    }

    @Nonnull
    public static final BuilderCodec<UnitTravelOrder> CODEC;

    public static ComponentType<EntityStore, UnitTravelOrder> COMPONENT_TYPE;

    @Nonnull
    private String sourceNodeId = "";
    @Nonnull
    private String targetNodeId = "";
    @Nonnull
    private String action = Action.MOVE.name();
    @Nonnull
    private Vector3d targetPosition = new Vector3d();
    private double arrivalRadius = 10.0;
    private long issuedAtMs;
    private int travelSlotIndex;
    @Nonnull
    private String marchGroupId = "";
    /** Field party this order belongs to ("" for legacy settlement orders). */
    @Nonnull
    private String partyId = "";
    @Nonnull
    private Vector3d squadSeekPosition = new Vector3d();
    private boolean squadSeekSet;
    /**
     * Blocks left to walk along the shared map's route, as the order sensor last measured it; NaN
     * when the walker follows no route. Runtime only: not saved, not copied.
     */
    private double routeLeft = Double.NaN;
    private long routeLeftAtMs;
    /** See {@link #setHeldShort}. */
    private long heldShortAtMs = Long.MIN_VALUE / 2;
    /** See {@link #setStopPoint}. */
    private final Vector3d stopPoint = new Vector3d();
    private long stopPointAtMs = Long.MIN_VALUE / 2, stopPointStillSinceMs;
    /**
     * Sticky release from the march blob. Set by the siege director when a ranged attacker is
     * inside its horizontal weapon cap of a living defender: from then on the unit walks its own
     * objective (firing-lane stand or huddle target) instead of the squad waypoint, even while
     * no shot is yet valid.
     */
    private boolean blobReleased;
    /** Hides the Unit Selector destination beam for this order (e.g. automatic barracks walk-outs). */
    private boolean beamSuppressed;
    /**
     * ATTACK: the target is a point on a stair or fighting walk up to a defender on a wall or tower,
     * walked straight like a wall guard's (the walking map is flat). Not saved: the siege director
     * sets it again on its next pass.
     */
    private transient boolean climbing;
    /**
     * GOTO, or a FIELD_MOVE with no party: further points walked in turn after reaching
     * {@link #targetPosition}.
     */
    @Nonnull
    private Vector3d[] nextLegs = new Vector3d[0];
    /** GOTO only: the body yaw the unit settles to (and keeps at its post) on final arrival. */
    private float arrivalYaw;
    private boolean arrivalYawSet;

    public UnitTravelOrder() {
    }

    public UnitTravelOrder(@Nullable UUID sourceNodeId,
                           @Nullable UUID targetNodeId,
                           @Nonnull Action action,
                           @Nonnull Vector3d targetPosition,
                           double arrivalRadius) {
        this(sourceNodeId, targetNodeId, action, targetPosition, arrivalRadius, 0);
    }

    public UnitTravelOrder(@Nullable UUID sourceNodeId,
                           @Nullable UUID targetNodeId,
                           @Nonnull Action action,
                           @Nonnull Vector3d targetPosition,
                           double arrivalRadius,
                           int travelSlotIndex) {
        this.sourceNodeId = sourceNodeId != null ? sourceNodeId.toString() : "";
        this.targetNodeId = targetNodeId != null ? targetNodeId.toString() : "";
        this.action = action.name();
        this.targetPosition = new Vector3d(targetPosition);
        this.arrivalRadius = Math.max(0.0, arrivalRadius);
        this.travelSlotIndex = Math.max(0, travelSlotIndex);
        this.issuedAtMs = System.currentTimeMillis();
    }

    @Nonnull
    public static ComponentType<EntityStore, UnitTravelOrder> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public UUID getSourceNodeUuid() {
        return parseUuid(sourceNodeId);
    }

    @Nullable
    public UUID getTargetNodeUuid() {
        return parseUuid(targetNodeId);
    }

    @Nonnull
    public String getSourceNodeId() {
        return sourceNodeId;
    }

    @Nonnull
    public String getTargetNodeId() {
        return targetNodeId;
    }

    @Nonnull
    public Action getAction() {
        try {
            return Action.valueOf(action);
        } catch (IllegalArgumentException ignored) {
            return Action.MOVE;
        }
    }

    /** True for orders persisted by the removed player-follow feature. */
    public boolean isLegacyFollowOrder() {
        return "FOLLOW".equals(action);
    }

    @Nonnull
    public String getActionName() {
        return action;
    }

    @Nonnull
    public Vector3d getTargetPosition() {
        return targetPosition;
    }

    public double getArrivalRadius() {
        return arrivalRadius;
    }

    /** Horizontal (XZ) test against {@link #getTargetPosition()} using {@link #getArrivalRadius()}. */
    public boolean isWithinArrivalRadius(@Nonnull Vector3d current) {
        double dx = current.x - targetPosition.x;
        double dz = current.z - targetPosition.z;
        double radius = Math.max(0.0, arrivalRadius);
        return (dx * dx) + (dz * dz) <= radius * radius;
    }

    /** How long a measured route length stays good without being measured again. */
    private static final long ROUTE_LEFT_FRESH_MS = 1_500L;

    /** The order sensor's measure of the walk left along the map's route; NaN for none. */
    public void setRouteLeft(double blocks, long nowMs) {
        this.routeLeft = blocks;
        this.routeLeftAtMs = nowMs;
    }

    /**
     * Blocks left along the map's route, or NaN when the walker follows none (or the measure is
     * stale). A walk round a lake or to a bridge gets no nearer its goal in a straight line; it
     * does get shorter.
     */
    public double routeLeft(long nowMs) {
        return nowMs - routeLeftAtMs <= ROUTE_LEFT_FRESH_MS ? routeLeft : Double.NaN;
    }

    /**
     * The order sensor's word that this walker stands where the map's walk ends short of its
     * target: nothing walks any nearer (the target is in a lake, down a riverbed, behind a cliff).
     * Runtime only: not saved, not copied.
     */
    public void setHeldShort(boolean held, long nowMs) {
        heldShortAtMs = held ? nowMs : Long.MIN_VALUE / 2;
    }

    /** Whether the sensor said so within the last moment ({@link #setHeldShort}). */
    public boolean isHeldShort(long nowMs) {
        return nowMs - heldShortAtMs <= ROUTE_LEFT_FRESH_MS;
    }

    /** A stop point further than this from where it last stood has moved. */
    private static final double STOP_POINT_MOVED_BLOCKS = 0.5;
    /** A stop point not set for this long is no longer the one being walked to. */
    private static final long STOP_POINT_FRESH_MS = 1_000L;

    /**
     * The point the order sensor is sending this walker to now, when it is one to stop at: the
     * target, its place in the squad, or the end of a route that cannot reach the target. Not a
     * point on the way, which is walked past. Runtime only: not saved, not copied.
     */
    public void setStopPoint(@Nonnull Vector3d point, long nowMs) {
        double dx = point.x - stopPoint.x;
        double dz = point.z - stopPoint.z;
        if (nowMs - stopPointAtMs > STOP_POINT_FRESH_MS
                || (dx * dx) + (dz * dz) > STOP_POINT_MOVED_BLOCKS * STOP_POINT_MOVED_BLOCKS) {
            stopPoint.set(point);
            stopPointStillSinceMs = nowMs;
        }
        stopPointAtMs = nowMs;
    }

    /** The walker is heading for a point on its way, not one to stop at. */
    public void clearStopPoint() {
        stopPointAtMs = Long.MIN_VALUE / 2;
    }

    /**
     * The point this walker is to stop at, once it has stood still for {@code stillMs}; null while
     * it moves (a place beside a walking leader), while the walker heads for a point on its way, or
     * when no sensor has set one lately.
     */
    @Nullable
    public Vector3d stopPointAtRest(long nowMs, long stillMs) {
        return nowMs - stopPointAtMs <= STOP_POINT_FRESH_MS && nowMs - stopPointStillSinceMs >= stillMs
                ? stopPoint : null;
    }

    public long getIssuedAtMs() {
        return issuedAtMs;
    }

    /**
     * Starts this order's clock again as if it had just been issued, once its walker has been lifted
     * on along its way after a failed leg: the route follower and the stall watches keyed to the
     * issue time start afresh from where it was put down.
     */
    public void restartClock(long nowMs) {
        this.issuedAtMs = nowMs;
    }

    public int getTravelSlotIndex() {
        return travelSlotIndex;
    }

    @Nonnull
    public String getMarchGroupId() {
        return marchGroupId;
    }

    @Nullable
    public UUID getMarchGroupUuid() {
        return parseUuid(marchGroupId);
    }

    /** Field party owning this order, or null for legacy settlement orders. */
    @Nullable
    public UUID getPartyUuid() {
        return parseUuid(partyId);
    }

    @Nonnull
    public Vector3d getSquadSeekPosition() {
        return squadSeekPosition;
    }

    public boolean isSquadSeekSet() {
        return squadSeekSet;
    }

    public boolean isBlobReleased() {
        return blobReleased;
    }

    public boolean isBeamSuppressed() {
        return beamSuppressed;
    }

    /** Marks this order as released from march blob ownership (see {@link #blobReleased}). */
    @Nonnull
    public UnitTravelOrder withBlobReleased(boolean released) {
        this.blobReleased = released;
        return this;
    }

    /** GOTO (or party-less FIELD_MOVE): walk these points in order after the target, arriving at the last one. */
    @Nonnull
    public UnitTravelOrder withNextLegs(@Nonnull java.util.List<Vector3d> legs) {
        this.nextLegs = legs.stream().map(Vector3d::new).toArray(Vector3d[]::new);
        return this;
    }

    /** GOTO: face this body yaw once the last leg is reached. */
    @Nonnull
    public UnitTravelOrder withArrivalYaw(float yaw) {
        this.arrivalYaw = yaw;
        this.arrivalYawSet = true;
        return this;
    }

    @Nonnull
    public java.util.List<Vector3d> getNextLegs() {
        return java.util.Arrays.stream(nextLegs).map(Vector3d::new).toList();
    }

    @Nullable
    public Float getArrivalYaw() {
        return arrivalYawSet ? arrivalYaw : null;
    }

    /**
     * The same order retargeted at the next leg, issued now (fresh stuck tracking), or null when
     * the target was the last leg.
     */
    @Nullable
    public UnitTravelOrder nextLeg() {
        if (nextLegs.length == 0) return null;
        UnitTravelOrder next = (UnitTravelOrder) clone();
        next.targetPosition = new Vector3d(nextLegs[0]);
        next.nextLegs = java.util.Arrays.copyOfRange(nextLegs, 1, nextLegs.length);
        next.issuedAtMs = System.currentTimeMillis();
        return next;
    }

    /** See {@link #climbing}. */
    @Nonnull
    public UnitTravelOrder withClimbing(boolean climbing) {
        this.climbing = climbing;
        return this;
    }

    public boolean isClimbing() {
        return climbing;
    }

    @Nonnull
    public UnitTravelOrder withBeamSuppressed(boolean suppressed) {
        this.beamSuppressed = suppressed;
        return this;
    }

    @Nonnull
    public UnitTravelOrder withMarchGroup(@Nullable UUID groupId) {
        this.marchGroupId = groupId != null ? groupId.toString() : "";
        return this;
    }

    /** Associates this order with a field party (also seeds the march group for blob cohesion). */
    @Nonnull
    public UnitTravelOrder withParty(@Nullable UUID partyId) {
        this.partyId = partyId != null ? partyId.toString() : "";
        if (partyId != null && marchGroupId.isBlank()) {
            this.marchGroupId = partyId.toString();
        }
        return this;
    }

    @Nonnull
    public UnitTravelOrder withSquadSeek(@Nonnull Vector3d seek) {
        this.squadSeekPosition = new Vector3d(seek);
        this.squadSeekSet = true;
        return this;
    }

    /** Drops a stale blob seek so the next march tick re-issues from scratch. */
    @Nonnull
    public UnitTravelOrder clearSquadSeek() {
        this.squadSeekSet = false;
        return this;
    }

    /**
     * Seek point for field travel: squad blob when {@link #isSquadSeekSet()} and not
     * {@link #isBlobReleased()}, else the true dest. Gate battering and engaged units never use
     * the blob â€” the siege director owns them. Far {@code SIEGE_SEEK} blobs with the march for
     * cohesion around wall corners; close {@code SIEGE_SEEK} is released by the squad system
     * (blob cleared) so the director's per-slot spread owns the final fan-out.
     */
    @Nonnull
    public Vector3d seekTarget() {
        Action travelAction = getAction();
        // A climber goes up the stair one waypoint at a time, single file: its place in the squad
        // stood it beside the stair, off every waypoint, under the archers.
        if (usesSquadSeek(travelAction) && squadSeekSet && !blobReleased && !climbing) {
            return squadSeekPosition;
        }
        return targetPosition;
    }

    public static boolean usesSquadSeek(@Nonnull Action travelAction) {
        return travelAction == Action.MOVE
                || travelAction == Action.ATTACK
                || travelAction == Action.EXIT_NODE
                || travelAction == Action.SIEGE_SEEK
                || travelAction == Action.FIELD_MOVE
                || travelAction == Action.PURSUIT;
    }

    /** True for the intra-settlement Unit Selector point order (never leaves its settlement). */
    public static boolean isGoto(@Nullable UnitTravelOrder order) {
        return order != null && order.getAction() == Action.GOTO;
    }

    @Override
    public Component<EntityStore> clone() {
        UnitTravelOrder copy = new UnitTravelOrder();
        copy.sourceNodeId = sourceNodeId;
        copy.targetNodeId = targetNodeId;
        copy.action = action;
        copy.targetPosition = new Vector3d(targetPosition);
        copy.arrivalRadius = arrivalRadius;
        copy.issuedAtMs = issuedAtMs;
        copy.travelSlotIndex = travelSlotIndex;
        copy.marchGroupId = marchGroupId;
        copy.partyId = partyId;
        copy.squadSeekPosition = new Vector3d(squadSeekPosition);
        copy.squadSeekSet = squadSeekSet;
        copy.blobReleased = blobReleased;
        copy.beamSuppressed = beamSuppressed;
        copy.climbing = climbing;
        copy.nextLegs = java.util.Arrays.stream(nextLegs).map(Vector3d::new).toArray(Vector3d[]::new);
        copy.arrivalYaw = arrivalYaw;
        copy.arrivalYawSet = arrivalYawSet;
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
        CODEC = BuilderCodec.builder(UnitTravelOrder.class, UnitTravelOrder::new)
                .append(new KeyedCodec<>("SourceNodeId", Codec.STRING),
                        (UnitTravelOrder component, String value) -> component.sourceNodeId = value,
                        UnitTravelOrder::getSourceNodeId)
                .add()
                .append(new KeyedCodec<>("TargetNodeId", Codec.STRING),
                        (UnitTravelOrder component, String value) -> component.targetNodeId = value,
                        UnitTravelOrder::getTargetNodeId)
                .add()
                .append(new KeyedCodec<>("Action", Codec.STRING),
                        (UnitTravelOrder component, String value) -> component.action = value,
                        UnitTravelOrder::getActionName)
                .add()
                .append(new KeyedCodec<>("TargetPosition", Vector3dUtil.CODEC),
                        (UnitTravelOrder component, Vector3d value) -> component.targetPosition = new Vector3d(value),
                        UnitTravelOrder::getTargetPosition)
                .add()
                .append(new KeyedCodec<>("ArrivalRadius", Codec.DOUBLE),
                        (UnitTravelOrder component, Double value) -> component.arrivalRadius = value,
                        UnitTravelOrder::getArrivalRadius)
                .add()
                .append(new KeyedCodec<>("IssuedAtMs", Codec.LONG),
                        (UnitTravelOrder component, Long value) -> component.issuedAtMs = value,
                        UnitTravelOrder::getIssuedAtMs)
                .add()
                .append(new KeyedCodec<>("TravelSlotIndex", Codec.INTEGER),
                        (UnitTravelOrder component, Integer value) -> component.travelSlotIndex = value,
                        (UnitTravelOrder component) -> component.travelSlotIndex)
                .add()
                .append(new KeyedCodec<>("MarchGroupId", Codec.STRING),
                        (UnitTravelOrder component, String value) -> component.marchGroupId = value,
                        UnitTravelOrder::getMarchGroupId)
                .add()
                .append(new KeyedCodec<>("PartyId", Codec.STRING),
                        (UnitTravelOrder component, String value) -> component.partyId = value != null ? value : "",
                        (UnitTravelOrder component) -> component.partyId)
                .add()
                .append(new KeyedCodec<>("SquadSeekPosition", Vector3dUtil.CODEC),
                        (UnitTravelOrder component, Vector3d value) -> component.squadSeekPosition = new Vector3d(value),
                        UnitTravelOrder::getSquadSeekPosition)
                .add()
                .append(new KeyedCodec<>("SquadSeekSet", Codec.BOOLEAN),
                        (UnitTravelOrder component, Boolean value) -> component.squadSeekSet = value,
                        UnitTravelOrder::isSquadSeekSet)
                .add()
                .append(new KeyedCodec<>("BlobReleased", Codec.BOOLEAN),
                        (UnitTravelOrder component, Boolean value) -> component.blobReleased = value,
                        UnitTravelOrder::isBlobReleased)
                .add()
                .append(new KeyedCodec<>("BeamSuppressed", Codec.BOOLEAN),
                        (UnitTravelOrder component, Boolean value) -> component.beamSuppressed = value,
                        UnitTravelOrder::isBeamSuppressed)
                .add()
                .append(new KeyedCodec<>("NextLegs", new ArrayCodec<>(Vector3dUtil.CODEC, Vector3d[]::new)),
                        (UnitTravelOrder component, Vector3d[] value) -> component.nextLegs = value != null ? value : new Vector3d[0],
                        (UnitTravelOrder component) -> component.nextLegs)
                .add()
                .append(new KeyedCodec<>("ArrivalYawSet", Codec.BOOLEAN),
                        (UnitTravelOrder component, Boolean value) -> component.arrivalYawSet = value,
                        (UnitTravelOrder component) -> component.arrivalYawSet)
                .add()
                .append(new KeyedCodec<>("ArrivalYaw", Codec.FLOAT),
                        (UnitTravelOrder component, Float value) -> component.arrivalYaw = value,
                        (UnitTravelOrder component) -> component.arrivalYaw)
                .add()
                .build();
    }
}
