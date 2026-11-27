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

import npc.builders.BuilderSensorCRRangedNavHold;
import service.SiegeOrderPredicates;
import util.combat.ClanUnitNav;
import util.combat.RangedShotEval;

/**
 * True when a ranged clan unit has a living lock but cannot shoot, and should hold rather than
 * Chase. Guard-stance units always hold while the shot is not ready (they only ever leave their
 * post through Java guard peek). Aggressive units hold only after nav has given up (closed gate).
 */
public final class SensorCRRangedNavHold extends SensorBase {
    private final EntityPositionProvider positionProvider = new EntityPositionProvider();

    public SensorCRRangedNavHold(@Nonnull BuilderSensorCRRangedNavHold builder,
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
        // TTL-cached: sensors fire per NPC per sense; the director and fire path probe the
        // same pairs, so share one raycast per window instead of three.
        com.hypixel.hytale.server.core.entity.UUIDComponent fromUuid =
                store.getComponent(ref, com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType());
        com.hypixel.hytale.server.core.entity.UUIDComponent toUuid =
                store.getComponent(target, com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType());
        boolean ready = (fromUuid == null || toUuid == null)
                ? RangedShotEval.shotReady(store, ref, target, clanUnit.getUnitKind())
                : util.combat.CombatLosCache.shotReadyCached(store, ref, fromUuid.getUuid(),
                        target, toUuid.getUuid(), clanUnit.getUnitKind());
        if (ready) {
            positionProvider.clear();
            return false;
        }
        UnitTravelOrder order = store.getComponent(ref, UnitTravelOrder.getComponentType());
        boolean ignoreHold = SiegeOrderPredicates.isSiegeOrder(order);
        if (clanUnit.isHoldPost() && !ignoreHold) {
            // Guard stance and no clear shot (this sensor only runs on a not-ready shot): stay at
            // post. Falling through to Chase let vanilla pathfinding walk guards down stairs and
            // walls after targets they could not shoot. Java peek is the only allowed roam.
            return positionProvider.setTarget(target, store) != null;
        }
        if (!ClanUnitNav.seekFailed(store, ref)) {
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
