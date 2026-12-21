package kr.noteblock.notevocal.engine;

import kr.noteblock.notevocal.cache.Clip;
import kr.noteblock.notevocal.cache.ClipKey;
import kr.noteblock.notevocal.cache.ClipStore;
import kr.noteblock.notevocal.api.AudioHost;
import kr.noteblock.notevocal.voice.NoteScheduler;
import kr.noteblock.notevocal.voice.Quality;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.DoubleConsumer;

/**
 * The voice pool and mixer. The loader's device thread calls {@link #render} once per block of {@link #BLOCK} frames; per block it turns queued
 * {@code sing} requests into note starts and releases ({@link NoteScheduler}), lets every active voice render its block (the
 * first on the calling thread, the others on the host's helper threads, in parallel), places each voice at its block (distance fade and
 * pan from the listener) and returns the stereo mix, which the loader hands to the sound device and which paces the loop. The engine owns no thread
 * and no file: when its module is replaced it is faded out over one block ({@link #close}) and its voices go back to the host for the next engine.
 *
 * <p>A voice key is the server's voice id; previews use negative keys. One engine (pool slot) sings one voice at a time:
 * a voice keeps its slot while it sounds, and when all slots are busy a new voice takes the one that started longest ago.
 */
public final class VocalEngine implements AutoCloseable {
    public static final int BLOCK = Integer.getInteger("notevocal.block", 256);
    /** Note-block-like reach: a note block's sound carries 48 blocks (volume 3), fading linearly. */
    public static final double RANGE = 48;
    private static final float VELOCITY = 0.9f;
    private static final float AUDIBLE = 0.004f;

    /** Where a sound comes from; null position = in the head (previews). */
    public record Position(double x, double y, double z) {
    }

    /** Where the player listens from and which way the right ear points (horizontal). */
    public record Listener(double x, double y, double z, double rightX, double rightZ) {
    }

    private record Request(long arrivalNanos, int key, VoiceParams params, VocalData data, float midi, Position pos, long group,
                           double delayMs, boolean stopAll, boolean cancel) {
    }

    private record Due(double dueMs, Request request) {
    }

    /** Smoothed left and right gain of a sound between blocks, and the raw peak of its last block. */
    private static final class Gain {
        float l, r, peak;
    }

    /** The raw output of a note being rendered live, kept to become a cached clip when the note is over. */
    private static final class Recording {
        final ClipKey key;
        final HistKey history;
        float[] data = new float[16384];
        int frames;

        Recording(ClipKey key, HistKey history) {
            this.key = key;
            this.history = history;
        }

        void add(float[] block, int n) {
            if (frames + n > data.length) data = java.util.Arrays.copyOf(data, Math.max(data.length * 2, frames + n));
            System.arraycopy(block, 0, data, frames, n);
            frames += n;
        }
    }

    /** Where a note was heard last held: the block and the note part of the key. */
    private record HistKey(Position pos, String note) {
    }

    /** A cached clip being played back: no engine voice is involved. */
    private static final class ClipVoice {
        final Clip clip;
        final ClipKey key;
        final HistKey history;
        final int voice;
        final Position pos;
        final long probeNanos;
        final Gain gain = new Gain();
        int at, fadeLeft, started, fadeIn, loop, extend;
        boolean probed, fading;

        ClipVoice(Clip clip, ClipKey key, HistKey history, int voice, Position pos, long probeNanos) {
            this.clip = clip;
            this.key = key;
            this.history = history;
            this.voice = voice;
            this.pos = pos;
            this.probeNanos = probeNanos;
        }
    }

    /** What the engine remembers of the last note of each voice, for the cache's keys. */
    private static final class Memo {
        long previousId;
        boolean live = true;
        /** The open-ended note this voice sang last and when it started: the time until the next note is how long it was held. */
        HistKey lastHistory;
        long lastNanos;
    }

    /**
     * The sound of a voice that was taken over while it sounded (voice stealing): its last 512 samples carried on by repeating the last pitch
     * period and faded out in 6 ms, so the new note does not cut it off at a non-zero sample (the "툭").
     */
    private static final class Ghost {
        final float[] out;
        final Position pos;
        final Gain gain = new Gain();
        /** Kept only when the new note really starts with a jump from the old sound: decided on the first block the slot renders. */
        final Slot slot;
        boolean decided;
        int at;

        Ghost(Slot slot, float[] out, Position pos, Gain from) {
            this.slot = slot;
            this.out = out;
            this.pos = pos;
            this.gain.l = from.l;
            this.gain.r = from.r;
        }
    }

    private static final int TAIL = 512, GHOST = 288;
    private final List<Ghost> ghosts = new ArrayList<>();
    private final float[] ghostBlock = new float[BLOCK];

    /** The continuation of {@code tail} (the last samples a slot made) for {@link #GHOST} samples, fading out. */
    private static float[] continuation(float[] tail) {
        // the pitch period: the lag (40..300 samples) at which the tail best repeats itself
        int best = 120;
        double bestScore = -1;
        for (int lag = 40; lag <= 300; lag++) {
            double dot = 0, e1 = 1e-9, e2 = 1e-9;
            for (int i = 320; i < TAIL; i++) {
                dot += tail[i] * tail[i - lag];
                e1 += tail[i] * tail[i];
                e2 += tail[i - lag] * tail[i - lag];
            }
            double score = dot / Math.sqrt(e1 * e2);
            if (score > bestScore) {
                bestScore = score;
                best = lag;
            }
        }
        float[] ext = new float[TAIL + GHOST];
        System.arraycopy(tail, 0, ext, 0, TAIL);
        for (int i = TAIL; i < ext.length; i++) ext[i] = ext[i - best];
        float[] out = new float[GHOST];
        for (int i = 0; i < GHOST; i++) out[i] = ext[TAIL + i] * (float) (0.5 * (1 + Math.cos(Math.PI * i / GHOST)));
        return out;
    }

    private void mixGhosts(Listener l, float volume) {
        for (int i = ghosts.size() - 1; i >= 0; i--) {
            Ghost g = ghosts.get(i);
            int n = Math.min(BLOCK, g.out.length - g.at);
            System.arraycopy(g.out, g.at, ghostBlock, 0, n);
            g.at += n;
            mixMono(ghostBlock, n, g.pos, g.gain, l, volume);
            if (g.at >= g.out.length) ghosts.remove(i);
        }
    }

    private final class Slot {
        final Synth synth;
        /** Oversampling of this voice: 1 (가벼움) or 2 (고품질). */
        final int os;
        final float[] buf = new float[BLOCK];
        // mixer-thread state
        int key = Integer.MIN_VALUE;
        Position pos;
        VoiceParams params;
        boolean active, released;
        double startedMs;
        final Gain gain = new Gain();
        /** The last {@link #TAIL} samples this slot made (raw, mono), for {@link Ghost}. */
        final float[] tail = new float[TAIL];
        boolean tailSounded;
        Recording rec;
        long probeNanos;
        final List<NoteScheduler.Action> commands = new ArrayList<>();
        // set by work(), read by the mixer once the block's tasks are done
        volatile boolean idle = true, failed;
        int rendered;

        Slot(Synth synth, int os) {
            this.synth = synth;
            this.os = os;
        }

        /** Applies the queued commands and renders one block; runs on one thread at a time. */
        void work() {
            try {
                for (NoteScheduler.Action a : commands) {
                    if (a.isRelease()) {
                        synth.noteOff();
                    } else {
                        NoteScheduler.Note n = a.note();
                        if (params != null && !params.equals(appliedParams)) {
                            synth.setParams(params);
                            appliedParams = params;
                        }
                        int rc = synth.noteOn(n.syllable(), n.midi(), VELOCITY, n.legato(), n.melisma(), n.bendInSemitones(), n.bendOutSemitones());
                        if (rc < 0) errors.incrementAndGet();
                    }
                }
                commands.clear();
                rendered = synth.render(buf, BLOCK);
                if (rendered < 0) {
                    errors.incrementAndGet();
                    rendered = 0;
                }
                idle = synth.idle();
            } catch (Throwable t) {
                failed = true;
                rendered = 0;
                idle = true;
                commands.clear();
                lastFailure = t;
            }
        }

        VoiceParams appliedParams;
    }

    private final AudioHost.Output output;
    private final AudioHost.Parallel parallel;
    private final AudioHost.Tasks worker;
    private final int rate;
    private volatile Slot[] slots;
    private final Synth.Factory factory;
    private final Quality quality;
    private final int poolSize;
    private final Object slotLock = new Object();
    /** 0 = no high-quality voices, 1 = being created, 2 = ready (AUTO only). */
    /** Seconds without a note before the high-quality voices are closed ('-Dnotevocal.highIdleSeconds', 5 minutes by default). */
    private final long highIdleNanos = Long.getLong("notevocal.highIdleSeconds", 300) * 1_000_000_000L;
    private volatile int highState;
    private volatile long lastHighNanos = System.nanoTime();
    private volatile java.util.function.BiConsumer<Float, Integer> onQuality;
    private final kr.noteblock.notevocal.voice.QualityPicker picker = new kr.noteblock.notevocal.voice.QualityPicker();
    private final NoteScheduler scheduler = new NoteScheduler();
    private final kr.noteblock.notevocal.voice.PitchFolder folder = new kr.noteblock.notevocal.voice.PitchFolder();
    private final kr.noteblock.notevocal.voice.OverloadMeter meter = new kr.noteblock.notevocal.voice.OverloadMeter();
    private volatile boolean autoFold = false;
    /** The cache of rendered notes, null = every note is computed live. */
    private volatile ClipStore store;
    /** 빠른 시작: a cached note starts this many ms into its clip at most (see {@link #setLeadSkipMs}). */
    private volatile int leadSkipMs = 40;
    private volatile String fingerprint = "";
    private final List<ClipVoice> clips = new ArrayList<>();
    private final Map<Integer, Memo> memos = new HashMap<>();
    private final Map<HistKey, Integer> holds = new HashMap<>();
    private final java.util.concurrent.atomic.AtomicLong clipPlays = new java.util.concurrent.atomic.AtomicLong(),
        livePlays = new java.util.concurrent.atomic.AtomicLong(), recorded = new java.util.concurrent.atomic.AtomicLong(),
        clipShort = new java.util.concurrent.atomic.AtomicLong(),
        missNoKey = new java.util.concurrent.atomic.AtomicLong(), missNoClip = new java.util.concurrent.atomic.AtomicLong(), missShort = new java.util.concurrent.atomic.AtomicLong();
    private volatile Runnable onOverload;
    private final ConcurrentLinkedQueue<Request> queue = new ConcurrentLinkedQueue<>();
    private final PriorityQueue<Due> delayed = new PriorityQueue<>((a, b) -> Double.compare(a.dueMs(), b.dueMs()));
    private final java.util.concurrent.atomic.AtomicLong errors = new java.util.concurrent.atomic.AtomicLong();
    private volatile boolean running = true, closed;
    private final List<Runnable> closeHooks = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AudioHost.Mixer mixerView = new AudioHost.Mixer() {
        @Override
        public boolean render(float[] out) {
            return VocalEngine.this.render(out);
        }

        @Override
        public void written() {
            VocalEngine.this.written();
        }

        @Override
        public boolean fadeOut(float[] out) {
            return VocalEngine.this.fadeOut(out);
        }
    };
    private volatile Listener listener = new Listener(0, 0, 0, 1, 0);
    private volatile float master = 1f;
    private volatile Throwable lastFailure;
    private volatile DoubleConsumer latencyMs;
    private long framesDone;
    private final float[] mix;

    /**
     * @param poolSize concurrent voices (1..4) per engine kind; AUTO keeps a 가벼움 pool and, created in the background and freed
     *                 after 5 minutes without any note, a 고품질 pool
     */
    public VocalEngine(EngineHost host, int poolSize, Quality quality) {
        this.factory = host.synths();
        this.output = host.output();
        this.parallel = host.parallel();
        this.worker = host.worker();
        this.quality = quality;
        this.rate = output.sampleRate();
        if (output.blockFrames() != BLOCK) throw new IllegalStateException("the device renders " + output.blockFrames() + " frames a block, this engine " + BLOCK);
        this.mix = new float[BLOCK * 2];
        this.poolSize = Math.max(1, Math.min(4, poolSize));
        int primaryOs = quality == Quality.HIGH ? 2 : 1;
        Slot[] made = new Slot[this.poolSize];
        try {
            for (int i = 0; i < made.length; i++) made[i] = new Slot(factory.create(rate, primaryOs), primaryOs);
        } catch (RuntimeException e) {
            for (Slot s : made) if (s != null) s.synth.close();
            throw e;
        }
        slots = made;
        if (quality == Quality.AUTO) createHigh();
    }

    /** Makes this engine the one the device renders. Call once, after the settings (cache, fold, listener) are in place. */
    public void start() {
        output.attach(mixerView);
    }

    /** Creates the 고품질 voices on the host's worker (each takes about 0.2 s to warm up unless a replaced engine left some) and adds them to the pool. */
    private void createHigh() {
        highState = 1;
        worker.run(() -> {
            Slot[] added = new Slot[poolSize];
            try {
                for (int i = 0; i < added.length; i++) added[i] = new Slot(factory.create(rate, 2), 2);
            } catch (RuntimeException e) {
                lastFailure = e;
                for (Slot s : added) if (s != null) s.synth.close();
                highState = -1; // no second try this run
                return;
            }
            synchronized (slotLock) {
                if (!running) {
                    for (Slot s : added) s.synth.close();
                    return;
                }
                Slot[] old = slots;
                Slot[] all = java.util.Arrays.copyOf(old, old.length + added.length);
                System.arraycopy(added, 0, all, old.length, added.length);
                slots = all;
                highState = 2;
            }
        });
    }

    /** Mixer thread: the high-quality voices have been idle for a minute, so they are closed (they cost memory, not CPU). */
    private void freeHighIfIdle() {
        if (highState != 2 || System.nanoTime() - lastHighNanos < highIdleNanos) return;
        for (Slot s : slots) if (s.os == 2 && (s.active || !s.commands.isEmpty())) return;
        java.util.List<Slot> keep = new ArrayList<>(), drop = new ArrayList<>();
        synchronized (slotLock) {
            for (Slot s : slots) (s.os == 2 ? drop : keep).add(s);
            slots = keep.toArray(new Slot[0]);
            highState = 0;
        }
        for (Slot s : drop) {
            if (s.key != Integer.MIN_VALUE) scheduler.forget(s.key);
            retire(s);
        }
    }

    private void retire(Slot s) {
        s.synth.discard();
    }

    /** Called on the device thread with the final pitch and the oversampling (1 or 2) of every note that starts. */
    public void onQuality(java.util.function.BiConsumer<Float, Integer> consumer) {
        onQuality = consumer;
    }

    /** The oversampling values of the voices that exist now, for tests and the settings screen. */
    public java.util.List<Integer> voiceKinds() {
        java.util.List<Integer> out = new ArrayList<>();
        for (Slot s : slots) out.add(s.os);
        return out;
    }

    // ----- thread-safe API

    /**
     * Sings a note. {@code key} is the voice id (negative for previews), {@code delayMs} postpones it (preview phrases),
     * {@code group} is the same number for notes of one game tick. The voice's transpose is applied here.
     */
    public void sing(int key, VoiceParams params, VocalData data, float midi, Position pos, long group, double delayMs) {
        queue.add(new Request(System.nanoTime(), key, params, data, midi + params.transpose(), pos, group, delayMs, false, false));
        output.wake();
    }

    /** Releases and silences everything (world change, disconnect). */
    public void stopAll() {
        queue.add(new Request(System.nanoTime(), 0, null, null, 0, null, 0, 0, true, false));
        output.wake();
    }

    /** Drops the notes of {@code key} that are waiting for their delay and releases what it sings (a preview restarting). */
    public void cancel(int key) {
        queue.add(new Request(System.nanoTime(), key, null, null, 0, null, 0, 0, false, true));
        output.wake();
    }

    /**
     * Turns the cache on (with the store and the native library's fingerprint, so another engine never reuses old audio) or off (null).
     * Notes already playing finish as they are.
     */
    public void setCache(ClipStore store, String fingerprint) {
        this.fingerprint = fingerprint == null ? "" : fingerprint;
        this.store = store;
    }

    /**
     * 빠른 시작: the engine takes 40 to 180 ms to build a syllable up to its vowel, and a cached note can start later in its clip, so the vowel lands
     * closer to the beat (singers do the same: the consonant comes before the beat). At most this many ms of a clip are skipped, never more than
     * what leaves 20 ms before the vowel, and only for notes that start fresh (a glide continues the previous note). 0 plays whole clips.
     */
    public void setLeadSkipMs(int ms) {
        leadSkipMs = Math.max(0, Math.min(200, ms));
    }

    /** Notes played from the cache, notes computed live, clips recorded, and clips that ended before their note did. */
    public Map<String, Long> cacheCounters() {
        Map<String, Long> m = new java.util.LinkedHashMap<>();
        m.put("fromCache", clipPlays.get());
        m.put("live", livePlays.get());
        m.put("recorded", recorded.get());
        m.put("clipEndedEarly", clipShort.get());
        m.put("missNoKey", missNoKey.get());
        m.put("missNoClip", missNoClip.get());
        m.put("missTooShort", missShort.get());
        return m;
    }

    /** 음역 자동 맞추기: notes are folded by octaves into the voice's comfortable range (default on). */
    public void setAutoFold(boolean on) {
        autoFold = on;
    }

    /** Called once on the device thread when blocks keep taking longer than their duration to render. */
    public void onOverload(Runnable r) {
        onOverload = r;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** The master volume, 0..1+ (Minecraft's sound category volume times the mod's own). */
    public void setMaster(float v) {
        master = Math.max(0f, v);
    }

    /** Called on the device thread with the milliseconds from a note request to the block that first carries it to the sink. */
    public void onLatency(DoubleConsumer consumer) {
        latencyMs = consumer;
    }

    public long errorCount() {
        return errors.get();
    }

    public Throwable lastFailure() {
        return lastFailure;
    }

    public int poolSize() {
        return slots.length;
    }

    /** Records the final mix (what the device receives) for {@code seconds}; the WAV bytes (16-bit stereo) go to {@code done} on the host's worker. */
    public void record(int seconds, java.util.function.Consumer<byte[]> done) {
        recorder = new Recorder(seconds * rate, done);
    }

    private volatile Recorder recorder;

    private final class Recorder {
        final float[] data;
        final java.util.function.Consumer<byte[]> done;
        final long startNanos = System.nanoTime();
        int frames;

        Recorder(int total, java.util.function.Consumer<byte[]> done) {
            this.data = new float[total * 2];
            this.done = done;
        }

        /** Blocks arrive only while something sounds; the silence between them is padded so the file has the real timeline. */
        void add(float[] block) {
            int total = data.length / 2;
            long expected = (System.nanoTime() - startNanos) * rate / 1_000_000_000L - BLOCK;
            frames = (int) Math.min(total, Math.max(frames, expected));
            int n = Math.min(BLOCK, total - frames);
            System.arraycopy(block, 0, data, frames * 2, n * 2);
            frames += n;
            if (frames >= total) {
                recorder = null;
                java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(44 + total * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                b.put("RIFF".getBytes()).putInt(36 + total * 4).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 2)
                    .putInt(rate).putInt(rate * 4).putShort((short) 4).putShort((short) 16).put("data".getBytes()).putInt(total * 4);
                for (float f : data) b.putShort((short) Math.round(Math.max(-1f, Math.min(1f, f)) * 32767f));
                byte[] wav = b.array();
                worker.run(() -> done.accept(wav));
            }
        }
    }

    /** Runs after {@link #close()}: the test rigs close their device and threads with it. */
    public void onClose(Runnable hook) {
        closeHooks.add(hook);
    }

    /**
     * Takes the engine off the device: the device thread writes one more block of what sounds now, faded to zero over the block (so a replaced module
     * leaves no click), then the voices go back to the host, ready for the next engine.
     */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        output.detach(mixerView);
        synchronized (slotLock) {
            running = false;
        }
        for (Slot s : slots) s.synth.close();
        for (Runnable h : closeHooks) h.run();
    }

    // ----- mixer thread

    private double clockMs() {
        return framesDone * 1000.0 / rate;
    }

    private boolean anyActive() {
        for (Slot s : slots) if (s.active) return true;
        return !clips.isEmpty() || !ghosts.isEmpty();
    }

    /**
     * One block, on the device thread: false when nothing sounds and nothing is due (the device thread then sleeps); otherwise {@code out} holds the
     * stereo block.
     */
    private boolean render(float[] out) {
        if (!running) return false;
        double blockMs = BLOCK * 1000.0 / rate;
        drain();
        if (!anyActive() && delayed.isEmpty()) {
            freeHighIfIdle();
            return false;
        }
        double start = clockMs(), end = start + blockMs;
        for (Due d = delayed.peek(); d != null && d.dueMs() <= end; d = delayed.peek()) {
            delayed.poll();
            start(d.request(), start);
        }
        apply(scheduler.advance(end));
        renderBlock();
        freeHighIfIdle();
        framesDone += BLOCK;
        System.arraycopy(mix, 0, out, 0, BLOCK * 2);
        Recorder r = recorder;
        if (r != null) r.add(out);
        return true;
    }

    /** The last block of a engine that is being taken off: what sounds, no new notes, a linear fade to zero across the block. */
    private boolean fadeOut(float[] out) {
        for (Slot s : slots) s.commands.removeIf(a -> !a.isRelease());
        boolean any = anyActive();
        if (!any) return false;
        renderBlock();
        for (int i = 0; i < BLOCK; i++) {
            float g = 1f - (i + 1f) / BLOCK;
            out[2 * i] = mix[2 * i] * g;
            out[2 * i + 1] = mix[2 * i + 1] * g;
        }
        pendingProbe = null;
        return true;
    }

    private List<Slot> pendingProbe;

    /** The device queued the block {@link #render} made (maybe after waiting for room): the latency of the notes that first sound in it. */
    private void written() {
        List<Slot> work = pendingProbe;
        pendingProbe = null;
        if (work == null) return;
        DoubleConsumer consumer = latencyMs;
        long now = System.nanoTime();
        for (Slot s : work) {
            if (s.probeNanos != 0 && s.gain.peak > AUDIBLE) {
                if (consumer != null) consumer.accept((now - s.probeNanos) / 1e6 + output.queuedMs());
                s.probeNanos = 0;
            }
        }
        for (int i = 0; i < clips.size(); i++) {
            ClipVoice c = clips.get(i);
            if (c.probeNanos != 0 && c.gain.peak > AUDIBLE && !c.probed) {
                c.probed = true;
                if (consumer != null) consumer.accept((now - c.probeNanos) / 1e6 + output.queuedMs());
            }
        }
    }

    private void drain() {
        for (Request r; (r = queue.poll()) != null; ) {
            final Request req = r;
            if (r.cancel()) {
                delayed.removeIf(d -> d.request().key() == req.key());
                apply(scheduler.release(r.key(), clockMs()));
            } else if (r.stopAll()) {
                delayed.clear();
                folder.clear();
                picker.clear();
                clips.clear();
                ghosts.clear();
                memos.clear();
                for (Slot s : slots) s.rec = null;
                apply(scheduler.releaseAll(clockMs()));
                for (Slot s : slots) {
                    scheduler.forget(s.key);
                    s.key = Integer.MIN_VALUE;
                }
            } else if (r.delayMs() > 0) {
                delayed.add(new Due(clockMs() + r.delayMs(), r));
            } else {
                start(r, clockMs());
            }
        }
    }

    private void start(Request r, double nowMs) {
        apply(scheduler.advance(nowMs));
        Slot[] pool = slots;
        boolean glide = scheduler.wouldGlide(r.key(), r.data().lengthMode(), r.group());
        Slot current = null;
        for (Slot s : pool) if (s.key == r.key()) current = s;
        ClipVoice playing = null;
        for (ClipVoice c : clips) if (c.voice == r.key()) playing = c;
        // the pitch the note is asked for (transpose applied, nothing folded) decides the engine of a new phrase
        boolean wantHigh = switch (quality) {
            case HIGH -> true;
            case LIGHT -> false;
            case AUTO -> picker.choose(r.key(), r.midi(), glide && (current != null || playing != null), current != null ? current.os == 2 : playing != null && playing.key.os() == 2, r.params());
        };
        // any note keeps the high pool alive and brings it back after it was freed, so the first high phrase after a quiet spell is rarely the one that waits for it
        lastHighNanos = System.nanoTime();
        if (quality == Quality.AUTO && highState == 0) createHigh();
        float midi = r.midi();
        if (autoFold) midi = folder.fold(r.key(), midi, glide, r.params());
        int os = wantHigh ? 2 : 1;
        if (current != null && glide) os = current.os;
        else if (playing != null && glide) os = playing.key.os();
        var report = onQuality;
        ClipStore cache = store;
        Memo memo = memos.computeIfAbsent(r.key(), k -> new Memo());
        long arrived = r.arrivalNanos() != 0 ? r.arrivalNanos() : System.nanoTime();
        if (memo.lastHistory != null) holds.put(memo.lastHistory, (int) Math.min(NoteScheduler.HOLD_MAX_MS, (arrived - memo.lastNanos) / 1_000_000));
        memo.lastHistory = null;
        // ----- the cache: a note that has been heard before is played from its clip
        ClipKey key = null;
        HistKey history = null;
        if (cache != null && r.pos() != null) {
            long previous = glide ? memo.previousId : 0;
            if (!glide || memo.previousId != 0) {
                key = ClipKey.of(fingerprint, rate, os, r.data(), midi, r.params(), VELOCITY, previous);
                history = new HistKey(r.pos(), key.note());
                Integer expected = holds.get(history);
                if (!key.fixed()) {
                    memo.lastHistory = history;
                    memo.lastNanos = arrived;
                }
                {
                    Clip clip = cache.memory(key);
                    // a clip of an open-ended note serves any hold up to its own length: usable when it is as long as this note was held last time (unknown: the length it was recorded with)
                    if (clip == null) missNoClip.incrementAndGet();
                    else if (!key.fixed() && !((expected == null || clip.frames() * 1000L / rate + 10 + (clip.cut() && !key.glides() ? leadSkipMs : 0) >= expected))) {
                        missShort.incrementAndGet();
                    }
                    if (clip != null && (key.fixed() || expected == null || clip.frames() * 1000L / rate + 10 + (clip.cut() && !key.glides() ? leadSkipMs : 0) >= expected)) {
                        if (report != null) report.accept(midi, os);
                        playClip(r, clip, key, history, nowMs);
                        memo.previousId = key.id();
                        memo.live = false;
                        scheduler.sing(r.key(), r.data(), midi, nowMs, r.group());
                        return;
                    }
                }
                cache.warm(key.note());
            }
        }
        if (cache != null && key == null) missNoKey.incrementAndGet();
        // ----- live
        if (playing != null) supersede(playing);
        Slot slot = slotFor(pool, r.key(), os, glide && current != null);
        boolean heldGlide = glide && slot == current && memo.live;
        if (slot != current && glide) glide = false;
        slot.params = r.params();
        slot.pos = r.pos();
        slot.probeNanos = r.arrivalNanos();
        finishRecording(slot, true);
        if (cache != null && key != null && (key.glides() == heldGlide)) {
            // recordable: a glide only when the engine really held the previous note, otherwise the live sound is not the glide the key stands for
            //: the key says everything that decides how this note sounds
            slot.rec = new Recording(key, history);
        }
        if (report != null) report.accept(midi, slot.os);
        livePlays.incrementAndGet();
        memo.previousId = key != null ? key.id() : 0;
        memo.live = true;
        List<NoteScheduler.Action> actions = scheduler.sing(r.key(), r.data(), midi, nowMs, r.group());
        apply(actions);
    }

    private void playClip(Request r, Clip clip, ClipKey key, HistKey history, double nowMs) {
        for (ClipVoice c : new ArrayList<>(clips)) if (c.voice == r.key()) supersede(c);
        // a live voice of this key is let go: the new note is not its to sing
        for (Slot s : slots) {
            if (s.key != r.key()) continue;
            finishRecording(s, true);
            if (s.active) {
                s.commands.add(new NoteScheduler.Action(nowMs, r.key(), null));
                s.released = true;
            }
            s.key = Integer.MIN_VALUE;
        }
        if (clips.size() >= 24) clips.remove(0);
        ClipVoice voice = new ClipVoice(clip, key, history, r.key(), r.pos(), r.arrivalNanos());
        if (!key.glides() && leadSkipMs > 0) {
            int skip = Math.min(leadSkipMs * rate / 1000, Math.max(0, clip.vowelFrames() - rate / 50));
            if (skip > 0 && skip < clip.frames() - rate / 10) {
                voice.at = skip;
                voice.started = skip;
                voice.fadeIn = rate / 330; // 3 ms
                if (clip.cut()) {
                    // the clip now runs out `skip` early, before the next note takes the voice: its last steady stretch (a whole number of
                    // periods of the pitch) goes round again to fill the time
                    double period = rate / (440.0 * Math.pow(2, (key.midi() - 69) / 12.0));
                    voice.loop = (int) Math.min(clip.frames() / 2, Math.max(1, Math.round(period * Math.max(1, Math.round(rate * 0.015 / period)))));
                    voice.extend = skip;
                }
            }
        }
        clips.add(voice);
        clipPlays.incrementAndGet();
    }

    /** The next note takes the voice: the clip fades out, and how long it was held is remembered for the next time. */
    private void supersede(ClipVoice c) {
        if (c.fading) return;
        c.fading = true;
        c.fadeLeft = 240;
    }

    /** The recording of a slot's note is over: it becomes a clip when it is whole enough. */
    private void finishRecording(Slot s, boolean cut) {
        Recording r = s.rec;
        s.rec = null;
        ClipStore cache = store;
        if (r == null || cache == null || r.frames < rate / 50 || r.frames > rate * 10) return;
        int heldMs = (int) Math.round(r.frames * 1000.0 / rate);
        ClipKey key = r.key;
        if (key.fixed() && cut && heldMs < key.hold() * 0.98) return; // cut before the note's own length was sung: not the note
        Clip existing = cache.memory(key);
        if (existing != null && existing.frames() >= r.frames - rate / 50) return;
        cache.put(key, new Clip(Clip.toPcm(r.data, r.frames), cut));
        recorded.incrementAndGet();
    }

    /**
     * The voice of {@code key} when it glides, or when it already is of the wanted kind; otherwise a free voice of that kind (the
     * one that started longest ago when all are busy), falling back to the other kind while the wanted pool does not exist yet.
     * A voice of the other kind that sang the key is released and left to fade out.
     */
    private Slot slotFor(Slot[] pool, int key, int wantOs, boolean glide) {
        Slot own = null, free = null, oldest = null;
        boolean anyOfKind = false;
        for (Slot s : pool) if (s.os == wantOs) anyOfKind = true;
        for (Slot s : pool) {
            if (s.key == key) own = s;
        }
        if (own != null && (glide || own.os == wantOs || !anyOfKind)) return own;
        for (Slot s : pool) {
            if (anyOfKind && s.os != wantOs) continue;
            if (s == own) continue;
            if (!s.active && free == null) free = s;
            if (oldest == null || s.startedMs < oldest.startedMs) oldest = s;
        }
        Slot take = free != null ? free : oldest;
        // a voice taken over while it sounds does not stop dead: its tail is carried on and faded
        if (take.active && take.tailSounded && take.key != Integer.MIN_VALUE && take.key != key) {
            ghosts.add(new Ghost(take, continuation(take.tail), take.pos, take.gain));
            if (ghosts.size() > 8) ghosts.remove(0);
        }
        if (own != null) {
            // the phrase moves to another engine: the old voice finishes its note (note_off) and no longer belongs to the key
            if (own.active) {
                own.commands.add(new NoteScheduler.Action(clockMs(), key, null));
                own.released = true;
            }
            own.key = Integer.MIN_VALUE;
            scheduler.forget(key);
        }
        if (take.key != Integer.MIN_VALUE && take.key != key) scheduler.forget(take.key);
        take.key = key;
        take.startedMs = clockMs();
        take.released = false;
        return take;
    }

    private void apply(List<NoteScheduler.Action> actions) {
        for (NoteScheduler.Action a : actions) {
            Slot slot = null;
            for (Slot s : slots) if (s.key == a.voiceId()) slot = s;
            if (slot == null) continue;
            slot.commands.add(a);
            if (a.isRelease()) {
                slot.released = true;
            } else {
                slot.active = true;
                slot.released = false;
                slot.startedMs = a.atMs();
            }
        }
    }

    private void renderBlock() {
        long renderStart = System.nanoTime();
        List<Slot> work = new ArrayList<>(slots.length);
        for (Slot s : slots) if (s.active || !s.commands.isEmpty()) work.add(s);
        if (!work.isEmpty()) {
            Runnable[] tasks = new Runnable[work.size()];
            for (int i = 0; i < tasks.length; i++) tasks[i] = work.get(i)::work;
            parallel.run(tasks);
        }
        java.util.Arrays.fill(mix, 0f);
        Listener l = listener;
        float volume = master;
        for (Slot s : work) {
            if (s.failed) {
                s.failed = false;
                s.active = false;
                s.rec = null;
                continue;
            }
            if (s.rec != null) {
                s.rec.add(s.buf, Math.min(s.rendered, BLOCK));
                if (s.rec.frames > rate * 10) s.rec = null;
            }
            int rendered = Math.min(s.rendered, BLOCK);
            if (rendered > 0) {
                // a taken-over voice: is the new note's first sample a jump from the old sound's last one? Then the faded tail is kept
                for (int gi = ghosts.size() - 1; gi >= 0; gi--) {
                    Ghost g = ghosts.get(gi);
                    if (g.slot != s || g.decided) continue;
                    g.decided = true;
                    double typical = 0;
                    for (int i = TAIL - 64; i < TAIL; i++) typical += Math.abs(s.tail[i] - s.tail[i - 1]);
                    typical /= 64;
                    if (Math.abs(s.buf[0] - s.tail[TAIL - 1]) <= Math.max(0.02, 6 * typical)) ghosts.remove(gi);
                }
                System.arraycopy(s.tail, rendered, s.tail, 0, TAIL - rendered);
                System.arraycopy(s.buf, 0, s.tail, TAIL - rendered, rendered);
                s.tailSounded = true;
            }
            mixMono(s.buf, rendered, s.pos, s.gain, l, volume);
            if (s.released && s.idle) {
                s.active = false;
                finishRecording(s, false);
            }
        }
        mixClips(l, volume);
        mixGhosts(l, volume);
        if (!work.isEmpty() && meter.record((System.nanoTime() - renderStart) / 1e6, BLOCK * 1000.0 / rate)) {
            Runnable r = onOverload;
            if (r != null) r.run();
        }
        pendingProbe = work;
    }

    /** Adds a mono block to the stereo mix with distance fade and pan; records the block's raw peak in {@code g}. */
    private void mixMono(float[] buf, int n, Position pos, Gain g, Listener l, float volume) {
        float peak = 0;
        double gain = 1, pan = 0;
        if (pos != null) {
            double dx = pos.x() - l.x(), dy = pos.y() - l.y(), dz = pos.z() - l.z();
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            gain = Math.max(0, 1 - d / RANGE);
            double dh = Math.hypot(dx, dz);
            pan = dh < 0.5 ? 0 : (dx * l.rightX() + dz * l.rightZ()) / dh;
            pan = Math.max(-1, Math.min(1, pan));
        }
        double angle = (pan + 1) * Math.PI / 4;
        float targetL = (float) (gain * Math.cos(angle)) * volume, targetR = (float) (gain * Math.sin(angle)) * volume;
        float l0 = g.l, r0 = g.r;
        for (int i = 0; i < n; i++) {
            float t = (i + 1f) / BLOCK;
            float v = buf[i];
            mix[2 * i] += v * (l0 + (targetL - l0) * t);
            mix[2 * i + 1] += v * (r0 + (targetR - r0) * t);
            float a = Math.abs(v);
            if (a > peak) peak = a;
        }
        g.l = targetL;
        g.r = targetR;
        g.peak = peak;
    }

    private final float[] clipBlock = new float[BLOCK];

    /** Plays the cached clips of this block: samples to floats, a short fade where a clip was cut or a note took over, then mixed like a voice. */
    private void mixClips(Listener l, float volume) {
        for (int i = clips.size() - 1; i >= 0; i--) {
            ClipVoice c = clips.get(i);
            short[] pcm = c.clip.pcm();
            int length = pcm.length + c.extend;
            int n = Math.min(BLOCK, length - c.at);
            if (n <= 0) {
                if (c.clip.cut() && !c.fading && scheduler.sounding(c.voice)) clipShort.incrementAndGet();
                clips.remove(i);
                continue;
            }
            for (int k = 0; k < n; k++) {
                int at = c.at + k;
                float v;
                if (c.extend > 0 && at >= pcm.length - c.loop) {
                    // the last steady stretch goes round again; the end of each round blends into the samples before the stretch, so that the wrap
                    // (a whole number of nominal periods, not of the real ones: vibrato) is not a step
                    int m = (at - (pcm.length - c.loop)) % c.loop, xf = Math.min(96, c.loop / 2), src = pcm.length - c.loop + m;
                    v = pcm[src] / 32768f;
                    if (m >= c.loop - xf && src - c.loop >= 0) {
                        float w = (m - (c.loop - xf) + 1f) / xf;
                        v = (1 - w) * v + w * (pcm[src - c.loop] / 32768f);
                    }
                } else {
                    v = pcm[at < pcm.length ? at : pcm.length - c.loop + (at - pcm.length) % c.loop] / 32768f;
                }
                if (at - c.started < c.fadeIn) v *= (at - c.started + 1f) / c.fadeIn;
                int fromEnd = length - at;
                if (c.clip.cut() && fromEnd < 240) v *= fromEnd / 240f;
                if (c.fading) {
                    v *= Math.max(0, c.fadeLeft) / 240f;
                    c.fadeLeft--;
                }
                clipBlock[k] = v;
            }
            c.at += n;
            mixMono(clipBlock, n, c.pos, c.gain, l, volume);
            if (c.fading && c.fadeLeft <= 0) clips.remove(i);
        }
    }
}
