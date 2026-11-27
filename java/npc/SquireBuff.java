package npc;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Battle-only Squire buffs on a unit. Stripped after battle end (grace), on death and on load.
 * Each glowing gear piece adds its own damage reduction; the pieces add up to what the unit's
 * incoming hits are cut by. The weapon buff and every gear piece expire on their own timer, so a
 * Squire keeps a steady number of buffs up rather than piling them on over a long battle. It also
 * counts how much each Squire's bandages have healed, so a Squire stops bandaging a unit once it
 * alone has restored that unit's full health. (Brutes once took a single crystal buff instead; they
 * wear gear and carry a weapon like the other units now, and a save holding the old crystal keys
 * just reports them as unknown.)
 */
public final class SquireBuff implements Component<EntityStore> {
    @Nonnull public static final BuilderCodec<SquireBuff> CODEC;
    public static ComponentType<EntityStore, SquireBuff> COMPONENT_TYPE;

    private double damageFactor = 1.0;
    private long damageExpiresAtMs;
    private double healthBonusAmount;
    private long lastInBattleMs;
    /** Slugs ({@code util.spawn.SquireGlowGear#slug}) of gear pieces shown glowing, in pickup order. */
    @Nonnull private List<String> glowingGear = new ArrayList<>();
    /** Damage-reduction fraction of each {@link #glowingGear} piece, by index. */
    @Nonnull private List<Double> gearReduction = new ArrayList<>();
    /** Expiry of each {@link #glowingGear} piece, by index. */
    @Nonnull private List<Long> gearExpiresAtMs = new ArrayList<>();
    /** Glow level (Armoury damage level 0-4) of each {@link #glowingGear} piece, by index. */
    @Nonnull private List<Integer> gearGlowLevels = new ArrayList<>();
    /** Glow level of the weapon buff; gold (4) for buffs saved before tiers existed. */
    private int damageGlowLevel = 4;
    /** Squires (entity UUIDs) that have bandaged this unit this battle, and how much each healed. */
    @Nonnull private List<String> healedBy = new ArrayList<>();
    /** Health each {@link #healedBy} Squire restored, by index; each is capped at the unit's max health. */
    @Nonnull private List<Double> healedByAmount = new ArrayList<>();

    /** What {@link #expireDue(long)} took off. */
    public record Expired(boolean gear, boolean damage) {
        public boolean any() { return gear || damage; }
    }

    public SquireBuff() {
    }

    @Nonnull
    public static ComponentType<EntityStore, SquireBuff> getComponentType() {
        return COMPONENT_TYPE;
    }

    public boolean hasDamageBuff() { return damageFactor > 1.0; }
    public double getDamageFactor() { return Math.max(1.0, damageFactor); }
    public void setDamageFactor(double damageFactor, long expiresAtMs) {
        setDamageFactor(damageFactor, expiresAtMs, SquireSupportMath.GlowTier.GOLD);
    }
    public void setDamageFactor(double damageFactor, long expiresAtMs, @Nonnull SquireSupportMath.GlowTier tier) {
        this.damageFactor = Math.max(1.0, damageFactor);
        this.damageExpiresAtMs = expiresAtMs;
        this.damageGlowLevel = tier.level();
    }
    @Nonnull public SquireSupportMath.GlowTier getDamageGlowTier() {
        return SquireSupportMath.GlowTier.fromLevel(damageGlowLevel);
    }
    /** Glowing gear slugs mapped to their glow tier, in pickup order. */
    @Nonnull public java.util.Map<String, SquireSupportMath.GlowTier> glowingGearTiers() {
        java.util.Map<String, SquireSupportMath.GlowTier> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < glowingGear.size(); i++) {
            int level = i < gearGlowLevels.size() ? gearGlowLevels.get(i) : 4;
            out.put(glowingGear.get(i), SquireSupportMath.GlowTier.fromLevel(level));
        }
        return out;
    }
    public boolean hasHealthBuff() { return healthBonusAmount > 0.0; }
    public double getHealthBonusAmount() { return Math.max(0.0, healthBonusAmount); }
    public void setHealthBonusAmount(double amount) { this.healthBonusAmount = Math.max(0.0, amount); }
    /** Health this one Squire's bandages have restored to the unit this battle. */
    public double getHealedBy(@Nullable String squireId) {
        int i = healedBy.indexOf(squireId != null ? squireId : "");
        return i >= 0 && i < healedByAmount.size() ? Math.max(0.0, healedByAmount.get(i)) : 0.0;
    }
    public void addHealed(@Nullable String squireId, double amount) {
        String key = squireId != null ? squireId : "";
        while (healedByAmount.size() < healedBy.size()) healedByAmount.add(0.0);
        int i = healedBy.indexOf(key);
        if (i < 0) {
            healedBy.add(key);
            healedByAmount.add(Math.max(0.0, amount));
        } else {
            healedByAmount.set(i, getHealedBy(key) + Math.max(0.0, amount));
        }
    }
    public long getLastInBattleMs() { return lastInBattleMs; }
    public void setLastInBattleMs(long ms) { this.lastInBattleMs = ms; }
    @Nonnull public List<String> getGlowingGear() { return glowingGear; }
    /** Summed damage reduction of every glowing piece. */
    public double getDamageReduction() {
        double total = 0.0;
        for (int i = 0; i < glowingGear.size() && i < gearReduction.size(); i++) {
            total += Math.max(0.0, gearReduction.get(i));
        }
        return total;
    }
    /** What the unit's incoming hits are multiplied by. */
    public double getDamageTakenFactor() { return SquireSupportMath.damageTakenFactor(getDamageReduction()); }
    /** Adds one glowing piece and its damage reduction; a piece already glowing is ignored. */
    public void addGlowingGear(@Nonnull String slug, double reduction, long expiresAtMs) {
        addGlowingGear(slug, reduction, expiresAtMs, SquireSupportMath.GlowTier.GOLD);
    }

    public void addGlowingGear(@Nonnull String slug, double reduction, long expiresAtMs,
                               @Nonnull SquireSupportMath.GlowTier tier) {
        if (glowingGear.contains(slug)) return;
        // Pieces from an older save have no reduction or timer; pad so indexes stay aligned.
        while (gearReduction.size() < glowingGear.size()) gearReduction.add(0.0);
        while (gearExpiresAtMs.size() < glowingGear.size()) gearExpiresAtMs.add(0L);
        while (gearGlowLevels.size() < glowingGear.size()) gearGlowLevels.add(4);
        glowingGear.add(slug);
        gearReduction.add(Math.max(0.0, reduction));
        gearExpiresAtMs.add(expiresAtMs);
        gearGlowLevels.add(tier.level());
    }

    /**
     * Takes off the weapon buff and every gear piece whose timer ran out by {@code nowMs}. A piece
     * with no recorded timer (older save) counts as expired.
     */
    @Nonnull
    public Expired expireDue(long nowMs) {
        boolean damage = hasDamageBuff() && damageExpiresAtMs <= nowMs;
        if (damage) damageFactor = 1.0;
        boolean gear = false;
        for (int i = glowingGear.size() - 1; i >= 0; i--) {
            long expiresAt = i < gearExpiresAtMs.size() ? gearExpiresAtMs.get(i) : 0L;
            if (expiresAt > nowMs) continue;
            glowingGear.remove(i);
            if (i < gearReduction.size()) gearReduction.remove(i);
            if (i < gearExpiresAtMs.size()) gearExpiresAtMs.remove(i);
            if (i < gearGlowLevels.size()) gearGlowLevels.remove(i);
            gear = true;
        }
        if (gear && glowingGear.isEmpty()) healthBonusAmount = 0.0;
        return new Expired(gear, damage);
    }
    public boolean isEmpty() {
        return !hasDamageBuff() && !hasHealthBuff() && glowingGear.isEmpty();
    }

    @Override
    public Component<EntityStore> clone() {
        SquireBuff copy = new SquireBuff();
        copy.damageFactor = damageFactor;
        copy.damageExpiresAtMs = damageExpiresAtMs;
        copy.healthBonusAmount = healthBonusAmount;
        copy.lastInBattleMs = lastInBattleMs;
        copy.glowingGear = new ArrayList<>(glowingGear);
        copy.gearReduction = new ArrayList<>(gearReduction);
        copy.gearExpiresAtMs = new ArrayList<>(gearExpiresAtMs);
        copy.gearGlowLevels = new ArrayList<>(gearGlowLevels);
        copy.damageGlowLevel = damageGlowLevel;
        copy.healedBy = new ArrayList<>(healedBy);
        copy.healedByAmount = new ArrayList<>(healedByAmount);
        return copy;
    }

    static {
        CODEC = BuilderCodec.builder(SquireBuff.class, SquireBuff::new)
                .append(new KeyedCodec<>("DamageFactor", Codec.DOUBLE),
                        (SquireBuff c, Double v) -> c.damageFactor = v, c -> c.damageFactor).add()
                .append(new KeyedCodec<>("HealthBonusAmount", Codec.DOUBLE),
                        (SquireBuff c, Double v) -> c.healthBonusAmount = v, c -> c.healthBonusAmount).add()
                .append(new KeyedCodec<>("LastInBattleMs", Codec.LONG),
                        (SquireBuff c, Long v) -> c.lastInBattleMs = v, c -> c.lastInBattleMs).add()
                .append(new KeyedCodec<>("GlowingGear", Codec.STRING_ARRAY),
                        (SquireBuff c, String[] v) -> c.glowingGear = v != null ? new ArrayList<>(List.of(v)) : new ArrayList<>(),
                        c -> c.glowingGear.toArray(String[]::new)).add()
                .append(new KeyedCodec<>("DamageExpiresAtMs", Codec.LONG),
                        (SquireBuff c, Long v) -> c.damageExpiresAtMs = v != null ? v : 0L, c -> c.damageExpiresAtMs).add()
                .append(new KeyedCodec<>("GearDamageReduction", Codec.DOUBLE_ARRAY),
                        (SquireBuff c, double[] v) -> c.gearReduction = toList(v),
                        c -> c.gearReduction.stream().mapToDouble(Double::doubleValue).toArray()).add()
                .append(new KeyedCodec<>("GearExpiresAtMs", Codec.LONG_ARRAY),
                        (SquireBuff c, long[] v) -> c.gearExpiresAtMs = toList(v),
                        c -> c.gearExpiresAtMs.stream().mapToLong(Long::longValue).toArray()).add()
                .append(new KeyedCodec<>("GearGlowLevels", Codec.INT_ARRAY),
                        (SquireBuff c, int[] v) -> c.gearGlowLevels = toIntList(v),
                        c -> c.gearGlowLevels.stream().mapToInt(Integer::intValue).toArray()).add()
                .append(new KeyedCodec<>("DamageGlowLevel", Codec.INTEGER),
                        (SquireBuff c, Integer v) -> c.damageGlowLevel = v != null ? v : 4, c -> c.damageGlowLevel).add()
                .append(new KeyedCodec<>("HealedBy", Codec.STRING_ARRAY),
                        (SquireBuff c, String[] v) -> c.healedBy = v != null ? new ArrayList<>(List.of(v)) : new ArrayList<>(),
                        c -> c.healedBy.toArray(String[]::new)).add()
                .append(new KeyedCodec<>("HealedByAmount", Codec.DOUBLE_ARRAY),
                        (SquireBuff c, double[] v) -> c.healedByAmount = toList(v),
                        c -> c.healedByAmount.stream().mapToDouble(Double::doubleValue).toArray()).add()
                .build();
    }

    @Nonnull
    private static List<Double> toList(@Nullable double[] values) {
        List<Double> out = new ArrayList<>();
        if (values != null) for (double value : values) out.add(value);
        return out;
    }

    @Nonnull
    private static List<Integer> toIntList(@Nullable int[] values) {
        List<Integer> out = new ArrayList<>();
        if (values != null) for (int value : values) out.add(value);
        return out;
    }

    @Nonnull
    private static List<Long> toList(@Nullable long[] values) {
        List<Long> out = new ArrayList<>();
        if (values != null) for (long value : values) out.add(value);
        return out;
    }
}
