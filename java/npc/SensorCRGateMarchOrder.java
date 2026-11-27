package npc;

import javax.annotation.Nonnull;

import org.joml.Vector3d;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.SensorBase;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;
import com.hypixel.hytale.server.npc.sensorinfo.PositionProvider;

import model.Node;
import npc.builders.BuilderSensorCRGateMarchOrder;
import service.GateDoorService;
import service.RealmInstance;
import service.PluginContext;
import util.text.SiegeDirectiveLog;
import service.NodeService;

/**
 * True while a {@code GATE_BATTER} order owns the unit and a closed live gate still
 * blocks the march. Used to suppress vanilla combat overlay during battering — not after
 * the gate is breached.
 */
public final class SensorCRGateMarchOrder extends SensorBase {
    private final PositionProvider positionProvider = new PositionProvider();

    public SensorCRGateMarchOrder(@Nonnull BuilderSensorCRGateMarchOrder builder,
                                         @Nonnull BuilderSupport support) {
        super(builder);
    }

    @Override
    public boolean matches(@Nonnull Ref<EntityStore> ref,
                           @Nonnull com.hypixel.hytale.server.npc.instructions.ExecutionSupport executionSupport,
                           double dt,
                           @Nonnull Store<EntityStore> store) {
        if (!super.matches(ref, executionSupport, dt, store)) {
            positionProvider.clear();
            return false;
        }
        if (store.getComponent(ref, UnitMount.getComponentType()) != null) {
            positionProvider.clear();
            return false;
        }
        UnitTravelOrder order = store.getComponent(ref, UnitTravelOrder.getComponentType());
        if (order == null) {
            positionProvider.clear();
            return false;
        }
        UnitTravelOrder.Action action = order.getAction();
        if (action != UnitTravelOrder.Action.GATE_BATTER) {
            positionProvider.clear();
            return false;
        }
        if (!closedLiveGateBlocksMarch(store, ref, order)) {
            positionProvider.clear();
            return false;
        }
        ClanUnit unit = store.getComponent(ref, ClanUnit.getComponentType());
        com.hypixel.hytale.server.core.entity.UUIDComponent uuid =
                store.getComponent(ref, com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType());
        SiegeDirectiveLog.throttled("GateMarchSensor", uuid != null ? uuid.getUuid() : null,
                unit != null ? unit.getUnitKind() : null, "suppress-combat",
                "order=" + order.getAction().name() + " target=" + SiegeDirectiveLog.fmtPos(order.getTargetPosition()),
                2000L);
        positionProvider.setTarget(order.getTargetPosition());
        return true;
    }

    private static boolean closedLiveGateBlocksMarch(@Nonnull Store<EntityStore> store,
                                                     @Nonnull Ref<EntityStore> ref,
                                                     @Nonnull UnitTravelOrder order) {
        PluginContext ctx = PluginContext.get();
        if (ctx == null) {
            return true;
        }
        TransformComponent transform = store.getComponent(ref, TransformComponent.getComponentType());
        if (transform == null) {
            return true;
        }
        java.util.UUID targetNodeId = order.getTargetNodeUuid();
        if (targetNodeId == null) {
            return true;
        }
        var entityStore = store.getExternalData();
        RealmInstance realm = entityStore != null ? ctx.getGameState().realmForWorld(entityStore.getWorld()) : null;
        Node node = realm != null ? NodeService.getNodeById(realm, targetNodeId).orElse(null) : null;
        if (node == null || node.getNodeId() == null) {
            return true;
        }
        Vector3d pos = transform.getPosition();
        GateDoorService gates = ctx.getGameState().getGateDoorService();
        GateDoorService.GateTarget liveGate = gates.nearestLiveGateTarget(node, pos);
        if (liveGate == null) {
            return false;
        }
        return gates.isGateClosedForSiege(node.getNodeId(), liveGate.placementDx(), liveGate.placementDz());
    }

    @Override
    public InfoProvider getSensorInfo() {
        return positionProvider;
    }
}
