package npc;

import java.util.UUID;

import javax.annotation.Nonnull;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.SensorBase;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.role.support.MarkedEntitySupport;
import com.hypixel.hytale.server.npc.sensorinfo.EntityPositionProvider;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;

import npc.builders.BuilderSensorCRCombatTarget;

/**
 * Replaces vanilla attitude-based detection for Contested Realms clan units. Returns true (and
 * provides the target position) only when the director has written a matching UUID into
 * {@link ClanUnitCombatTarget} <em>and</em> the role {@code LockedTarget} slot. Vanilla Combat
 * re-marking leftover ranged into LockedTarget alone must not keep Combat owning the body.
 */
public final class SensorCRCombatTarget extends SensorBase {
    private final EntityPositionProvider positionProvider = new EntityPositionProvider();

    public SensorCRCombatTarget(@Nonnull BuilderSensorCRCombatTarget builder,
                                       @Nonnull BuilderSupport support) {
        super(builder);
    }

    @Override
    public boolean matches(@Nonnull Ref<EntityStore> ref,
                           @Nonnull ExecutionSupport executionSupport,
                           double dt,
                           @Nonnull Store<EntityStore> store) {
        if (!super.matches(ref, executionSupport, dt, store)) {
            positionProvider.clear();
            return false;
        }
        Ref<EntityStore> target = executionSupport.getMarkedEntitySupport().getMarkedEntityRef(MarkedEntitySupport.DEFAULT_TARGET_SLOT);
        if (target == null || !target.isValid()) {
            positionProvider.clear();
            return false;
        }
        ClanUnitCombatTarget cct = store.getComponent(ref, ClanUnitCombatTarget.getComponentType());
        UUID assigned = cct != null ? cct.getTargetEntityUuid() : null;
        if (assigned == null) {
            positionProvider.clear();
            return false;
        }
        UUIDComponent uuidComponent = store.getComponent(target, UUIDComponent.getComponentType());
        UUID markedUuid = uuidComponent != null ? uuidComponent.getUuid() : null;
        if (!assigned.equals(markedUuid)) {
            positionProvider.clear();
            return false;
        }
        return positionProvider.setTarget(target, store) != null;
    }

    @Override
    public InfoProvider getSensorInfo() {
        return positionProvider;
    }
}
