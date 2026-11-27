package npc;

import java.util.List;
import java.util.Random;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/** Pure Squire support rules: potency, amounts, eligibility and weighted choice. No realm scaling. */
public final class SquireSupportMath {
    public enum Action { HEAL, DAMAGE, HEALTH }

    /**
     * Buff glow colour by the Squire's Armoury damage upgrade level (0-4).
     * Gold is the best tier (level 4); lower levels use copper, green, blue and purple.
     * The generator's {@code TIERS} table must stay in sync with these names.
     */
    public enum GlowTier {
        COPPER(0, "Copper"),
        GREEN(1, "Green"),
        BLUE(2, "Blue"),
        PURPLE(3, "Purple"),
        GOLD(4, "Gold");

        private final int level;
        private final String label;

        GlowTier(int level, @Nonnull String label) {
            this.level = level;
            this.label = label;
        }

        public int level() { return level; }
        @Nonnull public String label() { return label; }
        /** Asset suffix for this tier; gold keeps the historical unsuffixed ids. */
        @Nonnull public String suffix() { return this == GOLD ? "" : "_" + label; }
        @Nonnull public String particleId() { return "SquireGlow" + label; }

        @Nonnull
        public static GlowTier fromLevel(int level) {
            int clamped = Math.max(0, Math.min(GOLD.level, level));
            for (GlowTier tier : values()) if (tier.level == clamped) return tier;
            return GOLD;
        }

        /** Tier for a spawn-time potency snapshot: 1 + 10% per Armoury damage level. */
        @Nonnull
        public static GlowTier fromPotency(double potency) {
            return fromLevel((int) Math.round((Math.max(1.0, potency) - 1.0) / 0.10));
        }
    }

    private SquireSupportMath() {
    }

    /** Potency is the Squire's spawn-time Armoury snapshot: 1 + 10% per damage level. */
    public static double potency(float damageMultiplier) {
        return Math.max(1.0, damageMultiplier);
    }

    public static double healAmount(double base, double potency) {
        return Math.max(0.0, base) * Math.max(1.0, potency);
    }

    /** Actual heal after clamping to missing health; this is what the green +N shows. */
    public static double actualHeal(double base, double potency, double current, double max) {
        double missing = Math.max(0.0, max - current);
        return Math.min(missing, healAmount(base, potency));
    }

    /**
     * Squires heal a unit at most its own max health (before Squire bonuses) per battle; this is
     * what is left of that budget after {@code healedSoFar}.
     */
    public static double healBudgetLeft(double maxHealthBeforeSquire, double healedSoFar) {
        return Math.max(0.0, maxHealthBeforeSquire - Math.max(0.0, healedSoFar));
    }

    public static double damageFactor(double fraction, double potency) {
        return 1.0 + Math.max(0.0, fraction) * Math.max(1.0, potency);
    }

    /** Whole-number percent shown in the buff popup, e.g. 0.2 at potency 1.0 is 20. */
    public static int buffPercent(double fraction, double potency) {
        return (int) Math.round(Math.max(0.0, fraction) * Math.max(1.0, potency) * 100.0);
    }

    /** Bonus for one gear piece, taken from max health before any Squire bonus so pieces never compound. */
    public static double healthBonus(double fraction, double potency, double maxHealthBeforeSquire) {
        return Math.max(0.0, fraction) * Math.max(1.0, potency) * Math.max(0.0, maxHealthBeforeSquire);
    }

    /**
     * Damage reduction from one gear piece: {@code base} plus {@code perLevel} of {@code base} for each
     * Armoury damage level (0-4), e.g. 5% base and 0.2 per level gives 5, 6, 7, 8, 9%.
     */
    public static double gearDamageReduction(double base, double perLevel, int armouryLevel) {
        int level = Math.max(0, Math.min(GlowTier.GOLD.level(), armouryLevel));
        return Math.max(0.0, base) * (1.0 + Math.max(0.0, perLevel) * level);
    }

    /** Multiplier on incoming hits for a total gear reduction; capped so a hit always lands. */
    public static double damageTakenFactor(double totalReduction) {
        return 1.0 - Math.max(0.0, Math.min(MAX_GEAR_DAMAGE_REDUCTION, totalReduction));
    }

    public static final double MAX_GEAR_DAMAGE_REDUCTION = 0.9;

    public static double maxHealthBeforeSquire(double max, double squireBonus) {
        return Math.max(0.0, max - Math.max(0.0, squireBonus));
    }

    public static boolean isEligibleTarget(@Nullable ClanUnit.UnitKind kind) {
        return isGearTarget(kind);
    }

    /** Units that wear gear and hold a weapon, so weapon and gear buffs apply (every fighting unit). */
    public static boolean isGearTarget(@Nullable ClanUnit.UnitKind kind) {
        return kind == ClanUnit.UnitKind.WARRIOR || kind == ClanUnit.UnitKind.ARCHER
                || kind == ClanUnit.UnitKind.MAGE || kind == ClanUnit.UnitKind.BRUTE;
    }

    public static boolean canBenefit(@Nullable Action action, double current, double max,
                                     boolean hasDamageBuff, boolean hasGlowableGear) {
        return canBenefit(action, ClanUnit.UnitKind.WARRIOR, current, max, hasDamageBuff, hasGlowableGear);
    }

    public static boolean canBenefit(@Nullable Action action, @Nullable ClanUnit.UnitKind kind,
                                     double current, double max, boolean hasDamageBuff,
                                     boolean hasGlowableGear) {
        if (action == null) return false;
        return switch (action) {
            case HEAL -> current < max;
            case DAMAGE -> isGearTarget(kind) && !hasDamageBuff;
            case HEALTH -> isGearTarget(kind) && hasGlowableGear;
        };
    }

    /** Weighted pick among actions at least one candidate can benefit from; null when none help. */
    @Nullable
    public static Action chooseAction(boolean healHelps, boolean damageHelps, boolean healthHelps,
                                      int healWeight, int damageWeight, int healthWeight,
                                      @Nonnull Random random) {
        int hw = healHelps ? Math.max(0, healWeight) : 0;
        int dw = damageHelps ? Math.max(0, damageWeight) : 0;
        int vw = healthHelps ? Math.max(0, healthWeight) : 0;
        int total = hw + dw + vw;
        if (total <= 0) return null;
        int roll = random.nextInt(total);
        if (roll < hw) return Action.HEAL;
        if (roll < hw + dw) return Action.DAMAGE;
        return Action.HEALTH;
    }

    /** Vanilla item gravity (PhysicsConstants.GRAVITY_ACCELERATION). */
    public static final double ITEM_GRAVITY = 32.0;
    /**
     * Marked-entity slot holding whoever a Squire is throwing at, through the windup and the flight.
     * The Squire throw instruction in {@code TemplateClanUnit} turns the Squire toward it.
     */
    public static final String AIM_SLOT = "SquireThrow";

    /**
     * Flight time grows with horizontal distance so long throws arc higher instead of flatter.
     * Deliberately slow so players can see what is thrown; the low throw gravity keeps the arc height modest.
     */
    public static double flightSeconds(double horizontalDistance) {
        return Math.max(1.0, Math.min(2.4, 0.8 + Math.max(0.0, horizontalDistance) / 12.0));
    }

    /** Launch velocity {vx, vy, vz} that lands exactly on {@code to} after {@code seconds} under {@code gravity}. */
    @Nonnull
    public static double[] launchVelocity(double fromX, double fromY, double fromZ,
                                          double toX, double toY, double toZ,
                                          double seconds, double gravity) {
        double t = Math.max(0.05, seconds);
        return new double[] {
                (toX - fromX) / t,
                (toY - fromY) / t + 0.5 * Math.max(0.0, gravity) * t,
                (toZ - fromZ) / t
        };
    }

    /**
     * Point {x, y, z} on the throw arc {@code seconds} after launch, held at the landing point once the
     * flight is over.
     */
    @Nonnull
    public static double[] arcPosition(double fromX, double fromY, double fromZ,
                                       double vx, double vy, double vz,
                                       double gravity, double seconds, double flightSeconds) {
        double t = Math.max(0.0, Math.min(seconds, flightSeconds));
        return new double[] {
                fromX + vx * t,
                fromY + vy * t - 0.5 * Math.max(0.0, gravity) * t * t,
                fromZ + vz * t
        };
    }

    @Nullable
    public static <T> T pickRandom(@Nonnull List<T> candidates, @Nonnull Random random) {
        return candidates.isEmpty() ? null : candidates.get(random.nextInt(candidates.size()));
    }
}
