package npc;

import javax.annotation.Nonnull;

/**
 * Pure flight rules for resource drops flying to a settlement banner: a kinematic arc in the
 * Squire-throw style (see {@link SquireSupportMath}), flown by a ticking system that detaches
 * vanilla item physics, so blocks on the path never stop the item. Travel along the arc eases
 * in: the drop leaves slowly enough to read what it is, then accelerates into the banner, over
 * the same total flight time a straight-paced flight would take.
 */
public final class ResourceDeliveryMath {

    /** Metres above the node anchor the item aims for: mid-pole of the banner prefab (dy 0..5). */
    public static final double BANNER_TARGET_Y_OFFSET = 2.5;
    /** Horizontal travel speed the flight time is paced at; long harvest-radius flights stay readable. */
    public static final double FLIGHT_SPEED = 22.0;
    public static final double MIN_FLIGHT_SECONDS = 0.7;
    public static final double MAX_FLIGHT_SECONDS = 5.0;
    /**
     * Throw gravity for delivery arcs. Well under vanilla item gravity so a multi-second flight
     * arcs a readable height above the straight line instead of lobbing into the sky.
     */
    public static final double GRAVITY = 8.0;
    /**
     * Ease-in weight: progress along the arc blends linear travel with a quadratic term, so the
     * drop starts at {@code 1 - EASE_IN_WEIGHT} of its average speed and arrives at
     * {@code 1 + EASE_IN_WEIGHT} of it. At 0.65 that is roughly a third speed leaving the
     * harvest point and two-thirds over average speed into the banner.
     */
    public static final double EASE_IN_WEIGHT = 0.65;

    /** A planned arc: launch point, launch velocity and timing, landing exactly on the target. */
    public record FlightPlan(double fromX, double fromY, double fromZ,
                             double vx, double vy, double vz, double flightSeconds) {
    }

    private ResourceDeliveryMath() {
    }

    /** World point at the centre of the banner prefab pasted at a node's anchor. */
    @Nonnull
    public static double[] bannerTarget(int nodeX, int nodeY, int nodeZ) {
        return new double[] {nodeX + 0.5, nodeY + BANNER_TARGET_Y_OFFSET, nodeZ + 0.5};
    }

    public static double flightSeconds(double distance) {
        double seconds = Math.max(0.0, distance) / FLIGHT_SPEED;
        return Math.max(MIN_FLIGHT_SECONDS, Math.min(MAX_FLIGHT_SECONDS, seconds));
    }

    @Nonnull
    public static FlightPlan plan(double fromX, double fromY, double fromZ,
                                  double toX, double toY, double toZ) {
        double dx = toX - fromX;
        double dy = toY - fromY;
        double dz = toZ - fromZ;
        double flightSeconds = flightSeconds(Math.sqrt(dx * dx + dy * dy + dz * dz));
        double[] v = SquireSupportMath.launchVelocity(fromX, fromY, fromZ, toX, toY, toZ,
                flightSeconds, GRAVITY);
        return new FlightPlan(fromX, fromY, fromZ, v[0], v[1], v[2], flightSeconds);
    }

    /**
     * Fraction of the arc covered at elapsed-time fraction {@code s} (both 0..1). Behind the
     * straight line early on, catching up to exactly 1 at landing; speed grows throughout.
     */
    public static double easeInProgress(double s) {
        double clamped = Math.max(0.0, Math.min(1.0, s));
        return (1.0 - EASE_IN_WEIGHT) * clamped + EASE_IN_WEIGHT * clamped * clamped;
    }

    /**
     * Point {x, y, z} on the arc {@code seconds} after launch, held at the landing point after.
     * Time is warped through {@link #easeInProgress}, so the drop traces the same arc as a
     * straight-paced throw, just slowly at first and accelerating along it.
     */
    @Nonnull
    public static double[] positionAt(@Nonnull FlightPlan plan, double seconds) {
        double flightSeconds = Math.max(0.05, plan.flightSeconds());
        double warped = flightSeconds * easeInProgress(seconds / flightSeconds);
        return SquireSupportMath.arcPosition(plan.fromX(), plan.fromY(), plan.fromZ(),
                plan.vx(), plan.vy(), plan.vz(), GRAVITY, warped, plan.flightSeconds());
    }
}
