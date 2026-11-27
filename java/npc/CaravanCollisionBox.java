package npc;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Marks a collision follower (round 4 R7, D22): an invisible, invulnerable entity with one box and a
 * {@code HitboxCollision}, no AI, that rides along with a caravan so players bump into the wagon
 * (hard, turned with it) and feel the animal (soft). The caravan entity itself never collides.
 *
 * <p>Registered without a codec and spawned {@code NonSerialized}, so it is never saved; followers
 * are re-made near players ({@code CaravanCollisionSystems}). It carries none of our unit, caravan or
 * building components, so the unit selector, F target, entity directory, map markers, combat and
 * NPC targeting never see it, and {@code ProjectilePassthrough} lets vanilla projectiles fly on.
 *
 * <p>The owner is held by UUID: a travel-role swap re-adds the caravan entity with a new reference.
 */
public final class CaravanCollisionBox implements Component<EntityStore> {
    public static ComponentType<EntityStore, CaravanCollisionBox> COMPONENT_TYPE;

    /** Hard wagon parts collide with {@code RotatedCollision}; the soft animal pieces with vanilla {@code SoftCollision}. */
    public static final String HARD_CONFIG = "RotatedCollision";
    /**
     * Vanilla's player soft collision. Clients resolve it, so only client sessions tell what works:
     * a wide box standing on the ground pushed (session 1, ±0.95, "felt before touching"); body-sized
     * pieces floating at barrel height did not, neither with a custom ratio-1.0 asset (session 2) nor
     * with this config and the pieces shrunk by 1.25 (session 3). {@code SoftCollisionOffsetRatio}
     * scales the push, not the box's reach, so soft pieces are never made smaller than the body.
     */
    public static final String SOFT_CONFIG = "SoftCollision";
    /**
     * Blocks added to each side of a soft piece: about half a player's width, so the push starts as
     * the player's body meets the animal's. The realm's dev knob ({@code caravan colliders softpad=})
     * overrides it for client tuning.
     */
    public static final double SOFT_PAD = 0.3;
    /**
     * The seated driver's body in the rig frame, the same on every wagon (the fore-carriage never
     * grows): centred on the vanilla body's seated origin, shoulder wide, up to the bare head.
     * From {@code scripts/models/caravan_rig.py} at 64 units a block: {@code DRIVER_ORIGIN} z -34,
     * the leg space's x ±20, {@code SEAT}'s top at y 84 and the bare head's top at y 166. It
     * stands on the seat, where a player who climbs up stands: a soft box only pushes a player
     * whose feet are near its base (client session 4: a driver box from the ground gave no push on
     * the bench while the animal's pushed on the ground; session 3: boxes 0.84 up gave none there).
     */
    static final CaravanColliders.Part DRIVER = new CaravanColliders.Part("Driver", 0.0, 1.955, -0.53, 0.62, 1.29, 0.62);

    /**
     * One follower's box, in the caravan's entity frame (front at -Z): its centre {@code (x, z)}
     * before the caravan's yaw turns it, its bottom {@code minY} above the caravan's feet, and its
     * size. {@code shown} and {@code intangible} are the realm's dev toggles when it was made.
     */
    public record Spec(@Nonnull String name, boolean hard, double x, double z, double minY,
                       double width, double height, double depth, boolean shown, boolean intangible) {
        @Nonnull
        public String configId() {
            return hard ? HARD_CONFIG : SOFT_CONFIG;
        }
    }

    /**
     * The followers a caravan should have: one hard box per wagon part of its Capacity level, Open
     * while parked and Closed while moving, and the soft animal box of its Speed level as near-square
     * pieces (soft collision doesn't turn with the entity, and a square is right at any yaw), plus
     * one soft square round the seated driver, standing on the seat. The animal's
     * pieces stand on the ground and reach its back; all are {@code softPad} wider on each side.
     */
    @Nonnull
    public static List<Spec> specs(@Nonnull CaravanColliders table, int capacityLevel, boolean open, int speedLevel,
                                   boolean shown, boolean intangible, double softPad) {
        List<Spec> out = new ArrayList<>();
        for (CaravanColliders.Part part : table.wagon(capacityLevel, open)) {
            out.add(new Spec(part.name(), true, part.entityX(), part.entityZ(), part.minY(),
                    part.sx(), part.sy(), part.sz(), shown, intangible));
        }
        CaravanColliders.Part animal = table.animal(speedLevel);
        if (animal != null) {
            for (CaravanColliders.Part soft : List.of(animal, DRIVER)) {
                for (CaravanColliders.Piece piece : CaravanColliders.squares(soft)) {
                    double side = piece.side() + 2.0 * Math.max(0.0, softPad);
                    // The animal's pieces stand on the ground (its legs); the driver's on the seat.
                    double minY = soft == DRIVER ? piece.minY() : 0.0;
                    out.add(new Spec(piece.name(), false, piece.x(), piece.z(), minY,
                            side, piece.maxY() - minY, side, shown, intangible));
                }
            }
        }
        return out;
    }

    /** Null only on the registry's placeholder, which the follower system removes at once. */
    @Nullable
    private final UUID owner;
    @Nullable
    private final Spec spec;
    /** When the owner was first not found (0 while it is found). */
    public long ownerMissingSinceMs;

    /** Registry placeholder: owns nothing. */
    public CaravanCollisionBox() {
        this(null, null);
    }

    public CaravanCollisionBox(@Nullable UUID owner, @Nullable Spec spec) {
        this.owner = owner;
        this.spec = spec;
    }

    @Nonnull
    public static ComponentType<EntityStore, CaravanCollisionBox> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public UUID owner() {
        return owner;
    }

    @Nullable
    public Spec spec() {
        return spec;
    }

    @Nonnull
    @Override
    public Component<EntityStore> clone() {
        CaravanCollisionBox copy = new CaravanCollisionBox(owner, spec);
        copy.ownerMissingSinceMs = ownerMissingSinceMs;
        return copy;
    }
}
