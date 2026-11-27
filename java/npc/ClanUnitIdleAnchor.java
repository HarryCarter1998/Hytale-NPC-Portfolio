package npc;

import javax.annotation.Nonnull;

import org.joml.Vector3d;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

public final class ClanUnitIdleAnchor implements Component<EntityStore> {

    @Nonnull
    public static final BuilderCodec<ClanUnitIdleAnchor> CODEC;

    public static ComponentType<EntityStore, ClanUnitIdleAnchor> COMPONENT_TYPE;

    private double anchorX;
    private double anchorY;
    private double anchorZ;
    private float defaultYaw;

    public ClanUnitIdleAnchor() {
    }

    public ClanUnitIdleAnchor(double anchorX, double anchorY, double anchorZ, float defaultYaw) {
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.defaultYaw = defaultYaw;
    }

    @Nonnull
    public static ComponentType<EntityStore, ClanUnitIdleAnchor> getComponentType() {
        return COMPONENT_TYPE;
    }

    public void snapFrom(@Nonnull TransformComponent transform) {
        Vector3d position = transform.getPosition();
        this.anchorX = position.x;
        this.anchorY = position.y;
        this.anchorZ = position.z;
        this.defaultYaw = transform.getRotation().y();
    }

    @Nonnull
    public Vector3d getAnchorPosition() {
        return new Vector3d(anchorX, anchorY, anchorZ);
    }

    public float getDefaultYaw() {
        return defaultYaw;
    }

    @Override
    public Component<EntityStore> clone() {
        return new ClanUnitIdleAnchor(anchorX, anchorY, anchorZ, defaultYaw);
    }

    static {
        CODEC = BuilderCodec.builder(ClanUnitIdleAnchor.class, ClanUnitIdleAnchor::new)
                .append(new KeyedCodec<>("AnchorX", Codec.DOUBLE),
                        (ClanUnitIdleAnchor c, Double v) -> c.anchorX = v,
                        c -> c.anchorX)
                .add()
                .append(new KeyedCodec<>("AnchorY", Codec.DOUBLE),
                        (ClanUnitIdleAnchor c, Double v) -> c.anchorY = v,
                        c -> c.anchorY)
                .add()
                .append(new KeyedCodec<>("AnchorZ", Codec.DOUBLE),
                        (ClanUnitIdleAnchor c, Double v) -> c.anchorZ = v,
                        c -> c.anchorZ)
                .add()
                .append(new KeyedCodec<>("DefaultYaw", Codec.FLOAT),
                        (ClanUnitIdleAnchor c, Float v) -> c.defaultYaw = v,
                        ClanUnitIdleAnchor::getDefaultYaw)
                .add()
                .build();
    }
}
