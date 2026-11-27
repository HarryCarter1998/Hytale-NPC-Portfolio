package npc;

import java.util.Map;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.protocol.AnimationSlot;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;

/**
 * Round 4 R11 (D24): the L4 flag waves on its own animation slot. Every caravan asset carries a
 * {@value #SET} clip (Looping, Speed 1) that keys only the flag bones, and the server plays it on
 * {@link #SLOT} on every caravan, always, at the asset's speed (the clip pace never scales it,
 * {@code RealmUnitAnimation#MOVING_SETS}). The slot layers over Walk and Idle, so the flag keeps one
 * gentle pace whatever the caravan's speed. Only L4 wagons have a flag; on the others the clip moves
 * bones nothing hangs on.
 *
 * <p>What keeps it playing ({@code CaravanAppearanceSystem} calls {@link #decide} every tick, with
 * {@link State} kept per caravan UUID):
 * <ul>
 *   <li><b>Load, restart, chunk reload:</b> the engine doesn't save the active slot clips, so a
 *       caravan comes back with an empty slot and the clip is played again.</li>
 *   <li><b>Travel-role swap:</b> the entity is re-created with a new Ref but the same UUID; the slot
 *       record travels with it (new viewers get it), and the new animal model triggers a replay.</li>
 *   <li><b>A new look</b> (wagon open or shut, cargo, Speed level, role swap): a model whose
 *       {@link Look} differs may make clients rebuild it, which can restart or drop slot clips, so the
 *       clip is played again, with force, once they have had {@link #REPLAY_DELAY_MS} to take it.</li>
 *   <li><b>Pace or box only</b> (R10's clip pace, which a party march moves often; R5's boxes): the
 *       same look with new clip speeds or boxes is no replay, or every pace step would restart the
 *       loop (D24: one gentle loop).</li>
 *   <li>Anything else that takes the slot is replaced, except a despawn.</li>
 * </ul>
 */
public final class CaravanFlag {
    /** The flag clip's animation set on every caravan asset (rig {@code FLAG_SET}). */
    public static final String SET = "FlagWave";
    public static final AnimationSlot SLOT = AnimationSlot.Status;
    /** How long after a model change the clip is played again, so clients have the new model first. */
    public static final long REPLAY_DELAY_MS = 600L;

    public enum Play {
        /** Leave the slot as it is. */
        NONE,
        /** Put the flag clip on the slot (it shows something else, or nothing). */
        PLAY,
        /** Play it again even though the slot already shows it, restarting it on clients. */
        REPLAY
    }

    /** One caravan's flag bookkeeping; not saved. */
    public static final class State {
        @Nullable
        private Model lastModel;
        @Nullable
        private Look lastLook;
        private long replayAtMs;
        private boolean replayPending;
    }

    /**
     * What a client builds a caravan's rendered model from: the asset, mesh, texture, scale and the
     * chosen attachments. Clip speeds and boxes are left out, so a pace step or a box change is the
     * same look.
     */
    record Look(@Nullable String assetId, @Nullable String mesh, @Nullable String texture, float scale,
                @Nullable Map<String, String> attachments, @Nullable Map<String, String> conditional) {
        @Nonnull
        static Look of(@Nonnull Model model) {
            return new Look(model.getModelAssetId(), model.getModel(), model.getTexture(), model.getScale(),
                    model.getRandomAttachmentIds(), model.getConditionalAttachmentIds());
        }
    }

    private CaravanFlag() {
    }

    /**
     * What to do with the flag slot this tick.
     *
     * @param model      the caravan's live model (every update is a new one; only a new {@link Look},
     *                   or the first model seen, replays the clip)
     * @param hasClip    whether that model carries {@link #SET}
     * @param slotNow    what the slot shows now on the server, or null
     * @param despawning whether the caravan is despawning (the slot then shows its despawn)
     */
    @Nonnull
    public static Play decide(@Nonnull State state, @Nonnull Model model, boolean hasClip, @Nullable String slotNow,
                              boolean despawning, long nowMs) {
        if (model != state.lastModel) {
            state.lastModel = model;
            Look look = Look.of(model);
            if (!look.equals(state.lastLook)) {
                state.lastLook = look;
                state.replayPending = true;
                state.replayAtMs = nowMs + REPLAY_DELAY_MS;
            }
        }
        if (!hasClip || despawning || nowMs < state.replayAtMs) {
            return Play.NONE;
        }
        if (state.replayPending) {
            state.replayPending = false;
            return SET.equals(slotNow) ? Play.REPLAY : Play.PLAY;
        }
        return SET.equals(slotNow) ? Play.NONE : Play.PLAY;
    }
}
