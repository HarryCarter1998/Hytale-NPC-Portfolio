package npc.builders;

/**
 * How fast a caravan's body may turn (D23, round 4 R3): through a fixed turning circle while it
 * moves, and at a slow pivot rate when it is stopped or crawling.
 *
 * <ul>
 *   <li><b>Moving:</b> {@code speed / radius}, so the circle is the same at field pace and in a
 *       settlement. The movement multiplier (realm pace, Speed upgrade, march, road) plays no part
 *       except through the ground speed itself.</li>
 *   <li><b>Stopped or crawling</b> (below {@link #CRAWL_FRACTION} of the caravan's current top speed,
 *       or hardly moving at all): at least the pivot rate, so a pathfinder turn on the spot or an
 *       arrival still turns, and a slowing caravan tightens its circle rather than orbiting its stop.</li>
 *   <li>Never faster than {@code cap} (the role's own {@code MaxRotationSpeed}, unscaled).</li>
 * </ul>
 *
 * <p>The pivot rate is a floor only while crawling. As a floor at cruise it would shrink the field
 * circle: at field pace (a sixth of a block a second at realm speed 1) 20°/s is a 0.5-block circle.
 */
public final class CaravanTurnRule {
    /** Below this share of its current top speed a caravan counts as crawling. */
    static final double CRAWL_FRACTION = 0.25;
    /** Below this ground speed (blocks per second) a caravan counts as stopped whatever its top speed. */
    static final double STOPPED_SPEED = 0.01;
    /** A corner crawl stays just under {@link #CRAWL_FRACTION}, so the pivot rate applies. */
    static final double CORNER_CRAWL_FRACTION = 0.9 * CRAWL_FRACTION;

    private CaravanTurnRule() {
    }

    /**
     * Body turn rate in radians per second.
     *
     * @param speed    ground speed now, blocks per second
     * @param topSpeed the caravan's current top speed (with every multiplier), blocks per second
     * @param radius   turning circle radius, blocks (positive)
     * @param pivot    turn rate when stopped or crawling, radians per second
     * @param cap      highest turn rate, radians per second
     */
    public static double rate(double speed, double topSpeed, double radius, double pivot, double cap) {
        double v = Double.isFinite(speed) ? Math.max(0.0, speed) : 0.0;
        double turn = v / Math.max(1e-6, radius);
        if (v < STOPPED_SPEED || v < CRAWL_FRACTION * topSpeed) {
            turn = Math.max(turn, pivot);
        }
        return Math.min(turn, Math.max(cap, pivot));
    }

    /**
     * Radius of the arc that leaves along the current heading and passes through a target
     * {@code distance} blocks away and {@code turn} radians off the heading: {@code distance / (2 sin turn)}.
     * A target behind is on a big loop round, not a tight one: straight behind is infinite, so the
     * caravan just swings round on its own circle. Infinite for a target straight ahead too.
     */
    public static double reachRadius(double distance, double turn) {
        double a = Math.abs(turn);
        if (!Double.isFinite(distance) || distance <= 0.0 || !Double.isFinite(a)) {
            return Double.POSITIVE_INFINITY;
        }
        double s = Math.sin(Math.min(a, Math.PI));
        return s < 1e-9 ? Double.POSITIVE_INFINITY : distance / (2.0 * s);
    }

    /**
     * What a caravan heading straight for a target does about it, from {@link #reachRadius}:
     * <ul>
     *   <li>{@link Manoeuvre#DRIVE}: the target is on or outside its turning circle, so turning
     *       toward it at full speed gets there (behind it, that is a loop round).</li>
     *   <li>{@link Manoeuvre#SWING_OUT}: the target is inside the circle but at least
     *       {@link #SWING_OUT_MIN_RADII} turning radii away. It swings out the other way at full
     *       speed until the target is outside the circle, then loops back onto it (a bulb turn)
     *       instead of crawling round on the spot.</li>
     *   <li>{@link Manoeuvre#CRAWL}: inside the circle and close, a final fiddle onto a stop: it
     *       crawls ({@link #cornerSpeed}).</li>
     * </ul>
     * {@code swinging} is whether it was already swinging out: it keeps swinging until the target
     * is clearly outside the circle, so it doesn't flick between the two at the edge.
     */
    public static Manoeuvre manoeuvre(double distance, double turn, double radius, boolean swinging) {
        double needed = reachRadius(distance, turn);
        double edge = radius * (swinging ? SWING_OUT_EXIT : SWING_OUT_ENTER);
        if (!(needed < edge)) {
            return Manoeuvre.DRIVE;
        }
        return distance >= SWING_OUT_MIN_RADII * radius ? Manoeuvre.SWING_OUT : Manoeuvre.CRAWL;
    }

    /** See {@link #manoeuvre}. */
    public enum Manoeuvre { DRIVE, SWING_OUT, CRAWL }

    /** A target this many turning radii away or more is swung out for rather than crawled to. */
    static final double SWING_OUT_MIN_RADII = 1.0;
    /** Swinging out starts when the arc onto the target is this share of the turning radius... */
    static final double SWING_OUT_ENTER = 0.95;
    /** ... and ends once it is this share. */
    static final double SWING_OUT_EXIT = 1.1;
    /** How far off its heading a swinging-out caravan aims, so the body turns at its full circle rate. */
    static final double SWING_OUT_AIM = Math.toRadians(60.0);

    /**
     * Highest ground speed at which a caravan still makes a corner whose tightest arc is {@code needed}
     * blocks: none (infinite) while that is no tighter than its turning circle. Tighter, it crawls (below
     * {@link #CRAWL_FRACTION} of its top speed), where it turns at the pivot rate, and slowly enough
     * that the pivot rate gives the arc: {@code needed x pivot}. Without this, a target inside the
     * turning circle (a close stop round a corner) is circled for ever.
     *
     * @param needed   from {@link #reachRadius}
     * @param radius   the turning circle radius
     * @param pivot    turn rate when crawling, radians per second
     * @param topSpeed the caravan's current top speed
     */
    public static double cornerSpeed(double needed, double radius, double pivot, double topSpeed) {
        if (!(needed < radius)) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.max(0.0, Math.min(needed * pivot, CORNER_CRAWL_FRACTION * topSpeed));
    }
}
