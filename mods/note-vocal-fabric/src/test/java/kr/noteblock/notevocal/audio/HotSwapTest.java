package kr.noteblock.notevocal.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import kr.noteblock.notevocal.api.AudioHost.NativeVoice;
import kr.noteblock.notevocal.engine.CheckAudio;
import kr.noteblock.notevocal.engine.VocalEngine;
import kr.noteblock.notevocal.voice.Quality;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import org.junit.jupiter.api.Test;

/**
 * A module swap in the middle of a song, at the audio level: engine A sings and is taken off (its last block faded to zero by the device thread), engine B
 * starts on the same open device and the same native voices (the host's pool) and sings the next notes. What the device received must have no jump, no gap
 * longer than a few blocks, and no new voices built for B.
 */
class HotSwapTest {
    /** A sine voice with a short attack and release (what a real voice does), so the only possible click is one the swap makes. */
    static final class SineVoice implements NativeVoice {
        double phase, hz = 440;
        float level, target;
        boolean on;

        public void setParams(float male, float female, float child, float vibratoCents, float vibratoHz, float breathy, float ring, float volume) {
        }

        public int noteOn(String text, float midi, float velocity, boolean legato, boolean melisma, float bendIn, float bendOut) {
            hz = 440 * Math.pow(2, (midi - 69) / 12.0);
            target = velocity;
            on = true;
            return 0;
        }

        public int noteOff() {
            target = 0;
            return 0;
        }

        public int render(float[] out, int frames) {
            for (int i = 0; i < frames; i++) {
                level += (target - level) * 0.01f; // ~2 ms attack and release
                out[i] = (float) Math.sin(phase) * level * 0.5f;
                phase += 2 * Math.PI * hz / 48000;
            }
            return frames;
        }

        public boolean idle() {
            return !on || (target == 0 && level < 0.001f);
        }
    }

    static final class FakeBackend implements NativeBackend {
        final AtomicInteger created = new AtomicInteger(), freed = new AtomicInteger();

        public NativeVoice create(int rate, int os) {
            created.incrementAndGet();
            return new SineVoice();
        }

        public void free(NativeVoice v) {
            freed.incrementAndGet();
        }

        public void prepare(String s) {
        }

        public String fingerprint() {
            return "fake";
        }

        public void loadEnglish(byte[] t) {
        }

        public boolean englishLoaded() {
            return false;
        }

        public String word(String t, int lang) {
            return "";
        }
    }

    static final class Capture implements AudioSink {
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
    }

    private static void waitFor(java.util.function.BooleanSupplier c, String what) throws InterruptedException {
        long end = System.nanoTime() + 5_000_000_000L;
        while (!c.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("timed out: " + what);
            Thread.sleep(5);
        }
    }

    private static double rms(float[] b) {
        double s = 0;
        for (int i = 0; i < b.length; i += 2) s += b[i] * b[i];
        return Math.sqrt(s / (b.length / 2));
    }

    @Test
    void aSwapMidNoteLeavesNoClickNoLongGapAndBuildsNoNewVoice() throws Exception {
        FakeBackend backend = new FakeBackend();
        Capture sink = new Capture();
        AudioCore core = CheckAudio.core(backend, sink);
        VoiceParams p = VoiceParams.DEFAULT;
        VocalData d = new VocalData("라", 1, VocalData.LEGATO, 0, 0, 0, false);
        VocalEngine a = CheckAudio.engineOn(core, 2, Quality.LIGHT);
        a.setListener(new VocalEngine.Listener(0, 0, 0, 1, 0));
        a.sing(1, p, d, 60, null, 1, 0);
        a.sing(1, p, d, 64, null, 2, 0); // a second legato note: the voice glides
        waitFor(() -> sink.blocks.size() > 40 && rms(sink.blocks.getLast()) > 0.1, "engine A is singing");
        int cut = sink.blocks.size();
        a.close();
        int afterClose = sink.blocks.size();
        VocalEngine b = CheckAudio.engineOn(core, 2, Quality.LIGHT);
        b.setListener(new VocalEngine.Listener(0, 0, 0, 1, 0));
        b.sing(1, p, d, 67, null, 3, 0);
        waitFor(() -> sink.blocks.size() > afterClose + 60 && rms(sink.blocks.getLast()) > 0.1, "engine B is singing");
        b.close();
        core.close();

        assertEquals(2, backend.created.get(), "engine B took the voices engine A gave back instead of building new ones");
        assertEquals(2, backend.freed.get(), "and they were freed once, when the core closed");
        // the device's mono signal over the whole run
        List<float[]> blocks;
        synchronized (sink.blocks) {
            blocks = new ArrayList<>(sink.blocks);
        }
        double worstStep = 0, previous = 0;
        for (float[] block : blocks) {
            for (int i = 0; i < block.length; i += 2) {
                worstStep = Math.max(worstStep, Math.abs(block[i] - previous));
                previous = block[i];
            }
        }
        // a 440 Hz sine of amplitude 0.45 moves 0.03 per sample at most; 3x that is the most any glide, attack or fade may add
        assertTrue(worstStep < 0.1, "no step in the stream: the worst sample-to-sample jump was " + worstStep);
        // the fade of the last block of A: it ends at (nearly) zero and the block before it did not
        float[] last = blocks.get(cut - 1 < blocks.size() ? Math.max(0, afterClose - 1) : 0);
        assertTrue(Math.abs(last[last.length - 2]) < 0.05, "engine A's last block is faded to zero: " + last[last.length - 2]);
        // no gap: blocks that are silent between the last block of A and the first loud block of B
        int firstB = afterClose;
        while (firstB < blocks.size() && rms(blocks.get(firstB)) < 0.02) firstB++;
        assertTrue(firstB - afterClose <= 6, "engine B is audible within about 6 blocks (" + (firstB - afterClose) + " silent blocks)");
        assertFalse(blocks.isEmpty());
    }

    @Test
    void anEngineThatIsIdleHandsOverWithoutWritingABlock() throws Exception {
        FakeBackend backend = new FakeBackend();
        Capture sink = new Capture();
        AudioCore core = CheckAudio.core(backend, sink);
        VocalEngine a = CheckAudio.engineOn(core, 1, Quality.LIGHT);
        Thread.sleep(60);
        a.close();
        assertEquals(0, sink.blocks.size(), "nothing sounded, so nothing was written");
        VocalEngine b = CheckAudio.engineOn(core, 1, Quality.LIGHT);
        assertEquals(1, backend.created.get(), "the voice came from the pool");
        b.close();
        core.close();
    }
}
