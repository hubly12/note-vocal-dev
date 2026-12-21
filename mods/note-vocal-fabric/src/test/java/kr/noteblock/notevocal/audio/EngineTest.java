package kr.noteblock.notevocal.audio;

import kr.noteblock.notevocal.engine.CheckAudio;
import kr.noteblock.notevocal.engine.VocalEngine;
import kr.noteblock.notevocal.engine.Synth;
import kr.noteblock.notevocal.voice.Quality;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import kr.noteblock.notevocal.engine.VocalEngine.Listener;
import kr.noteblock.notevocal.engine.VocalEngine.Position;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** The voice pool and mixer with a fake synth (a sine) and a capturing sink; the real DLL when present. */
class EngineTest {
    static final VoiceParams P = VoiceParams.DEFAULT;

    /** A sine voice that records what the engine asked of it. */
    static class FakeSynth implements Synth {
        final List<String> log = new CopyOnWriteArrayList<>();
        boolean on, released;
        double phase, hz;
        float level;

        public void setParams(VoiceParams p) {
            log.add("params");
        }

        public int noteOn(String s, float midi, float v, boolean legato, boolean melisma, float bi, float bo) {
            log.add((legato ? "glide " : "on ") + s + " " + midi);
            on = true;
            released = false;
            hz = 440 * Math.pow(2, (midi - 69) / 12.0);
            level = v;
            return 0;
        }

        public int noteOff() {
            log.add("off");
            released = true;
            return 0;
        }

        public int render(float[] out, int frames) {
            for (int i = 0; i < frames; i++) {
                out[i] = on ? (float) Math.sin(phase) * level * 0.5f : 0f;
                phase += 2 * Math.PI * hz / 48000;
                if (released) level *= 0.995f;
            }
            return frames;
        }

        public boolean idle() {
            return !on || (released && level < 0.001f);
        }

        public void close() {
        }
    }

    /** Collects what the mixer wrote; paces like a device would. */
    static class CaptureSink implements AudioSink {
        final List<float[]> blocks = Collections.synchronizedList(new ArrayList<>());

        public int sampleRate() {
            return 48000;
        }

        public void write(float[] in, int frames) {
            blocks.add(java.util.Arrays.copyOf(in, frames * 2));
            LockSupport.parkNanos(frames * 1_000_000_000L / 48000 / 2);
        }

        public void resumed() {
        }

        public double queuedMs() {
            return 0;
        }

        public void close() {
        }

        double peak(int channel) {
            double p = 0;
            synchronized (blocks) {
                for (float[] b : blocks) for (int i = channel; i < b.length; i += 2) p = Math.max(p, Math.abs(b[i]));
            }
            return p;
        }
    }

    private static final class Rig {
        final List<FakeSynth> synths = new CopyOnWriteArrayList<>();
        final CaptureSink sink = new CaptureSink();
        final VocalEngine engine;

        Rig(int pool) {
            engine = CheckAudio.engine((rate, os) -> {
                FakeSynth s = new FakeSynth();
                synths.add(s);
                return s;
            }, sink, pool, Quality.LIGHT);
        }
    }

    private static void waitFor(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(5);
    }

    static VocalData d(int voice, int mode, int ms) {
        return new VocalData("라", voice, mode, ms, 0, 0, false);
    }

    @Test
    void legatoNoteGlidesAndFixedNoteIsReleasedOnTime() throws Exception {
        Rig r = new Rig(2);
        try (r.engine) {
            r.engine.sing(1, P, d(1, 0, 0), 60, null, 1, 0);
            waitFor(() -> !r.synths.getFirst().log.isEmpty(), 1000);
            r.engine.sing(1, P, d(1, 0, 0), 62, null, 2, 0);
            waitFor(() -> r.synths.getFirst().log.size() >= 3, 1000);
            assertEquals(List.of("params", "on 라 60.0", "glide 라 62.0"), r.synths.getFirst().log);
            r.engine.sing(2, P, d(2, 2, 100), 64, null, 3, 0);
            long t0 = System.nanoTime();
            waitFor(() -> r.synths.get(1).log.contains("off"), 1500);
            double ms = (System.nanoTime() - t0) / 1e6;
            assertTrue(r.synths.get(1).log.contains("off"));
            assertEquals(100, ms, 100, "a 100 ms note is released after about 100 ms");
        }
    }

    @Test
    void sameVoiceNeverUsesTwoEnginesAndAFullPoolStealsTheOldest() throws Exception {
        Rig r = new Rig(2);
        try (r.engine) {
            r.engine.sing(1, P, d(1, 0, 0), 60, null, 1, 0);
            Thread.sleep(40);
            r.engine.sing(2, P, d(2, 0, 0), 62, null, 2, 0);
            Thread.sleep(40);
            r.engine.sing(3, P, d(3, 0, 0), 64, null, 3, 0); // the pool is full: voice 1 (started first) is taken over
            waitFor(() -> r.synths.get(0).log.stream().filter(s -> s.startsWith("on")).count() == 2, 1000);
            assertEquals(List.of("params", "on 라 60.0", "on 라 64.0"), r.synths.get(0).log, "the same parameters are not sent again");
            assertEquals(List.of("params", "on 라 62.0"), r.synths.get(1).log, "voice 2 kept its engine");
            // voice 3 now glides on the engine it took, not on a third one
            r.engine.sing(3, P, d(3, 0, 0), 65, null, 4, 0);
            waitFor(() -> r.synths.get(0).log.size() >= 4, 1000);
            assertTrue(r.synths.get(0).log.getLast().startsWith("glide"));
        }
    }

    @Test
    void transposeIsAppliedToThePitch() throws Exception {
        Rig r = new Rig(1);
        try (r.engine) {
            VoiceParams up = new VoiceParams(0, 1, 0, 0, 0, 0, 0, 1, 12);
            r.engine.sing(5, up, d(5, 0, 0), 60, null, 1, 0);
            waitFor(() -> r.synths.getFirst().log.size() >= 2, 1000);
            assertEquals("on 라 72.0", r.synths.getFirst().log.get(1));
        }
    }

    @Test
    void positionedSoundFadesWithDistancePansAndStopsBeyondRange() throws Exception {
        for (double[] c : new double[][] {{10, 0, 0}, {-10, 0, 0}, {60, 0, 0}, {24, 0, 0}}) {
            Rig r = new Rig(1);
            try (r.engine) {
                r.engine.setListener(new Listener(0, 0, 0, 1, 0)); // right ear points to +x
                r.engine.sing(1, P, d(1, 0, 0), 69, new Position(c[0], c[1], c[2]), 1, 0);
                Thread.sleep(150);
                double l = r.sink.peak(0), rr = r.sink.peak(1);
                if (c[0] == 60) {
                    assertEquals(0, l + rr, 1e-6, "beyond 48 blocks nothing is heard");
                } else if (c[0] == 10) {
                    assertTrue(rr > l * 4, "a block on the right is louder in the right ear: " + l + " / " + rr);
                } else if (c[0] == -10) {
                    assertTrue(l > rr * 4, "a block on the left is louder in the left ear");
                } else {
                    // 24 blocks away on the right: linear fade to half, then pan to nearly right-only
                    Rig near = new Rig(1);
                    try (near.engine) {
                        near.engine.setListener(new Listener(0, 0, 0, 1, 0));
                        near.engine.sing(1, P, d(1, 0, 0), 69, new Position(2, 0, 0), 1, 0);
                        Thread.sleep(150);
                        double ratio = rr / near.sink.peak(1);
                        assertEquals(0.5 / 0.96, ratio, 0.08, "linear fade like a note block: " + ratio);
                    }
                }
            }
        }
    }

    @Test
    void masterVolumeScalesAndPreviewIsCentred() throws Exception {
        Rig r = new Rig(1);
        try (r.engine) {
            r.engine.setMaster(0.5f);
            r.engine.sing(-1, P, d(1, 0, 0), 69, null, 1, 0);
            Thread.sleep(150);
            double l = r.sink.peak(0), rr = r.sink.peak(1);
            assertEquals(l, rr, 1e-6, "a preview has no position: both ears alike");
            assertEquals(0.9 * 0.5 * 0.5 * Math.sqrt(0.5), l, 0.02);
        }
    }

    @Test
    void delayedPreviewNotesStartLaterAndLatencyIsReported() throws Exception {
        Rig r = new Rig(1);
        List<Double> latency = new CopyOnWriteArrayList<>();
        try (r.engine) {
            r.engine.onLatency(latency::add);
            r.engine.sing(-1, P, d(1, 2, 50), 60, null, 1, 0);
            r.engine.sing(-1, P, d(1, 2, 50), 62, null, 2, 200);
            Thread.sleep(80);
            assertTrue(r.synths.getFirst().log.stream().noneMatch(s -> s.contains("62")), "the delayed note has not started yet: " + r.synths.getFirst().log);
            waitFor(() -> r.synths.getFirst().log.stream().anyMatch(s -> s.contains("62")), 1000);
            assertTrue(r.synths.getFirst().log.stream().anyMatch(s -> s.contains("62")));
            assertFalse(latency.isEmpty());
            assertTrue(latency.getFirst() < 40, "request to first audible block: " + latency.getFirst() + " ms");
        }
    }

    @Test
    void stopAllReleasesEveryVoice() throws Exception {
        Rig r = new Rig(2);
        try (r.engine) {
            r.engine.sing(1, P, d(1, 0, 0), 60, null, 1, 0);
            r.engine.sing(2, P, d(2, 0, 0), 62, null, 1, 0);
            Thread.sleep(60);
            r.engine.stopAll();
            waitFor(() -> r.synths.stream().allMatch(s -> s.log.contains("off")), 1000);
            assertTrue(r.synths.stream().allMatch(s -> s.log.contains("off")));
        }
    }

    /**
     * Latency through the real sound device with the master volume at 0 (nothing is heard): from the sing request to the block
     * that carries it, plus what the device queue holds. The vanilla note sound starts at the same moment from the same
     * packet, so this is the time the mod adds to it (target 60 ms).
     */
    @Test
    void deviceLatencyStaysUnderSixtyMilliseconds() throws Exception {
        String dll = System.getProperty("notevocal.dll");
        Assumptions.assumeTrue(dll != null && Files.isRegularFile(Path.of(dll)), "no native DLL built");
        DeviceSink sink;
        try {
            sink = new DeviceSink(48000, 30);
        } catch (Exception | Error e) {
            Assumptions.abort("no sound device: " + e);
            return;
        }
        NativeLibrary lib = NativeLibrary.open(Path.of(dll));
        List<Double> ms = new CopyOnWriteArrayList<>();
        try (VocalEngine e = CheckAudio.engine(lib, sink, 2, Quality.LIGHT)) {
            e.setMaster(0f);
            e.onLatency(ms::add);
            for (int i = 0; i < 8; i++) {
                e.sing(1 + i % 2, P, new VocalData("라", 1 + i % 2, 2, 300, 0, 0, false), 60 + i, new Position(3, 0, 0), i, 0);
                Thread.sleep(450);
            }
        }
        List<Double> sorted = new ArrayList<>(ms);
        Collections.sort(sorted);
        System.out.printf("device latency over %d notes: median %.1f ms, max %.1f ms%n", sorted.size(),
            sorted.get(sorted.size() / 2), sorted.getLast());
        assertTrue(sorted.size() >= 6, "most notes reported a latency");
        // The median is the claim; a single late block happens when the PC is busy with other work (a build, another game), so the maximum is only printed.
        assertTrue(sorted.get(sorted.size() / 2) < 60, "median added latency " + sorted.get(sorted.size() / 2) + " ms");
    }

    /** The real native engine, when the DLL has been built: a Korean syllable becomes audible audio, in a WAV. */
    @Test
    void realNativeEngineSingsAKoreanSyllable() throws Exception {
        String dll = System.getProperty("notevocal.dll");
        Assumptions.assumeTrue(dll != null && Files.isRegularFile(Path.of(dll)), "no native DLL built");
        NativeLibrary lib = NativeLibrary.open(Path.of(dll));
        Path wav = Files.createTempFile("notevocal-test", ".wav");
        try {
            AtomicInteger blocks = new AtomicInteger();
            WavSink sink = new WavSink(wav, 48000);
            try (VocalEngine e = CheckAudio.engine(lib, sink, 2, Quality.LIGHT)) {
                e.onLatency(ms -> blocks.incrementAndGet());
                e.sing(1, P, new VocalData("학", 1, 2, 500, 0, 0, false), 67, null, 1, 0);
                Thread.sleep(900);
                assertTrue(blocks.get() >= 1, "the native voice produced sound");
                assertEquals(0, e.errorCount());
            }
            byte[] bytes = Files.readAllBytes(wav);
            assertTrue(bytes.length > 44 + 48000 * 4 / 2, "about a second of audio was recorded");
            int peak = 0;
            for (int i = 44; i + 1 < bytes.length; i += 2) peak = Math.max(peak, Math.abs((short) ((bytes[i] & 0xFF) | (bytes[i + 1] << 8))));
            assertTrue(peak > 1000, "audible: peak " + peak);
        } finally {
            Files.deleteIfExists(wav);
        }
    }

    /** A synth whose every note restarts from phase 0, so taking a sounding voice over makes a jump unless the engine smooths it. */
    static class RestartingSynth extends FakeSynth {
        @Override
        public int noteOn(String s, float midi, float v, boolean legato, boolean melisma, float bi, float bo) {
            phase = 0;
            return super.noteOn(s, midi, v, legato, melisma, bi, bo);
        }
    }

    @Test
    void aVoiceTakenOverWhileItSoundsIsFadedNotCutAtANonZeroSample() throws Exception {
        CaptureSink sink = new CaptureSink();
        try (VocalEngine e = CheckAudio.engine((rate, os) -> new RestartingSynth(), sink, 1, Quality.LIGHT)) {
            e.setListener(new Listener(0, 0, 0, 1, 0));
            e.sing(1, P, d(1, VocalData.DETACHED, 0), 64.5f, new Position(0, 0, 0), 1, 0);
            Thread.sleep(250);
            e.sing(2, P, d(2, VocalData.DETACHED, 0), 64.5f, new Position(0, 0, 0), 2, 0); // one slot: voice 2 takes voice 1's over
            Thread.sleep(250);
        }
        double worst = 0;
        float prev = 0;
        boolean started = false;
        synchronized (sink.blocks) {
            for (float[] b : sink.blocks) {
                for (int i = 0; i < b.length; i += 2) {
                    if (started) worst = Math.max(worst, Math.abs(b[i] - prev));
                    prev = b[i];
                    started |= Math.abs(b[i]) > 0.1;
                }
            }
        }
        assertTrue(worst < 0.12, "no jump bigger than the signal's own steps (a hard cut at this pitch is about 0.4): " + worst);
    }
}
