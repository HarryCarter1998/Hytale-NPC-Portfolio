package npc;

/**
 * Decision rules for NPC clan workers crossing water. Workers walk the bank and shallows, swim
 * once the water column is deep, and hand back to walking before their feet reach the bed.
 */
public final class GathererSwimPolicy {

    /** Feet stay just below the water surface while approaching an exit. */
    public static final double EXIT_FLOAT_DEPTH = 0.25;
    /** Lift past the stand height before moving across the bank edge. */
    public static final double BANK_CLEARANCE = 0.05;

    /** Rise clear of underwater bank edges before attempting the checked surface route. */
    public static boolean readyForSurfaceTravel(double feetY, double surfaceY) {
        return feetY >= surfaceY - EXIT_FLOAT_DEPTH - 0.05;
    }

    /** Dry feet mid-hop are not evidence that the worker is safely standing on the bank. */
    public static boolean reachedBank(double horizontalDistance, double feetY, double bankY, boolean feetDry) {
        return feetDry && horizontalDistance <= 0.1 && feetY >= bankY;
    }

    /** Water column depth (blocks) at which a walking worker starts swimming. */
    public static final int SWIM_START_DEPTH = 2;
    /**
     * Water column depth (blocks) at or below which a swimming worker walks again. A floating worker
     * cannot enter water shallower than its float depth, so this must stay above the depth where its
     * feet would touch the bed. Depths are whole blocks, so start and stop leave no band: both modes
     * agree at every depth and a swap never flips straight back.
     */
    public static final int SWIM_STOP_DEPTH = 1;
    /** Longest A* step (blocks) that gets a water cost; longer spans are heuristic estimates. */
    public static final double MAX_COSTED_STEP = 2.5;
    /** Height above the feet sampled to decide whether a route step is deep water. */
    public static final double CHEST_HEIGHT = 1.5;

    /** Blocks a bank must bring the worker nearer its goal before it is worth hauling out there. */
    public static final double MIN_EXIT_PROGRESS = 2.0;
    /** Banks this close to the goal always qualify, so a goal right on the shore still lands. */
    public static final double GOAL_BANK_REACH = 4.0;
    /** Swimming this long without a forward bank accepts any reachable bank instead. */
    public static final long STRANDED_SWIM_MS = 30_000L;

    private GathererSwimPolicy() {}

    /**
     * A worker crossing water keeps swimming toward its goal instead of turning back to the nearest
     * shore; only banks that advance it qualify until it has been in the water too long.
     */
    public static boolean exitQualifies(double workerGoalDistance, double bankGoalDistance, boolean stranded) {
        return stranded || bankGoalDistance <= Math.max(workerGoalDistance - MIN_EXIT_PROGRESS, GOAL_BANK_REACH);
    }

    /** Lower is better: forward banks favour the goal, stranded workers favour the shortest swim. */
    public static double exitScore(double swimDistance, double bankGoalDistance, boolean stranded) {
        return stranded ? swimDistance + 0.2 * bankGoalDistance : bankGoalDistance + 0.5 * swimDistance;
    }

    public static boolean shouldSwim(int waterDepth, boolean alreadySwimming) {
        return alreadySwimming ? waterDepth > SWIM_STOP_DEPTH : waterDepth >= SWIM_START_DEPTH;
    }

    /** Immersion hysteresis follows body height rather than the depth of the river bed. */
    public static boolean shouldSwim(double immersion, double eyeHeight, boolean swimming) {
        if (!Double.isFinite(immersion)) return false;
        double height = Math.max(1.0, eyeHeight);
        return immersion >= height * (swimming ? 0.55 : 0.70);
    }

    /** Route cost factor for a step: swimming is slower than walking, so deep steps cost more. */
    public static double stepCostFactor(boolean deepWater, double waterCostMultiplier) {
        return deepWater ? Math.max(1.0, waterCostMultiplier) : 1.0;
    }
}
