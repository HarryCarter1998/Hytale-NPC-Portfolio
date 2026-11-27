package npc;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * What a caravan looks like, as pure rules: which model asset (the draught animal, one per Caravan
 * Speed level) and which attachment pieces (wagon and cargo piles sized for the Capacity level,
 * driver outfit for the Training Time level) it shows. The entity is always at scale 1 (D13).
 *
 * <p>The ids mirror {@code scripts/models/caravan_rig.py}: attachment sets {@code Wagon}
 * ({@code L0Closed} … {@code L4Open}), one set per driver body part or clothing slot, all named
 * {@code Driver*} ({@code L0} … {@code L4}), and {@code Cargo1} … {@code Cargo4} ({@code L0Wood1} …
 * {@code L4Meat3}: Capacity level, resource and pile stage). See
 * {@code docs/plans/caravan-rebuild-vision.md}, "Rig contract" and "Cargo stages".
 */
public final class CaravanLook {
    public static final int MAX_LEVEL = 4;
    public static final int CARGO_SLOTS = 4;

    public static final String ROLE = "Caravan";
    public static final String TRAVEL_NODE = "TravelNode";
    public static final String TRAVEL_FIELD = "TravelField";
    /** Model asset stem; {@code CaravanL<n>} with the travel suffixes above. */
    public static final String ASSET_PREFIX = "CaravanL";

    public static final String WAGON_SET = "Wagon";
    /** Every attachment set whose name starts with this is a driver piece (rig {@code DRIVER_SET_PREFIX}). */
    public static final String DRIVER_SET_PREFIX = "Driver";
    public static final String CARGO_SET_PREFIX = "Cargo";
    /** Suffix of a cargo id for the pile turned 180 degrees (rig {@code CARGO_TURNED}). */
    public static final String CARGO_TURNED = "T";

    /**
     * D13: how much the wagon body grows per Capacity level. The growth is baked into the wagon and
     * cargo attachment files; the caravan entity itself is always at scale 1. Used here only for the
     * height of the grown wagon. Mirrors {@code WAGON_SCALE} in {@code scripts/models/caravan_rig.py}
     * (CaravanLookTest checks they match).
     */
    private static final double[] WAGON_SCALE = {0.90, 1.05, 1.21, 1.38, 1.56};

    /**
     * The least amount of one resource for each pile stage: a sorry little pile, a fair load, a
     * haul. Mirrors {@code CARGO_STAGE_MIN} in {@code scripts/models/caravan_rig.py} (CaravanLookTest
     * checks they match).
     */
    private static final int[] STAGE_MIN = {1, 101, 251};

    /** One bed slot's pile: the resource and which of its three pile designs (1 to 3). */
    public record Pile(@Nonnull Resource resource, int stage) {
    }

    /** Resources, in the fixed order that breaks ties and orders caravans saved before load order. */
    public enum Resource {
        WOOD("Wood"), CROPS("Crops"), METAL("Metal"), MEAT("Meat");

        private final String attachmentId;

        Resource(String attachmentId) {
            this.attachmentId = attachmentId;
        }

        @Nonnull
        public String attachmentId() {
            return attachmentId;
        }
    }

    /** Travel phase of the caravan's role, which picks the asset's animation-speed variant. */
    public enum Phase {
        CANONICAL(""), TRAVEL_NODE(CaravanLook.TRAVEL_NODE), TRAVEL_FIELD(CaravanLook.TRAVEL_FIELD);

        private final String suffix;

        Phase(String suffix) {
            this.suffix = suffix;
        }

        @Nonnull
        public String roleId() {
            return ROLE + suffix;
        }

        @Nonnull
        public String suffix() {
            return suffix;
        }
    }

    /**
     * D13: the caravan entity's model scale at every level. Only the wagon body grows, and that
     * growth is in the wagon and cargo files, so the animal, driver and hitbox never change size.
     */
    public static final float ENTITY_SCALE = 1f;

    // Sizes below are in blocks. The animal and the driver are the same size at every level (D13).
    /**
     * The seated driver's upper body is this far behind the caravan's middle (rig v2: seat z -30,
     * body z -43 to +3, head z -50 to -2 units).
     */
    public static final double DRIVER_BACK_BLOCKS = 30.0 / 64.0;
    /** Middle of the seated driver above the ground (rig v2 body y 59 to 166, hats under 188 units). */
    public static final double DRIVER_CENTER_Y = 120.0 / 64.0;
    /** Top of the tallest wagon cover at Capacity L1 (rig WAGON_MAX_H = 192 units). */
    private static final double WAGON_TOP_UNITS = 192.0;
    /** Look-ray radius around the driver for the F prompt. */
    public static final double DRIVER_TARGET_RADIUS = 0.9;

    private CaravanLook() {
    }

    public static int clampLevel(int level) {
        return Math.max(0, Math.min(MAX_LEVEL, level));
    }

    /** How much the Capacity level's wagon body is grown (rig {@code WAGON_SCALE}). */
    public static double wagonScale(int capacityLevel) {
        return WAGON_SCALE[clampLevel(capacityLevel)];
    }

    /** Top of the Capacity level's grown wagon above the ground, in blocks; overhead markers float above it. */
    public static double wagonTopY(int capacityLevel) {
        return WAGON_TOP_UNITS * WAGON_SCALE[clampLevel(capacityLevel)] / 64.0;
    }

    /** True for an attachment set that is one of the driver's pieces. */
    public static boolean isDriverSet(@Nullable String setName) {
        return setName != null && setName.startsWith(DRIVER_SET_PREFIX);
    }

    /** Model asset id: the level's animal in the phase's animation-speed variant. */
    @Nonnull
    public static String assetId(int speedLevel, @Nonnull Phase phase) {
        return ASSET_PREFIX + clampLevel(speedLevel) + phase.suffix();
    }

    /** True for any asset id {@link #assetId} makes. */
    public static boolean isCaravanAsset(@Nullable String assetId) {
        return assetId != null && assetId.startsWith(ASSET_PREFIX) && assetId.length() > ASSET_PREFIX.length()
                && Character.isDigit(assetId.charAt(ASSET_PREFIX.length()));
    }

    /**
     * The Caravan Speed level an asset id from {@link #assetId} was made for (its animal, and the
     * level's movement multiplier baked into its moving clips' speeds), or -1 for any other id.
     */
    public static int speedLevelOf(@Nullable String assetId) {
        return isCaravanAsset(assetId) ? clampLevel(assetId.charAt(ASSET_PREFIX.length()) - '0') : -1;
    }

    @Nonnull
    public static String wagonId(int capacityLevel, boolean parked) {
        return "L" + clampLevel(capacityLevel) + (parked ? "Open" : "Closed");
    }

    @Nonnull
    public static String driverId(int trainingLevel) {
        return "L" + clampLevel(trainingLevel);
    }

    @Nonnull
    public static String cargoSet(int slot) {
        return CARGO_SET_PREFIX + slot;
    }

    /** The pile stage (1 to 3) for an amount of one resource; 0 for none. */
    public static int cargoStage(int amount) {
        int stage = 0;
        for (int min : STAGE_MIN) {
            if (amount >= min) {
                stage++;
            }
        }
        return stage;
    }

    /**
     * A pile's attachment id: the resource's pile of that stage, sized for the Capacity level's wagon
     * (rig {@code cargo_id}).
     */
    @Nonnull
    public static String cargoId(int capacityLevel, @Nonnull Pile pile) {
        return cargoId(capacityLevel, pile, false);
    }

    /**
     * A pile's attachment id, optionally the copy turned 180 degrees about its slot's centre (rig
     * {@code cargo_id(..., turned)}: the same id with {@link #CARGO_TURNED} on the end).
     */
    @Nonnull
    public static String cargoId(int capacityLevel, @Nonnull Pile pile, boolean turned) {
        return "L" + clampLevel(capacityLevel) + pile.resource().attachmentId()
                + Math.max(1, Math.min(STAGE_MIN.length, pile.stage())) + (turned ? CARGO_TURNED : "");
    }

    /**
     * Whether the pile in a slot shows turned round: random-looking per caravan, slot, resource and
     * stage, but the same every time for those, so a pile never flips while it stays as it is.
     */
    public static boolean cargoTurned(long seed, int slot, @Nonnull Pile pile) {
        long h = seed ^ (slot * 0x9E3779B97F4A7C15L) ^ ((long) pile.resource().ordinal() << 40)
                ^ ((long) pile.stage() << 48);
        // SplitMix64 finaliser
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h & 1L) != 0;
    }

    /**
     * The pile in each bed slot, back (Cargo1) first; {@code null} for an empty slot.
     *
     * <p>The load is spread over every slot, one unit at least per pile. Every resource carried
     * gets a pile, and each spare slot goes to the resource with the most per pile so far (ties to
     * the earlier resource), so big loads take more slots. A resource's amount is then split
     * between its piles as evenly as the stages allow ({@link #pileStages}). The first resource in
     * {@code loadOrder} stands behind the driver's bench (Cargo4), each later one further back, and
     * a resource's piles stand together, biggest first.
     *
     * @param loadOrder the resources in the order they were loaded; ones it leaves out follow in
     *                  {@link Resource} order
     */
    @Nonnull
    public static Pile[] cargoSlots(@Nullable Resource[] loadOrder, int wood, int crops, int metal, int meat) {
        int[] byResource = {Math.max(0, wood), Math.max(0, crops), Math.max(0, metal), Math.max(0, meat)};
        Resource[] all = Resource.values();
        Resource[] carried = new Resource[all.length];
        int types = 0;
        if (loadOrder != null) {
            for (Resource resource : loadOrder) {
                if (resource != null && byResource[resource.ordinal()] > 0 && !contains(carried, types, resource)) {
                    carried[types++] = resource;
                }
            }
        }
        for (Resource resource : all) {
            if (byResource[resource.ordinal()] > 0 && !contains(carried, types, resource)) {
                carried[types++] = resource;
            }
        }
        Pile[] slots = new Pile[CARGO_SLOTS];
        if (types == 0) {
            return slots;
        }

        int[] piles = new int[types];
        Arrays.fill(piles, 1);
        for (int spare = CARGO_SLOTS - types; spare > 0; spare--) {
            int best = -1;
            for (int i = 0; i < types; i++) {
                int amount = byResource[carried[i].ordinal()];
                // Compare amount / piles without division: a / p > b / q  <=>  a * q > b * p.
                if (amount > piles[i] && (best < 0 || (long) amount * piles[best]
                        > (long) byResource[carried[best].ordinal()] * piles[i])) {
                    best = i;
                }
            }
            if (best < 0) {
                break;
            }
            piles[best]++;
        }

        int slot = CARGO_SLOTS - 1;
        for (int i = 0; i < types; i++) {
            for (int stage : pileStages(byResource[carried[i].ordinal()], piles[i])) {
                slots[slot--] = new Pile(carried[i], stage);
            }
        }
        return slots;
    }

    /**
     * The stages of {@code piles} piles sharing {@code amount} of one resource, biggest first. As
     * many piles as possible reach stage 2 before any reaches stage 3, and so on up, every pile
     * holding at least one unit: 290 over four piles is 2, 2, 1, 1; over two piles 2, 2.
     */
    @Nonnull
    public static int[] pileStages(int amount, int piles) {
        int[] stages = new int[Math.max(0, piles)];
        if (piles <= 0 || amount < piles) {
            Arrays.fill(stages, amount > 0 ? 1 : 0);
            return stages;
        }
        Arrays.fill(stages, 1);
        long used = (long) piles * STAGE_MIN[0];
        for (int stage = 1; stage < STAGE_MIN.length; stage++) {
            long step = STAGE_MIN[stage] - STAGE_MIN[stage - 1];
            // Piles already at the stage below are stages[0..] while they equal stage; raise them in order.
            for (int i = 0; i < piles && stages[i] == stage; i++) {
                if (used + step > amount) {
                    break;
                }
                used += step;
                stages[i]++;
            }
        }
        return stages;
    }

    private static boolean contains(@Nonnull Resource[] resources, int count, @Nonnull Resource resource) {
        for (int i = 0; i < count; i++) {
            if (resources[i] == resource) {
                return true;
            }
        }
        return false;
    }

    /**
     * Attachment ids for a caravan: its wagon (open when parked), every driver set in
     * {@code setNames} (the model asset's attachment set names) at the Training Time level, and one
     * pile per filled slot, none turned. Empty slots, and driver slots a tier doesn't wear, are left
     * out or unknown, which the engine draws as nothing.
     */
    @Nonnull
    public static Map<String, String> attachmentIds(int capacityLevel,
                                                    int trainingLevel,
                                                    boolean parked,
                                                    @Nonnull Pile[] slots,
                                                    @Nullable Iterable<String> setNames) {
        return attachmentIds(capacityLevel, trainingLevel, parked, slots, setNames, null);
    }

    /**
     * As above, with each pile turned round or not by {@link #cargoTurned} for {@code turnSeed}
     * (none turned when it is null).
     */
    @Nonnull
    public static Map<String, String> attachmentIds(int capacityLevel,
                                                    int trainingLevel,
                                                    boolean parked,
                                                    @Nonnull Pile[] slots,
                                                    @Nullable Iterable<String> setNames,
                                                    @Nullable Long turnSeed) {
        Map<String, String> ids = new HashMap<>(24);
        ids.put(WAGON_SET, wagonId(capacityLevel, parked));
        if (setNames != null) {
            String driver = driverId(trainingLevel);
            for (String setName : setNames) {
                if (isDriverSet(setName)) {
                    ids.put(setName, driver);
                }
            }
        }
        for (int i = 0; i < slots.length && i < CARGO_SLOTS; i++) {
            if (slots[i] != null) {
                boolean turned = turnSeed != null && cargoTurned(turnSeed, i + 1, slots[i]);
                ids.put(cargoSet(i + 1), cargoId(capacityLevel, slots[i], turned));
            }
        }
        return ids;
    }

    /**
     * Attachment ids for a caravan's current cargo and levels, on an asset with these set names; its
     * piles turned round at random, the same way every time for this caravan ({@code caravanId}).
     */
    @Nonnull
    public static Map<String, String> attachmentIds(@Nonnull CaravanCargo cargo,
                                                    boolean parked,
                                                    @Nullable Iterable<String> setNames,
                                                    @Nullable UUID caravanId) {
        Pile[] slots = cargoSlots(cargo.getLoadOrder(), cargo.getWood(), cargo.getCrops(), cargo.getMetal(),
                cargo.getMeat());
        Long seed = caravanId != null
                ? caravanId.getMostSignificantBits() ^ caravanId.getLeastSignificantBits() : 0L;
        return attachmentIds(cargo.getCapacityLevel(), cargo.getTrainingLevel(), parked, slots, setNames, seed);
    }
}
