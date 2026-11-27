package npc.builders;

import javax.annotation.Nonnull;
import org.joml.Vector3d;
import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.server.core.modules.entity.component.ModelComponent;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.physics.util.PhysicsMath;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.movement.Steering;
import com.hypixel.hytale.server.npc.movement.controllers.MotionControllerDive;
import com.hypixel.hytale.server.npc.movement.controllers.builders.BuilderMotionControllerDive;
import com.hypixel.hytale.server.npc.role.Role;
import npc.NpcClanGatherer;
import npc.GathererSwimPolicy;
import util.pathfinding.WaterColumn;

public final class MotionControllerCRGathererSwim extends MotionControllerDive {
    private static final double PROBE_SLACK = 0.15;
    /** Relative swim speed toward a selected bank exit. */
    private static final double EXIT_SWIM_SPEED = 0.7;
    /** Blocks per second while hauling out onto a bank. */
    private static final double CLIMB_SPEED = 3.0;
    private boolean executing;

    public MotionControllerCRGathererSwim(BuilderSupport support, BuilderMotionControllerDive builder) {
        super(support, builder);
    }

    @Override
    protected double computeMove(@Nonnull Ref<EntityStore> ref, @Nonnull Role role, @Nonnull Steering steering,
                                 double dt, @Nonnull Vector3d translation, @Nonnull ComponentAccessor<EntityStore> accessor) {
        var transform = accessor.getComponent(ref, TransformComponent.getComponentType());
        var worker = accessor.getComponent(ref, NpcClanGatherer.getComponentType());
        var entityStore = accessor.getExternalData();
        if (transform != null && worker != null && worker.isClimbingBank()) {
            return climbBank(transform.getPosition(), worker.getWaterExit(), steering, dt, translation);
        }
        if (transform != null && entityStore != null) {
            var pos = transform.getPosition();
            double surface = WaterColumn.surfaceYAt(entityStore.getWorld().getChunkStore(), pos.x, pos.y, pos.z);
            // Exit routes are checked at the surface, not at the worker's deeper resting float line.
            boolean recovering = worker != null && worker.getWaterExit() != null;
            double floatDepth = recovering ? GathererSwimPolicy.EXIT_FLOAT_DEPTH
                    : Math.max(0.6, ModelComponent.getEyeHeight(ref, accessor) * 0.8);
            // Dive only steers while water covers feet + swimDepth; probing at the float line itself
            // leaves the worker bobbing across that edge with no horizontal control.
            swimDepth = floatDepth - PROBE_SLACK;
            if (Double.isFinite(surface)) {
                double error = surface - floatDepth - pos.y;
                Vector3d exit = worker != null ? worker.getWaterExit() : null;
                if (exit != null) {
                    // NpcClanSwimSystem only picks exits with a clear straight water corridor, while Dive
                    // path finding rejects the near-surface exit point, so swim straight at it.
                    double dx = exit.x - pos.x, dz = exit.z - pos.z, distance = Math.hypot(dx, dz);
                    double speed = distance > 0.05 && GathererSwimPolicy.readyForSurfaceTravel(pos.y, surface)
                            ? Math.min(EXIT_SWIM_SPEED, distance) / distance : 0.0;
                    steering.setX(dx * speed);
                    steering.setZ(dz * speed);
                    // Seek can supply a facing toward the old job. Dive must turn toward this exit.
                    steering.clearYaw();
                    steering.clearPitch();
                    steering.clearMaxDistance();
                }
                steering.setY(Math.max(-0.4, Math.min(1.0, error * 2.0)));
                // Nothing/at-goal motions may cap all translation at zero; buoyancy is still needed.
                if (Math.abs(error) > 0.05) steering.clearMaxDistance();
            }
        }
        return super.computeMove(ref, role, steering, dt, translation, accessor);
    }

    /**
     * Hauls the worker out like a player: straight up to stand height (solid blocks such as a bridge
     * overhead still stop it), then across onto the bank. NpcClanSwimSystem hands over to Walk there.
     */
    private double climbBank(@Nonnull Vector3d pos, @Nonnull Vector3d bank, @Nonnull Steering steering,
                             double dt, @Nonnull Vector3d translation) {
        double dx = bank.x - pos.x, dz = bank.z - pos.z, distance = Math.hypot(dx, dz);
        double rise = bank.y + GathererSwimPolicy.BANK_CLEARANCE - pos.y;
        if (rise > 0) {
            translation.set(0, Math.min(rise, CLIMB_SPEED * dt), 0);
        } else if (distance > 0.01) {
            double step = Math.min(distance, CLIMB_SPEED * dt) / distance;
            translation.set(dx * step, 0, dz * step);
        } else {
            translation.zero();
        }
        moveSpeed = 0; climbSpeed = 0;
        if (distance > 0.01) steering.setYaw(PhysicsMath.headingFromDirection(dx, dz));
        steering.setPitch(0);
        return dt;
    }

    @Override
    protected double executeMove(@Nonnull Ref<EntityStore> ref, @Nonnull Role role, double dt,
                                 @Nonnull Vector3d translation, @Nonnull ComponentAccessor<EntityStore> accessor) {
        // Steering Dive treats air as a wall to keep fish submerged; a surface swimmer's head is always
        // in air, so every move would stop at t=0. Collide with solid blocks only while moving.
        executing = true;
        try {
            return super.executeMove(ref, role, dt, translation, accessor);
        } finally {
            executing = false;
        }
    }

    @Override
    public boolean canSteer(@Nonnull Ref<EntityStore> ref, @Nonnull ComponentAccessor<EntityStore> accessor) {
        return !executing && super.canSteer(ref, accessor);
    }
}
