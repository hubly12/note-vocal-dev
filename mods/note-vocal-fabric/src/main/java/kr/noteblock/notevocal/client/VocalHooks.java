package kr.noteblock.notevocal.client;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

/**
 * What the game's sound engine tells the mod: every sound that starts passes {@link #onSound} (called by the loader's sound mixin).
 * A note block's sound sits exactly at the block's centre; that is how plays are told from other sounds, both to mute the
 * instrument of a block that sings and to hear the song for the 녹음 mode.
 */
public final class VocalHooks {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("notevocal");
    /** Ticks after a {@code sing} within which the same block's instrument sound is muted (contract: 2). */
    private static final int MUTE_TICKS = 2;
    private static final Map<Long, Long> recentSing = new HashMap<>();
    static long tick;
    /** Plays of note blocks the instrument of which was muted, for the checks. */
    static int mutedCount;

    private VocalHooks() {
    }

    static int singCount;

    static void sang(long pos) {
        singCount++;
        recentSing.put(pos, tick);
    }

    static void tick(Minecraft mc) {
        tick++;
        if (tick % 40 == 0) {
            Iterator<Long> it = recentSing.values().iterator();
            while (it.hasNext()) if (tick - it.next() > 20) it.remove();
        }
    }

    static void reset() {
        recentSing.clear();
        NowSinging.clear();
    }

    /** Returns true to cancel the sound. {@code pitch} is the pitch the note block sound was created with. */
    static boolean onSound(SoundInstance sound, float pitch) {
        try {
            return handle(sound, pitch);
        } catch (RuntimeException e) {
            LOG.warn("NoteVocal sound hook failed", e);
            return false;
        }
    }

    private static boolean handle(SoundInstance sound, float pitch) {
        if (!VocalState.helloed && !SongSession.active()) return false;
        double x = sound.getX(), y = sound.getY(), z = sound.getZ();
        if (!centred(x) || !centred(y) || !centred(z)) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return false;
        BlockPos pos = BlockPos.containing(x, y, z);
        if (!mc.level.getBlockState(pos).is(Blocks.NOTE_BLOCK)) return false;
        long key = pos.asLong();
        if (SheetState.listening) SheetState.heard(key);
        SongSession session = SongSession.current();
        if (session != null) {
            session.heard(key, pitch);
        }
        Long at = recentSing.get(key);
        if (VocalSettings.muteInstrument && at != null && tick - at <= MUTE_TICKS) {
            mutedCount++;
            return true;
        }
        return false;
    }

    private static boolean centred(double v) {
        double f = v - Math.floor(v);
        return Math.abs(f - 0.5) < 0.002;
    }
}
