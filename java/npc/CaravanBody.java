package npc;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import com.hypixel.hytale.math.shape.Box;
import com.hypixel.hytale.server.core.asset.type.model.config.DetailBox;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;

/**
 * The boxes a caravan's live model carries (round 4 R5, D21), built from {@link CaravanColliders}:
 *
 * <ul>
 *   <li><b>Main box: the Capacity level's cull box.</b> Square round the origin, {@code halfWidth}
 *       out and {@code height} tall, never rotated. Clients cull on the main box alone, so it holds
 *       the whole caravan at any yaw and nothing blinks out at the edge of view. It is not solid
 *       (the caravan entity never carries {@code HitboxCollision}, D22), and the walk controller
 *       still moves and plans with {@link #NAV_BOX} ({@code MotionControllerCRUnitWalk}).</li>
 *   <li><b>Detail boxes along the real shape</b>: the Capacity level's wagon boxes, Closed or Open
 *       to match the wagon shown, plus the Speed level's animal box. When an entity has detail
 *       boxes the engine's projectile sweeps use them instead of the main box, so arrows hit the
 *       wagon and not the big invisible box. The engine turns a detail box's offset with the yaw
 *       but not the box itself (box sweeps), so each part goes on as near-square pieces
 *       ({@link CaravanColliders#squares}), which are right at any yaw.</li>
 * </ul>
 *
 * <p>Only clients see the cull box: the server {@code BoundingBox} keeps {@link #NAV_BOX} as its main
 * box ({@code CaravanServerBox}), so every server use of the caravan's box behaves as with the small
 * box, and carries the detail boxes for projectiles.
 *
 * <p>Shapes are built once per (Capacity, open, Speed) and shared, so "already shows it" is an
 * identity check on the detail map. The engine copies only the main box onto the server
 * {@code BoundingBox} when a model changes; whoever puts a decorated model also sets the server's
 * detail boxes ({@code CaravanAppearanceSystem} keeps them in step every tick).
 */
public final class CaravanBody {
    /**
     * The caravan's own box: every {@code CaravanL<n>} model asset's {@code HitBox} (0.6 square,
     * 1.2 tall, between the animal's rump and the bench). The walk controller navigates with it,
     * and server checks that once read the caravan's box (building occupancy, gate fit) use it.
     */
    public static final Box NAV_BOX = new Box(-0.3, 0.0, -0.3, 0.3, 1.2, 0.3);
    /** Detail-box key of the animal's pieces; the wagon's are keyed by part name. */
    public static final String ANIMAL_DETAIL = "Animal";

    private static final Map<Integer, Shape> SHAPES = new ConcurrentHashMap<>();

    /** The boxes for one (Capacity level, wagon open, Speed level). */
    public record Shape(int capacityLevel, boolean open, int speedLevel,
                        @Nonnull Box cull, @Nonnull Map<String, DetailBox[]> detail) {
    }

    private CaravanBody() {
    }

    /** The shared shape for a Capacity level, a parked (open) or moving (closed) wagon, and a Speed level. */
    @Nonnull
    public static Shape shape(int capacityLevel, boolean open, int speedLevel) {
        int capacity = CaravanLook.clampLevel(capacityLevel);
        int speed = CaravanLook.clampLevel(speedLevel);
        return SHAPES.computeIfAbsent(capacity * 100 + (open ? 10 : 0) + speed,
                ignored -> build(CaravanColliders.get(), capacity, open, speed));
    }

    @Nonnull
    static Shape build(@Nonnull CaravanColliders table, int capacity, boolean open, int speed) {
        CaravanColliders.Cull cull = table.cull(capacity);
        Box box = new Box(-cull.halfWidth(), 0.0, -cull.halfWidth(), cull.halfWidth(), cull.height(), cull.halfWidth());
        Map<String, DetailBox[]> detail = new LinkedHashMap<>();
        for (CaravanColliders.Part part : table.wagon(capacity, open)) {
            detail.merge(part.name(), detailBoxes(part), CaravanBody::concat);
        }
        CaravanColliders.Part animal = table.animal(speed);
        if (animal != null) {
            detail.put(ANIMAL_DETAIL, detailBoxes(animal));
        }
        return new Shape(capacity, open, speed, box, Collections.unmodifiableMap(detail));
    }

    @Nonnull
    private static DetailBox[] detailBoxes(@Nonnull CaravanColliders.Part part) {
        var pieces = CaravanColliders.squares(part);
        DetailBox[] out = new DetailBox[pieces.size()];
        for (int i = 0; i < out.length; i++) {
            CaravanColliders.Piece piece = pieces.get(i);
            double half = piece.side() / 2.0;
            out[i] = new DetailBox(new Vector3d(piece.x(), 0.0, piece.z()),
                    new Box(-half, piece.minY(), -half, half, piece.maxY(), half));
        }
        return out;
    }

    @Nonnull
    private static DetailBox[] concat(@Nonnull DetailBox[] a, @Nonnull DetailBox[] b) {
        DetailBox[] out = new DetailBox[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** True when {@code live} already carries exactly this shape's main and detail boxes. */
    public static boolean shows(@Nonnull Model live, @Nonnull Shape shape) {
        return live.getDetailBoxes() == shape.detail() && live.getBoundingBox() != null
                && sameBox(live.getBoundingBox(), shape.cull());
    }

    /** {@code live} with this shape's main and detail boxes (itself when it already shows them); all else kept. */
    @Nonnull
    public static Model decorate(@Nonnull Model live, @Nonnull Shape shape) {
        if (shows(live, shape)) {
            return live;
        }
        return withBoxes(live, shape.cull(), shape.detail());
    }

    /**
     * {@code next} with {@code previous}'s main and detail boxes, for model rebuilds from an asset
     * (which bring the asset's small box back) on a caravan that is already decorated.
     */
    @Nonnull
    public static Model keepBoxes(@Nonnull Model previous, @Nonnull Model next) {
        if (previous.getBoundingBox() == null || previous.getDetailBoxes() == null
                || previous.getDetailBoxes().isEmpty()) {
            return next;
        }
        return withBoxes(next, previous.getBoundingBox(), previous.getDetailBoxes());
    }

    @Nonnull
    private static Model withBoxes(@Nonnull Model source, @Nonnull Box box, @Nullable Map<String, DetailBox[]> detail) {
        return new Model(source.getModelAssetId(), source.getScale(), source.getRandomAttachmentIds(),
                source.getConditionalAttachmentIds(), source.getAttachments(), box, source.getModel(),
                source.getTexture(), source.getGradientSet(), source.getGradientId(), source.getEyeHeight(),
                source.getCrouchOffset(), source.getSittingOffset(), source.getSleepingOffset(),
                source.getAnimationSetMap(), source.getCamera(), source.getLight(), source.getParticles(),
                source.getTrails(), source.getBlockCollisionEffects(), source.getPhysicsValues(), detail, source.getPhobia(),
                source.getPhobiaModelAssetId());
    }

    /**
     * The box server checks should use for an entity's body: {@link #NAV_BOX} for a caravan (its
     * live box is the cull box, which only clients draw and cull by), else {@code live}.
     */
    @Nullable
    public static Box solidBox(@Nullable CaravanCargo cargo, @Nullable Box live) {
        return cargo != null ? NAV_BOX : live;
    }

    /** The Capacity level and state of the wagon a caravan model shows ({@code Wagon} id {@code L<n>Open|Closed}), or null. */
    @Nullable
    public static WagonShown wagonShown(@Nullable Model live) {
        Map<String, String> ids = live != null ? live.getRandomAttachmentIds() : null;
        String id = ids != null ? ids.get(CaravanLook.WAGON_SET) : null;
        if (id == null || id.length() < 2 || id.charAt(0) != 'L' || !Character.isDigit(id.charAt(1))) {
            return null;
        }
        return new WagonShown(CaravanLook.clampLevel(id.charAt(1) - '0'), id.endsWith("Open"));
    }

    /** What {@link #wagonShown} reads off a live model. */
    public record WagonShown(int capacityLevel, boolean open) {
    }

    public static boolean sameBox(@Nonnull Box a, @Nonnull Box b) {
        return Math.abs(a.min.x - b.min.x) < 1e-6 && Math.abs(a.min.y - b.min.y) < 1e-6
                && Math.abs(a.min.z - b.min.z) < 1e-6 && Math.abs(a.max.x - b.max.x) < 1e-6
                && Math.abs(a.max.y - b.max.y) < 1e-6 && Math.abs(a.max.z - b.max.z) < 1e-6;
    }

    @Nonnull
    public static String describe(@Nullable Box box) {
        if (box == null) {
            return "none";
        }
        return String.format(Locale.ROOT, "x %.2f..%.2f y %.2f..%.2f z %.2f..%.2f",
                box.min.x, box.max.x, box.min.y, box.max.y, box.min.z, box.max.z);
    }
}
