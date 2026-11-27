package npc;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.SensorBase;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;
import com.hypixel.hytale.server.npc.sensorinfo.PositionProvider;

import model.Node;
import model.PlacedStructureEntry;
import npc.builders.BuilderSensorCRGateCombatTarget;
import service.GateDoorService;
import service.RealmInstance;
import service.PluginContext;
import service.NodeService;
import service.BuildingService;

/**
 * Exposes the gate position as a target so gate-battering units can use vanilla
 * {@code MaintainDistance} + {@code Aim}. Melee units get the point on the door beside their own
 * strike spot (from the hold order), so a crowd spreads across the door instead of stacking on
 * the opening centre; ranged units keep the opening centre their formation packs around.
 */
public final class SensorCRGateCombatTarget extends SensorBase {
    private final GatePositionProvider positionProvider = new GatePositionProvider();

    public SensorCRGateCombatTarget(@Nonnull BuilderSensorCRGateCombatTarget builder,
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
        Vector3d gateTarget = resolveGateTarget(store, ref, order);
        if (gateTarget == null) {
            positionProvider.clear();
            return false;
        }
        positionProvider.setTarget(gateTarget);
        return true;
    }

    @Nullable
    private static Vector3d resolveGateTarget(@Nonnull Store<EntityStore> store,
                                              @Nonnull Ref<EntityStore> ref,
                                              @Nonnull UnitTravelOrder order) {
        PluginContext ctx = PluginContext.get();
        if (ctx == null) {
            return null;
        }
        java.util.UUID targetNodeId = order.getTargetNodeUuid();
        if (targetNodeId == null) {
            return null;
        }
        var entityStore = store.getExternalData();
        RealmInstance realm = entityStore != null ? ctx.getGameState().realmForWorld(entityStore.getWorld()) : null;
        Node node = realm != null ? NodeService.getNodeById(realm, targetNodeId).orElse(null) : null;
        if (node == null || node.getNodeId() == null) {
            return null;
        }
        TransformComponent transform = store.getComponent(ref, TransformComponent.getComponentType());
        if (transform == null) {
            return null;
        }
        GateDoorService gates = ctx.getGameState().getGateDoorService();
        GateDoorService.GateTarget liveGate = gates.nearestLiveGateTarget(node, transform.getPosition());
        if (liveGate == null) {
            return null;
        }
        PlacedStructureEntry placement = BuildingService.getGatePlacement(
                realm, node.getNodeId(), liveGate.placementDx(), liveGate.placementDz());
        if (placement == null) {
            return null;
        }
        ClanUnit unit = store.getComponent(ref, ClanUnit.getComponentType());
        ClanUnit.UnitKind kind = unit != null ? unit.getUnitKind() : null;
        if (kind == ClanUnit.UnitKind.WARRIOR || kind == ClanUnit.UnitKind.BRUTE) {
            return GateDoorService.gateMeleeHoldTarget(node, placement, order.getTargetPosition());
        }
        return GateDoorService.gatePosition(node, placement);
    }

    @Override
    public InfoProvider getSensorInfo() {
        return positionProvider;
    }

    private static final class GatePositionProvider extends PositionProvider {
        private Vector3d target;

        @Override
        public void clear() {
            super.clear();
            target = null;
        }

        public void setTarget(@Nonnull Vector3d target) {
            this.target = target;
        }

        @Override
        public boolean hasPosition() {
            return target != null;
        }

        @Override
        public boolean providePosition(@Nonnull Vector3d result) {
            if (target == null) {
                return false;
            }
            result.set(target.x, target.y, target.z);
            return true;
        }
    }
}
