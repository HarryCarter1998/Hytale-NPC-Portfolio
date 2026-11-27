package npc;

import javax.annotation.Nonnull;
import org.joml.Vector3d;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.modules.entity.component.ModelComponent;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.SensorBase;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;
import com.hypixel.hytale.server.npc.sensorinfo.PositionProvider;

import npc.builders.BuilderSensorCRGathererTarget;

/**
 * Feeds a gatherer's harvest-block target into stock {@code Seek} body motion while the
 * gatherer is in {@link NpcClanGatherer.Job#SEEKING}. The {@code Hunting} variant matches animal
 * jobs only and keeps chasing the live animal position even mid-swing.
 */
public final class SensorCRGathererTarget extends SensorBase {
    private final PositionProvider positionProvider = new PositionProvider();
    private final boolean hunting;

    public SensorCRGathererTarget(@Nonnull BuilderSensorCRGathererTarget builder,
                                        @Nonnull BuilderSupport support) {
        super(builder);
        this.hunting = builder.isHunting();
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
        NpcClanGatherer gatherer = store.getComponent(ref, NpcClanGatherer.getComponentType());
        if (gatherer != null && gatherer.getWaterExit() != null && hunting) {
            positionProvider.clear();
            return false;
        }
        if (gatherer != null && gatherer.getWaterExit() != null && !hunting) {
            Vector3d exit = gatherer.getWaterExit();
            positionProvider.setTarget(exit.x, exit.y, exit.z);
            return true;
        }
        if (gatherer != null && gatherer.getGateExit() != null) {
            // Leaving our own walls first: the plain seek walks to the gate exit, hunts wait.
            if (hunting) {
                positionProvider.clear();
                return false;
            }
            Vector3d exit = gatherer.getGateExit();
            positionProvider.setTarget(exit.x, exit.y, exit.z);
            return true;
        }
        if (gatherer != null && gatherer.isReturningHome() && !hunting) {
            positionProvider.setTarget(gatherer.getHomeX(), gatherer.getHomeY(), gatherer.getHomeZ());
            return true;
        }
        if (gatherer == null || gatherer.isIdle() || (gatherer.getAnimalTarget() != null) != hunting) {
            positionProvider.clear();
            return false;
        }
        if (hunting) {
            // Live animal position for Seek; HeadMotion Watch looks at this point, so raise it to the
            // animal's eye height (Watch only adds that for provider entity targets, which we lack).
            var animal = gatherer.getAnimalTarget();
            var animalTransform = animal != null && animal.isValid()
                    && !store.getArchetype(animal).contains(DeathComponent.getComponentType())
                    ? store.getComponent(animal, TransformComponent.getComponentType()) : null;
            if (animalTransform == null) {
                positionProvider.clear();
                return false;
            }
            var p = animalTransform.getPosition();
            positionProvider.setTarget(p.x, p.y + ModelComponent.getEyeHeight(animal, store), p.z);
            return true;
        }
        if (gatherer.getJob() == NpcClanGatherer.Job.HARVESTING) {
            var transform = store.getComponent(ref, TransformComponent.getComponentType());
            if (transform == null) return false;
            var pos = transform.getPosition();
            positionProvider.setTarget(pos.x, pos.y, pos.z);
            return true;
        }
        if (gatherer.getStand() != null) {
            Vector3d stand = gatherer.getStand();
            positionProvider.setTarget(stand.x, stand.y, stand.z);
            return true;
        }
        positionProvider.setTarget(
                gatherer.targetCenterX(),
                gatherer.targetCenterY(),
                gatherer.targetCenterZ());
        return true;
    }

    @Override
    public InfoProvider getSensorInfo() {
        return positionProvider;
    }
}
