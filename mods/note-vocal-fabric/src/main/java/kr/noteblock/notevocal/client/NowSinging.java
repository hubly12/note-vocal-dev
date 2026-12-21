package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.voice.VocalData;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;

/**
 * Which note blocks are singing right now, for the yellow label. A block sings from its {@code sing} packet until its note ends:
 * the fixed length for a fixed note, the next note of the same voice for legato and detached, and in any case at most
 * {@link #HOLD_MS} (the engine's own hold limit). Primitive maps only: the renderer asks for every label every frame.
 */
final class NowSinging {
    static final long HOLD_MS = 4000;
    private static final long MS = 1_000_000L;

    /** Block position to the nanoTime when its note ends. */
    private static final Long2LongOpenHashMap until = new Long2LongOpenHashMap();
    /** Voice id to the block it sings on now. */
    private static final Int2LongOpenHashMap voiceBlock = new Int2LongOpenHashMap();
    private static long lastPrune;

    private NowSinging() {
    }

    static void sing(long block, VocalData data, long nowNanos) {
        long end = nowNanos + (data.lengthMode() == VocalData.FIXED ? data.lengthMs() : HOLD_MS) * MS;
        if (voiceBlock.containsKey(data.voiceId())) {
            long previous = voiceBlock.get(data.voiceId());
            // the voice moves on: the block it sang before is done (a fixed note that ended earlier stays ended)
            if (previous != block && until.get(previous) > nowNanos) until.put(previous, nowNanos);
        }
        voiceBlock.put(data.voiceId(), block);
        until.put(block, end);
        if (nowNanos - lastPrune > 5_000_000_000L) prune(nowNanos);
    }

    /** True while the block's note sounds. */
    static boolean active(long block, long nowNanos) {
        return until.get(block) > nowNanos;
    }

    static void clear() {
        until.clear();
        voiceBlock.clear();
    }

    private static void prune(long nowNanos) {
        lastPrune = nowNanos;
        until.long2LongEntrySet().removeIf(e -> e.getLongValue() < nowNanos - 10_000L * MS);
    }
}
