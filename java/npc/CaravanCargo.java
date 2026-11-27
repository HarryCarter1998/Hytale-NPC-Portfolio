package npc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import config.ItemIds;

public final class CaravanCargo implements Component<EntityStore> {
    public static final int BASE_CAPACITY = 400;
    /** @deprecated Use {@link #getMaxCapacity()} per caravan. */
    @Deprecated
    public static final int CAPACITY = BASE_CAPACITY;

    @Nonnull
    public static final BuilderCodec<CaravanCargo> CODEC;

    public static ComponentType<EntityStore, CaravanCargo> COMPONENT_TYPE;

    @Nonnull
    private String ownerClanId = "";
    /** Field party this caravan belongs to ("" when unaffiliated). */
    @Nonnull
    private String partyId = "";
    private int maxCapacity = BASE_CAPACITY;
    /** Stables speed bonus (Caravan Speed). 1 is no bonus. Realm pace multiplies this. */
    private double speedMultiplier = 1.0;
    /** Catch-up sprint from the march blob. Not saved; 1 when the caravan is not straggling. */
    private transient double marchSpeedFactor = 1.0;
    /**
     * Stables levels (0-4): Caravan Speed picks the animal, Capacity the wagon, Training Time the
     * driver. They follow the owner clan's stronghold Stables up and down, with the speed multiplier
     * and max capacity ({@code service.CaravanStablesSync}, D16). Caravans saved before the rebuild
     * load at 0 and are corrected on their first sync.
     */
    private int speedLevel;
    private int capacityLevel;
    private int trainingLevel;
    /**
     * Not saved: a dev spawn with explicit levels keeps them until a restart instead of following
     * the Stables, so a look can be checked at any level.
     */
    private transient boolean levelsPinned;
    private int crops;
    private int metal;
    private int wood;
    private int meat;
    /**
     * The resources carried, in the order they were first loaded, as {@link CaravanLook.Resource}
     * names joined by commas. The first stands behind the driver's bench and later ones further
     * back. Caravans saved before this load without it and order their piles by resource.
     */
    @Nonnull
    private String loadOrder = "";
    /** Outpost this cargo was last loaded from; used to attribute NPC deliveries. */
    @Nonnull
    private String loadedFromNodeId = "";

    public CaravanCargo() {
    }

    @Nonnull
    public static ComponentType<EntityStore, CaravanCargo> getComponentType() {
        return COMPONENT_TYPE;
    }

    public boolean hasOwnerClan() {
        return ownerClanId != null && !ownerClanId.isBlank();
    }

    public UUID getOwnerClanUuid() {
        if (!hasOwnerClan()) {
            return null;
        }
        try {
            return UUID.fromString(ownerClanId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public void setOwnerClanUuid(UUID clanId) {
        this.ownerClanId = clanId != null ? clanId.toString() : "";
    }

    @Nonnull
    public String getOwnerClanId() {
        return ownerClanId;
    }

    public void setOwnerClanId(@Nonnull String ownerClanId) {
        this.ownerClanId = ownerClanId;
    }

    /** Field party this caravan belongs to, or null when unaffiliated. */
    @Nullable
    public UUID getPartyUuid() {
        if (partyId == null || partyId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(partyId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public void setPartyUuid(@Nullable UUID partyId) {
        this.partyId = partyId != null ? partyId.toString() : "";
    }

    public boolean isInParty() {
        return getPartyUuid() != null;
    }

    public int getMaxCapacity() {
        return maxCapacity > 0 ? maxCapacity : BASE_CAPACITY;
    }

    public double getSpeedMultiplier() {
        return speedMultiplier > 0.0 ? speedMultiplier : 1.0;
    }

    public void setSpeedMultiplier(double speedMultiplier) {
        this.speedMultiplier = speedMultiplier > 0.0 ? speedMultiplier : 1.0;
    }

    public double getMarchSpeedFactor() {
        return marchSpeedFactor > 0.0 ? marchSpeedFactor : 1.0;
    }

    public void setMarchSpeedFactor(double marchSpeedFactor) {
        this.marchSpeedFactor = marchSpeedFactor > 0.0 ? marchSpeedFactor : 1.0;
    }

    public void setMaxCapacity(int maxCapacity) {
        this.maxCapacity = Math.max(BASE_CAPACITY, maxCapacity);
    }

    public int getSpeedLevel() {
        return CaravanLook.clampLevel(speedLevel);
    }

    public void setSpeedLevel(int speedLevel) {
        this.speedLevel = CaravanLook.clampLevel(speedLevel);
    }

    public int getCapacityLevel() {
        return CaravanLook.clampLevel(capacityLevel);
    }

    public void setCapacityLevel(int capacityLevel) {
        this.capacityLevel = CaravanLook.clampLevel(capacityLevel);
    }

    public int getTrainingLevel() {
        return CaravanLook.clampLevel(trainingLevel);
    }

    public void setTrainingLevel(int trainingLevel) {
        this.trainingLevel = CaravanLook.clampLevel(trainingLevel);
    }

    public boolean isLevelsPinned() {
        return levelsPinned;
    }

    public void setLevelsPinned(boolean levelsPinned) {
        this.levelsPinned = levelsPinned;
    }

    /** True while the load is above the max, after a lower Capacity: nothing more can be loaded. */
    public boolean isOverFull() {
        return total() > getMaxCapacity();
    }

    /**
     * The amount of one resource a load or unload request ends at. Unloading takes exactly what was
     * asked; loading stops at the max, and an over-full caravan (its Capacity went down) loads
     * nothing until it is back under it. Its load is never cut.
     */
    public static int loadTarget(int current, int totalWithoutCurrent, int maxCapacity, int requested) {
        int wanted = Math.max(0, requested);
        if (wanted <= current) {
            return wanted;
        }
        return Math.max(current, Math.min(wanted, maxCapacity - Math.max(0, totalWithoutCurrent)));
    }

    public int getCrops() {
        return crops;
    }

    public void setCrops(int crops) {
        int previous = this.crops;
        this.crops = clampAmount(crops, previous);
        noteLoad(CaravanLook.Resource.CROPS, previous, this.crops);
    }

    public int getMetal() {
        return metal;
    }

    public void setMetal(int metal) {
        int previous = this.metal;
        this.metal = clampAmount(metal, previous);
        noteLoad(CaravanLook.Resource.METAL, previous, this.metal);
    }

    public int getWood() {
        return wood;
    }

    public void setWood(int wood) {
        int previous = this.wood;
        this.wood = clampAmount(wood, previous);
        noteLoad(CaravanLook.Resource.WOOD, previous, this.wood);
    }

    public int getMeat() {
        return meat;
    }

    public void setMeat(int meat) {
        int previous = this.meat;
        this.meat = clampAmount(meat, previous);
        noteLoad(CaravanLook.Resource.MEAT, previous, this.meat);
    }

    public int getAmount(@Nonnull String resourceId) {
        return switch (resourceId) {
            case ItemIds.INGREDIENT_CROPS -> crops;
            case ItemIds.INGREDIENT_METAL -> metal;
            case ItemIds.INGREDIENT_WOOD -> wood;
            case ItemIds.INGREDIENT_MEAT -> meat;
            default -> 0;
        };
    }

    public void setAmount(@Nonnull String resourceId, int amount) {
        switch (resourceId) {
            case ItemIds.INGREDIENT_CROPS -> setCrops(amount);
            case ItemIds.INGREDIENT_METAL -> setMetal(amount);
            case ItemIds.INGREDIENT_WOOD -> setWood(amount);
            case ItemIds.INGREDIENT_MEAT -> setMeat(amount);
            default -> {
            }
        }
    }

    /**
     * The resources carried, first loaded first. A resource joins the end when its amount first
     * rises above zero and leaves when it is emptied, so one loaded again goes to the back. Carried
     * resources an older save has no order for follow in {@link CaravanLook.Resource} order.
     */
    @Nonnull
    public CaravanLook.Resource[] getLoadOrder() {
        return loadOrder(null).toArray(new CaravanLook.Resource[0]);
    }

    /** The saved form of {@link #getLoadOrder()}. */
    @Nonnull
    public String getLoadOrderText() {
        return loadOrder;
    }

    @Nonnull
    private List<CaravanLook.Resource> loadOrder(@Nullable CaravanLook.Resource except) {
        List<CaravanLook.Resource> order = new ArrayList<>(4);
        for (String name : loadOrder.split(",")) {
            for (CaravanLook.Resource resource : CaravanLook.Resource.values()) {
                if (resource.name().equals(name) && resource != except && carried(resource) > 0
                        && !order.contains(resource)) {
                    order.add(resource);
                }
            }
        }
        for (CaravanLook.Resource resource : CaravanLook.Resource.values()) {
            if (resource != except && carried(resource) > 0 && !order.contains(resource)) {
                order.add(resource);
            }
        }
        return order;
    }

    private int carried(@Nonnull CaravanLook.Resource resource) {
        return switch (resource) {
            case WOOD -> wood;
            case CROPS -> crops;
            case METAL -> metal;
            case MEAT -> meat;
        };
    }

    /**
     * Called after a resource's amount changed: keeps its place, or sends a newly loaded one to the
     * back. Newly loaded is judged by the amount, not the saved text: an older save lists nothing,
     * and a carried resource it does not list keeps its place when topped up or partly unloaded.
     */
    private void noteLoad(@Nonnull CaravanLook.Resource resource, int previous, int amount) {
        boolean newlyLoaded = previous <= 0 && amount > 0;
        List<CaravanLook.Resource> order = loadOrder(newlyLoaded ? resource : null);
        if (newlyLoaded) {
            order.add(resource);
        }
        StringBuilder text = new StringBuilder();
        for (CaravanLook.Resource entry : order) {
            if (text.length() > 0) {
                text.append(',');
            }
            text.append(entry.name());
        }
        loadOrder = text.toString();
    }

    public int total() {
        return crops + metal + wood + meat;
    }

    /** Outpost this cargo was last loaded from, or null when unset / emptied. */
    @Nullable
    public UUID getLoadedFromNodeUuid() {
        if (loadedFromNodeId == null || loadedFromNodeId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(loadedFromNodeId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public void setLoadedFromNodeUuid(@Nullable UUID nodeId) {
        this.loadedFromNodeId = nodeId != null ? nodeId.toString() : "";
    }

    @Nonnull
    public Map<String, Integer> asMap() {
        Map<String, Integer> resources = new HashMap<>();
        resources.put(ItemIds.INGREDIENT_CROPS, crops);
        resources.put(ItemIds.INGREDIENT_METAL, metal);
        resources.put(ItemIds.INGREDIENT_WOOD, wood);
        resources.put(ItemIds.INGREDIENT_MEAT, meat);
        return resources;
    }

    @Override
    public Component<EntityStore> clone() {
        CaravanCargo copy = new CaravanCargo();
        copy.ownerClanId = ownerClanId;
        copy.partyId = partyId;
        copy.maxCapacity = maxCapacity;
        copy.speedMultiplier = speedMultiplier;
        copy.speedLevel = speedLevel;
        copy.capacityLevel = capacityLevel;
        copy.trainingLevel = trainingLevel;
        copy.levelsPinned = levelsPinned;
        // The march pace is not copied: the squad pass that set it restores it by the old ref, so a
        // replacement (role change) would keep a stale sprint or crawl; it re-applies within a pass.
        copy.crops = crops;
        copy.metal = metal;
        copy.wood = wood;
        copy.meat = meat;
        copy.loadedFromNodeId = loadedFromNodeId;
        copy.loadOrder = loadOrder;
        return copy;
    }

    private static int levelOrZero(@Nullable Integer value) {
        return value != null ? CaravanLook.clampLevel(value) : 0;
    }

    /**
     * No resource goes above the max, except one already above it (the Capacity went down), which
     * may only shrink: a lower Capacity never destroys cargo.
     */
    private int clampAmount(int amount, int previous) {
        return Math.max(0, Math.min(Math.max(getMaxCapacity(), previous), amount));
    }

    static {
        CODEC = BuilderCodec.builder(CaravanCargo.class, CaravanCargo::new)
                .append(new KeyedCodec<>("OwnerClanId", Codec.STRING),
                        (CaravanCargo component, String value) -> component.ownerClanId = value,
                        CaravanCargo::getOwnerClanId)
                .add()
                .append(new KeyedCodec<>("PartyId", Codec.STRING),
                        (CaravanCargo component, String value) -> component.partyId = value != null ? value : "",
                        (CaravanCargo component) -> component.partyId)
                .add()
                .append(new KeyedCodec<>("MaxCapacity", Codec.INTEGER),
                        (CaravanCargo component, Integer value) -> component.maxCapacity = value,
                        CaravanCargo::getMaxCapacity)
                .add()
                .append(new KeyedCodec<>("SpeedMultiplier", Codec.DOUBLE),
                        (CaravanCargo component, Double value) -> component.speedMultiplier = value,
                        CaravanCargo::getSpeedMultiplier)
                .add()
                .append(new KeyedCodec<>("Crops", Codec.INTEGER),
                        (CaravanCargo component, Integer value) -> component.crops = value,
                        CaravanCargo::getCrops)
                .add()
                .append(new KeyedCodec<>("Metal", Codec.INTEGER),
                        (CaravanCargo component, Integer value) -> component.metal = value,
                        CaravanCargo::getMetal)
                .add()
                .append(new KeyedCodec<>("Wood", Codec.INTEGER),
                        (CaravanCargo component, Integer value) -> component.wood = value,
                        CaravanCargo::getWood)
                .add()
                .append(new KeyedCodec<>("Meat", Codec.INTEGER),
                        (CaravanCargo component, Integer value) -> component.meat = value,
                        CaravanCargo::getMeat)
                .add()
                .append(new KeyedCodec<>("LoadedFromNodeId", Codec.STRING),
                        (CaravanCargo component, String value) -> component.loadedFromNodeId = value != null ? value : "",
                        (CaravanCargo component) -> component.loadedFromNodeId)
                .add()
                .append(new KeyedCodec<>("LoadOrder", Codec.STRING),
                        (CaravanCargo component, String value) -> component.loadOrder = value != null ? value : "",
                        CaravanCargo::getLoadOrderText)
                .add()
                .append(new KeyedCodec<>("SpeedLevel", Codec.INTEGER),
                        (CaravanCargo component, Integer value) -> component.speedLevel = levelOrZero(value),
                        CaravanCargo::getSpeedLevel)
                .add()
                .append(new KeyedCodec<>("CapacityLevel", Codec.INTEGER),
                        (CaravanCargo component, Integer value) -> component.capacityLevel = levelOrZero(value),
                        CaravanCargo::getCapacityLevel)
                .add()
                .append(new KeyedCodec<>("TrainingLevel", Codec.INTEGER),
                        (CaravanCargo component, Integer value) -> component.trainingLevel = levelOrZero(value),
                        CaravanCargo::getTrainingLevel)
                .add()
                .build();
    }
}
