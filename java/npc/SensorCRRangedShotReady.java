package npc;

import javax.annotation.Nonnull;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.SensorBase;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.role.support.MarkedEntitySupport;
import com.hypixel.hytale.server.npc.sensorinfo.EntityPositionProvider;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;

import npc.builders.BuilderSensorCRRangedShotReady;
import util.combat.RangedShotEval;

/**
 * True when a ranged clan unit has a living {@code LockedTarget} inside the horizontal weapon cap
 * with world-ray eye-to-eye LoS. Vanilla 3D {@code AttackDistance} is not used — wall height must
 * not fail the shot when horizontal range is legal.
 */
public final class SensorCRRangedShotReady extends SensorBase {
    private final EntityPositionProvider positionProvider = new EntityPositionProvider();

    public SensorCRRangedShotReady(@Nonnull BuilderSensorCRRangedShotReady builder,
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
        ClanUnit clanUnit = store.getComponent(ref, ClanUnit.getComponentType());
        if (clanUnit == null || !clanUnit.getUnitKind().isRanged()) {
            positionProvider.clear();
            return false;
        }
        Ref<EntityStore> target = executionSupport.getMarkedEntitySupport()
                .getMarkedEntityRef(MarkedEntitySupport.DEFAULT_TARGET_SLOT);
        if (target == null || !target.isValid()) {
            positionProvider.clear();
            return false;
        }
        if (store.getComponent(target, DeathComponent.getComponentType()) != null) {
            positionProvider.clear();
            return false;
        }
        // TTL-cached: shares one raycast per pair per window with the director/fire path.
        com.hypixel.hytale.server.core.entity.UUIDComponent fromUuid =
                store.getComponent(ref, com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType());
        com.hypixel.hytale.server.core.entity.UUIDComponent toUuid =
                store.getComponent(target, com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType());
        boolean ready = (fromUuid == null || toUuid == null)
                ? RangedShotEval.shotReady(store, ref, target, clanUnit.getUnitKind())
                : util.combat.CombatLosCache.shotReadyCached(store, ref, fromUuid.getUuid(),
                        target, toUuid.getUuid(), clanUnit.getUnitKind());
        if (!ready) {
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
