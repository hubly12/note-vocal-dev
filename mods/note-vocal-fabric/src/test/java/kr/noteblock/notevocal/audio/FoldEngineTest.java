package kr.noteblock.notevocal.audio;

import kr.noteblock.notevocal.engine.CheckAudio;
import kr.noteblock.notevocal.engine.VocalEngine;
import kr.noteblock.notevocal.voice.Quality;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The engine applies the fold after the voice's transpose and the phrase rules, and reports an overloaded mixer once. */
class FoldEngineTest {
    private static final VoiceParams FEMALE = VoiceParams.DEFAULT;

    private static void waitFor(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(5);
    }

    @Test
    void foldsAfterTransposeKeepsThePhraseAndCanBeSwitchedOff() throws Exception {
        List<EngineTest.FakeSynth> synths = new CopyOnWriteArrayList<>();
        EngineTest.CaptureSink sink = new EngineTest.CaptureSink();
        try (VocalEngine e = CheckAudio.engine((rate, os) -> {
            EngineTest.FakeSynth s = new EngineTest.FakeSynth();
            synths.add(s);
            return s;
        }, sink, 1, Quality.LIGHT)) {
            e.setAutoFold(true);
            VocalData legato = new VocalData("라", 1, 0, 0, 0, 0, false);
            VoiceParams up = new VoiceParams(0, 1, 0, 0, 0, 0, 0, 1, 12);
            e.sing(1, up, legato, 28, null, 1, 0);  // 28 + 12 = 40 -> 64
            waitFor(() -> synths.getFirst().log.size() >= 2, 1000);
            e.sing(1, up, legato, 31, null, 2, 0);  // 43 -> 67 with the same offset, glided
            waitFor(() -> synths.getFirst().log.size() >= 3, 1000);
            assertEquals(List.of("params", "on 라 64.0", "glide 라 67.0"), synths.getFirst().log);
            e.stopAll();
            Thread.sleep(60);
            e.setAutoFold(false);
            e.sing(1, up, legato, 28, null, 3, 0);
            waitFor(() -> synths.getFirst().log.stream().filter(s -> s.startsWith("on")).count() == 2, 1000);
            assertTrue(synths.getFirst().log.contains("on 라 40.0"), "folding off sings the note as it is: " + synths.getFirst().log);
        }
    }

    @Test
    void anOverloadedMixerIsReportedOnce() throws Exception {
        CaptureSlow sink = new CaptureSlow();
        AtomicInteger calls = new AtomicInteger();
        try (VocalEngine e = CheckAudio.engine((rate, os) -> new EngineTest.FakeSynth() {
            @Override
            public int render(float[] out, int frames) {
                try {
                    Thread.sleep(8); // longer than the 5.3 ms block
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return super.render(out, frames);
            }
        }, sink, 1, Quality.LIGHT)) {
            e.onOverload(calls::incrementAndGet);
            e.sing(1, FEMALE, new VocalData("라", 1, 0, 0, 0, 0, false), 60, null, 1, 0);
            waitFor(() -> calls.get() > 0, 5000);
            Thread.sleep(500);
            assertEquals(1, calls.get());
        }
    }

    /** A sink that does not pace, so only the render time matters. */
    private static final class CaptureSlow implements AudioSink {
        public int sampleRate() {
            return 48000;
        }

        public void write(float[] in, int frames) {
        }

        public void resumed() {
        }

        public double queuedMs() {
            return 0;
        }

        public void close() {
        }
    }
}
