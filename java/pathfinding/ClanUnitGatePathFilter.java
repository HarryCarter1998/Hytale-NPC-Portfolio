package util.pathfinding;

import java.util.UUID;
import java.util.function.Predicate;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3d;

import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.modules.collision.CollisionConfig;

import config.ItemIds;
import model.Node;
import model.PlacedStructureEntry;
import npc.UnitTravelOrder;
import service.BuildingService;
import service.RealmInstance;
import service.GameState;
import service.GateDoorService;
import util.layout.NodeFootprintUtil;
import service.NodeService;

/**
 * Shared A* block filter so clan-unit path queries treat logically breached/open gates as
 * walkable. Open door states keep Solid leaf hitboxes; this filter clears the doorway throat.
 *
 * Native fortifications always retain their real detail collision. An open source entrance
 * remains a usable return route; there is no invisible source-footprint re-entry wall.
 */
public final class ClanUnitGatePathFilter {
    private ClanUnitGatePathFilter() {}

    /**
     * Builds a {@link CollisionConfig} block-collision filter for {@code ownerClanId}.
     * Returns null when the clan id is missing.
     */
    @Nullable
    public static Predicate<CollisionConfig> forClan(
            @Nonnull GameState gs, @Nonnull UUID ownerClanId) {
        return forClan(gs, ownerClanId, null, null);
    }

    /**
     * Same as {@link #forClan(GameState, UUID)}, plus source-gate re-entry blocking for field
     * travel once the unit is already outside the source AABB.
     */
    @Nullable
    public static Predicate<CollisionConfig> forClan(
            @Nonnull GameState gs,
            @Nonnull UUID ownerClanId,
            @Nullable UnitTravelOrder order,
            @Nullable Vector3d unitPos) {
        RealmInstance realm = gs.realmForClanId(ownerClanId);
        return realm != null ? forClan(gs, realm, ownerClanId, order, unitPos) : null;
    }

    /** Realm-scoped variant used by NPC path queries that have already resolved their world. */
    @Nullable
    public static Predicate<CollisionConfig> forClan(
            @Nonnull GameState gs,
            @Nonnull RealmInstance realm,
            @Nonnull UUID ownerClanId,
            @Nullable UnitTravelOrder order,
            @Nullable Vector3d unitPos) {
        return build(gs, realm, ownerClanId, order, unitPos, false);
    }

    /**
     * NPC clan gatherers carry no travel order and only open gates on approach (see
     * {@code GateDoorStateSystem}), so A* must treat their own clan's closed gates as walkable
     * while those gates are not locked by a siege. Without this, a gatherer spawned or returned
     * inside a walled courtyard can never plan a route out.
     */
    @Nullable
    public static Predicate<CollisionConfig> forGatherer(
            @Nonnull GameState gs,
            @Nonnull RealmInstance realm,
            @Nonnull UUID ownerClanId) {
        return build(gs, realm, ownerClanId, null, null, true);
    }

    @Nullable
    private static Predicate<CollisionConfig> build(
            @Nonnull GameState gs,
            @Nonnull RealmInstance realm,
            @Nonnull UUID ownerClanId,
            @Nullable UnitTravelOrder order,
            @Nullable Vector3d unitPos,
            boolean ownGatesOpenOnApproach) {
        // Snapshot passable gate cells once per path query: the old closure re-ran
        // getNodesSnapshot + getGatePlacements + isGatePassable + gateDoorBoundsAround for
        // every A* expanded cell (nodes x gates per cell). Per-cell is now a short list scan.
        GateDoorService gates = gs.getGateDoorService();
        java.util.List<int[]> passableGateCells = new java.util.ArrayList<>();
        if (gates != null) {
            for (Node node : NodeService.getNodesSnapshot(realm)) {
                UUID nodeId = node.getNodeId();
                if (nodeId == null) {
                    continue;
                }
                boolean opensForOwner = ownGatesOpenOnApproach
                        && ownerClanId.equals(node.getOwnerClanId())
                        && !gs.getSiegeService().isUnderSiege(nodeId);
                for (PlacedStructureEntry placement : BuildingService.getGatePlacements(realm, nodeId)) {
                    boolean passable = gates.isGatePassable(nodeId, placement.getDx(), placement.getDz());
                    if (!shouldBypassDoorCollision(placement, passable, opensForOwner)) {
                        continue;
                    }
                    NodeFootprintUtil.FootprintBounds gateBounds =
                            gateDoorBoundsAround(node, placement);
                    passableGateCells.add(new int[]{
                            gateBounds.minBlockX(), gateBounds.maxBlockX(),
                            gateBounds.minBlockZ(), gateBounds.maxBlockZ()});
                }
            }
        }
        return config -> {
            int bx = config.blockX;
            int bz = config.blockZ;
            // Open doors stay Solid (leaf hitboxes). Passable gates are cleared via the
            // snapshot list so A* can use the throat. Re-entry after EXIT stays solid.
            BlockType bt = config.blockType;
            if (bt == null) {
                return true;
            }
            String id = bt.getId();
            if (!ItemIds.isGateDoorBlockId(id)) {
                return true;
            }
            for (int[] cell : passableGateCells) {
                if (bx >= cell[0] && bx <= cell[1] && bz >= cell[2] && bz <= cell[3]) {
                    return false;
                }
            }
            return true;
        };
    }

    /**
     * Whether A* and direct-seek probes should treat {@code placement}'s gate door blocks as
     * non-solid. Open native gates already expose an empty throat in their {@code OpenDoor*}
     * hitboxes while keeping solid swung leaves on either side; bypassing collision on them caused
     * units to steer straight into the open leaves. Closed native gates are only bypassed for
     * owner gatherers that open them on approach. Legacy gates keep the existing passable bypass.
     */
    static boolean shouldBypassDoorCollision(@Nonnull PlacedStructureEntry placement,
                                             boolean passable,
                                             boolean opensForOwner) {
        if (placement.getFortification() != null) {
            return !passable && opensForOwner;
        }
        return opensForOwner || passable;
    }

    /**
     * True when {@code (x, z)} sits in a passable gate throat of {@code node}.
     * Used so {@code EXIT_NODE} does not promote to {@code MOVE} while still in the doorway.
     */
    public static boolean inPassableGateThroat(@Nonnull GameState gs,
                                               @Nonnull Node node,
                                               double x,
                                               double z) {
        UUID nodeId = node.getNodeId();
        if (nodeId == null) {
            return false;
        }
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        GateDoorService gates = gs.getGateDoorService();
        RealmInstance realm = gs.realmForNode(node);
        if (realm == null) {
            return false;
        }
        for (PlacedStructureEntry placement : BuildingService.getGatePlacements(realm, nodeId)) {
            if (gates != null && !gates.isGatePassable(nodeId, placement.getDx(), placement.getDz())) {
                continue;
            }
            NodeFootprintUtil.FootprintBounds throat = gateDoorBoundsAround(node, placement);
            if (bx >= throat.minBlockX() && bx <= throat.maxBlockX()
                    && bz >= throat.minBlockZ() && bz <= throat.maxBlockZ()) {
                return true;
            }
        }
        return false;
    }

    @Nonnull
    private static NodeFootprintUtil.FootprintBounds gateDoorBoundsAround(
            @Nonnull Node node, @Nonnull PlacedStructureEntry placement) {
        if (placement.getFortification() != null) {
            var box = GateDoorService.gateDoorFace(node, placement).worldBox();
            return new NodeFootprintUtil.FootprintBounds((int) Math.floor(box.min.x - .5), (int) Math.ceil(box.max.x + .5),
                    (int) Math.floor(box.min.z - .5), (int) Math.ceil(box.max.z + .5));
        }
        int[] offset = NodeFootprintUtil.rotateHorizontalOffset(2, -1, placement.getRotation());
        int ax = node.getX() + placement.getPrefabAnchorDx() + offset[0];
        int az = node.getZ() + placement.getPrefabAnchorDz() + offset[1];
        return new NodeFootprintUtil.FootprintBounds(ax - 1, ax + 1, az - 1, az + 1);
    }
}
