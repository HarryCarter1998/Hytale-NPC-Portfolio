package npc;

import javax.annotation.Nonnull;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.SensorBase;
import com.hypixel.hytale.server.npc.corecomponents.builders.BuilderSensorBase;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;
import com.hypixel.hytale.server.npc.sensorinfo.PositionProvider;

/**
 * Provides the gate-facing target while a unit is in the stationary batter phase.
 */
public final class SensorCRGateBatterTarget extends SensorBase {
    private final PositionProvider positionProvider = new PositionProvider();

    public SensorCRGateBatterTarget(@Nonnull BuilderSensorBase builder,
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
        UnitTravelOrder order = store.getComponent(ref, UnitTravelOrder.getComponentType());
        if (order == null || order.getAction() != UnitTravelOrder.Action.GATE_BATTER) {
            positionProvider.clear();
            return false;
        }
        positionProvider.setTarget(order.getTargetPosition());
        return true;
    }

    @Override
    public InfoProvider getSensorInfo() {
        return positionProvider;
    }
}
