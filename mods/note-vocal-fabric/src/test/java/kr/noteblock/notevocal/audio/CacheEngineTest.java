package kr.noteblock.notevocal.audio;

import kr.noteblock.notevocal.engine.CheckAudio;
import kr.noteblock.notevocal.engine.VocalEngine;
import kr.noteblock.notevocal.voice.Quality;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.audio.EngineTest.CaptureSink;
import kr.noteblock.notevocal.audio.EngineTest.FakeSynth;
import kr.noteblock.notevocal.engine.VocalEngine.Position;
import kr.noteblock.notevocal.cache.ClipStore;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The engine with the cache: a note is computed live the first time and played from its clip afterwards. */
class CacheEngineTest {
    @TempDir
    Path dir;

    private static void waitFor(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(5);
    }

    private static final Position POS = new Position(0, 0, 0);

    @Test
    void aFixedNoteIsRecordedThenPlayedFromTheCacheWithoutTheSynth() throws Exception {
        List<FakeSynth> synths = new CopyOnWriteArrayList<>();
        CaptureSink sink = new CaptureSink();
        try (ClipStore store = CheckAudio.store(dir, 64L << 20, 4L << 20);
             VocalEngine e = CheckAudio.engine((rate, os) -> {
                 FakeSynth s = new FakeSynth();
                 synths.add(s);
                 return s;
             }, sink, 1, Quality.LIGHT)) {
            e.setCache(store, "fake");
            e.setLeadSkipMs(0);
            VocalData d = new VocalData("라", 1, VocalData.FIXED, 120, 0, 0, false);
            e.sing(1, VoiceParams.DEFAULT, d, 60, POS, 1, 0);
            waitFor(() -> e.cacheCounters().get("recorded") == 1, 3000);
            assertEquals(1, e.cacheCounters().get("recorded"));
            assertEquals(1, e.cacheCounters().get("live"));
            int before = synths.getFirst().log.size();
            sink.blocks.clear();
            e.sing(1, VoiceParams.DEFAULT, d, 60, POS, 2, 0);
            waitFor(() -> sink.peak(0) > 0.01, 2000);
            assertEquals(1, e.cacheCounters().get("fromCache"));
            assertEquals(before, synths.getFirst().log.size(), "the synth was not asked for the replayed note");
            assertTrue(sink.peak(0) > 0.1, "the clip is audible");
            e.sing(1, VoiceParams.DEFAULT, d, 62, POS, 3, 0);
            waitFor(() -> e.cacheCounters().get("live") == 2, 2000);
            assertEquals(2, e.cacheCounters().get("live"), "another pitch is another clip");
        }
    }

    @Test
    void aPreviewWithoutAPositionIsNeverCached() throws Exception {
        try (ClipStore store = CheckAudio.store(dir, 64L << 20, 4L << 20);
             VocalEngine e = CheckAudio.engine((r, o) -> new FakeSynth(), new CaptureSink(), 1, Quality.LIGHT)) {
            e.setCache(store, "fake");
            e.sing(1, VoiceParams.DEFAULT, new VocalData("라", 1, VocalData.FIXED, 100, 0, 0, false), 60, null, 1, 0);
            Thread.sleep(400);
            assertEquals(0, e.cacheCounters().get("recorded"));
            assertEquals(0, store.files());
        }
    }

    @Test
    void cacheOffNeverRecords() throws Exception {
        try (VocalEngine e = CheckAudio.engine((r, o) -> new FakeSynth(), new CaptureSink(), 1, Quality.LIGHT)) {
            VocalData d = new VocalData("라", 1, VocalData.FIXED, 60, 0, 0, false);
            e.sing(1, VoiceParams.DEFAULT, d, 60, POS, 1, 0);
            Thread.sleep(300);
            assertEquals(0, e.cacheCounters().get("recorded"));
            assertEquals(0, e.cacheCounters().get("fromCache"));
        }
    }

    @Test
    void anOpenEndedNoteIsPlayedFromTheCacheOnceItWasHeldBefore() throws Exception {
        CaptureSink sink = new CaptureSink();
        try (ClipStore store = CheckAudio.store(dir, 64L << 20, 4L << 20);
             VocalEngine e = CheckAudio.engine((r, o) -> new FakeSynth(), sink, 1, Quality.LIGHT)) {
            e.setCache(store, "fake");
            e.setLeadSkipMs(0);
            VocalData a = new VocalData("라", 1, VocalData.DETACHED, 0, 0, 0, false);
            VocalData b = new VocalData("마", 1, VocalData.DETACHED, 0, 0, 0, false);
            // slow enough that a loaded machine (a parallel test run) does not make the recorded holds shorter than the ones asked for
            for (int round = 0; round < 4; round++) {
                e.sing(1, VoiceParams.DEFAULT, a, 60, POS, round * 2, 0);
                Thread.sleep(400);
                e.sing(1, VoiceParams.DEFAULT, b, 62, POS, round * 2 + 1, 0);
                Thread.sleep(400);
            }
            waitFor(() -> e.cacheCounters().get("fromCache") >= 2, 5000);
            assertTrue(e.cacheCounters().get("fromCache") >= 2, "later rounds come from the cache: " + e.cacheCounters());
            assertTrue(e.cacheCounters().get("recorded") <= 4, "each note was recorded about once: " + e.cacheCounters());
        }
    }
}
