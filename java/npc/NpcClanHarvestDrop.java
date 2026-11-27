package npc;

import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;


import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/**
 * Marks a ground item as harvested by an NPC clan. Player magnet/pickup must ignore these;
 * only that clan's gatherers (or clan-storage claim) may consume them.
 */
public final class NpcClanHarvestDrop implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<NpcClanHarvestDrop> CODEC;

    public static ComponentType<EntityStore, NpcClanHarvestDrop> COMPONENT_TYPE;

    @Nonnull
    private String ownerClanId = "";
    private float uncollectedSeconds;
    /** Credits already deposited from the first remaining item, after a partial-capacity pickup. */
    private int creditedOnFirstItem;

    private static final String PROTECTION_KEY = "CRNpcHarvestDrop";

    /** Vanilla merging does not combine our ownership or partial-credit components. */
    @Nonnull
    public static ItemStack protectStack(@Nonnull ItemStack stack) {
        if (stack.getFromMetadataOrNull(PROTECTION_KEY, Codec.STRING) != null) return stack;
        return stack.withMetadata(PROTECTION_KEY, Codec.STRING, UUID.randomUUID().toString());
    }

    public int remainingCredit(int quantity, int multiplier) {
        long total = (long) Math.max(0, quantity) * Math.max(1, multiplier) - creditedOnFirstItem;
        return (int) Math.clamp(total, 0L, Integer.MAX_VALUE);
    }

    /** Returns fully credited items to remove, keeping the unpaid fraction for the next pickup. */
    public int acceptCredit(int accepted, int quantity, int multiplier) {
        int m = Math.max(1, multiplier);
        long paid = creditedOnFirstItem + (long) Math.max(0, accepted);
        int consumed = (int) Math.min(Math.max(0, quantity), paid / m);
        creditedOnFirstItem = consumed >= quantity ? 0 : (int) (paid % m);
        return consumed;
    }

    /** Safety net only (e.g. loot stuck in a canopy): normal collection needs a gatherer in pickup range. */
    public static final float REMOTE_COLLECTION_SECONDS = 45.0f;

    public boolean allowRemoteCollection(float delta) {
        uncollectedSeconds += Math.max(0, delta);
        return uncollectedSeconds >= REMOTE_COLLECTION_SECONDS;
    }

    public NpcClanHarvestDrop() {
    }

    public NpcClanHarvestDrop(@Nonnull UUID ownerClanId) {
        this.ownerClanId = ownerClanId.toString();
    }

    @Nonnull
    public static ComponentType<EntityStore, NpcClanHarvestDrop> getComponentType() {
        return COMPONENT_TYPE;
    }

    @Nullable
    public UUID getOwnerClanUuid() {
        if (ownerClanId == null || ownerClanId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(ownerClanId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @Override
    public Component<EntityStore> clone() {
        NpcClanHarvestDrop copy = new NpcClanHarvestDrop();
        copy.ownerClanId = ownerClanId;
        copy.uncollectedSeconds = uncollectedSeconds;
        copy.creditedOnFirstItem = creditedOnFirstItem;
        return copy;
    }

    static {
        CODEC = ((BuilderCodec.Builder<NpcClanHarvestDrop>) BuilderCodec.builder(
                        NpcClanHarvestDrop.class, NpcClanHarvestDrop::new))
                .append(new KeyedCodec<>("OwnerClanId", Codec.STRING),
                        (c, v) -> c.ownerClanId = v != null ? v : "",
                        c -> c.ownerClanId)
                .add()
                .append(new KeyedCodec<>("CreditedOnFirstItem", Codec.INTEGER),
                        (c, v) -> c.creditedOnFirstItem = Math.max(0, v), c -> c.creditedOnFirstItem)
                .add()
                .build();
    }
}
