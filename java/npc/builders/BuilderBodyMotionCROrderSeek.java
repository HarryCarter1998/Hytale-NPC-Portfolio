package npc.builders;

import javax.annotation.Nonnull;

import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;

import config.ContestedRealmsConfig;

public final class BuilderBodyMotionCROrderSeek extends BuilderBodyMotionCRSeekBase {

    @Override
    public double getSlowDownDistance(@Nonnull BuilderSupport support) {
        return ContestedRealmsConfig.get().clanUnitOrderSlowDownDistance();
    }
}
