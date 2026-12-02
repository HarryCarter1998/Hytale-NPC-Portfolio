package util.pathfinding;

/**
 * What the road planner needs to know about one block column. Implementations are immutable
 * survey snapshots (or test fixtures), so routing runs off the world thread.
 */
public interface RoadTerrain {
    /** {@link #groundY} for a column the survey did not cover. */
    int UNKNOWN = Integer.MIN_VALUE;

    /** Y of the top ground block (not leaves, logs or plants), or {@link #UNKNOWN}. */
    int groundY(int x, int z);

    /** Whole water blocks standing on the ground; 0 when dry. */
    int waterDepth(int x, int z);

    /** True when trees stand on or over the column. */
    boolean forest(int x, int z);

    /** True inside a settlement or on a large resource node (rock mound, giant tree, field, farm building). */
    boolean blocked(int x, int z);

    /**
     * True on or within a road's half-width of a large resource node, so the centre line keeps
     * far enough off it that the trail never scrapes or digs into one.
     */
    default boolean nearLargeNode(int x, int z) {
        return false;
    }

    /**
     * True on any column a known bridge stands on (deck, ramps, rails, posts, its bank-side ends):
     * crossed only along the bridge itself, never paved.
     */
    boolean bridgeDeck(int x, int z);

    /** True on a road the planning clan already owns; overlapping stretches are not repaved or charged. */
    boolean ownRoad(int x, int z);
}
