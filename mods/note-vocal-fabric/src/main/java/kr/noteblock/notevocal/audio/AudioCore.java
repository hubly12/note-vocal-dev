package kr.noteblock.notevocal.audio;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import kr.noteblock.notevocal.api.AudioHost;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The part of the audio that never changes while the game runs and that a module cannot be given directly: the native library and its voices (kept in
 * a pool, so a replacement module starts with the voices that already sound), the device thread that pulls blocks from the module's {@link Mixer} and
 * hands them to the {@link AudioSink}, the helper threads that render voices in parallel, two task threads and the cache folder.
 * Everything a module does in audio happens inside a call from here.
 */
public final class AudioCore implements AudioHost {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    /** Frames per block; the module's engine uses the same number ({@code -Dnotevocal.block}). */
    public static final int BLOCK = Integer.getInteger("notevocal.block", 256);
    public static final int RATE = 48000;
    private static final int MAX_POOLED = 8;

    /** Opens the device, or the recorder of the development checks. */
    @FunctionalInterface
    public interface SinkFactory {
        AudioSink open(int rate, int bufferMs) throws Exception;
    }

    private volatile NativeBackend backend;
    private volatile String failure;
    /** Calls into the native library hold the read lock; replacing the library takes the write lock, so it is never unloaded under a call. */
    private final java.util.concurrent.locks.ReentrantReadWriteLock nativeLock = new java.util.concurrent.locks.ReentrantReadWriteLock();
    private final SinkFactory sinks;
    private final CacheFiles files;
    private final PooledNatives natives = new PooledNatives();
    private final Out output = new Out();
    private final Helpers helpers = new Helpers();
    private final TaskThread worker = new TaskThread("notevocal-prepare", Thread.NORM_PRIORITY), io = new TaskThread("notevocal-cache", Thread.MIN_PRIORITY);

    /**
     * @param backend the native engine, or null when it could not be loaded ({@code failure} says why)
     */
    public AudioCore(NativeBackend backend, String failure, SinkFactory sinks, CacheFiles files) {
        this.backend = backend;
        this.failure = failure;
        this.sinks = sinks;
        this.files = files;
    }

    @Override
    public boolean available() {
        return backend != null;
    }

    /** The native engine in use. */
    public NativeBackend backend() {
        return backend;
    }

    /**
     * Puts {@code next} in place of the native engine in use: every pooled voice is freed on the old one and new voices will come from {@code next}.
     * No engine may be running (the caller has stopped the module, which fades its voices out and gives them back); returns the old engine, which the caller
     * may now unload. Waits for calls of the worker threads that are still inside the old library.
     */
    public NativeBackend swapBackend(NativeBackend next) {
        nativeLock.writeLock().lock();
        try {
            natives.closeAll();
            NativeBackend old = backend;
            backend = next;
            failure = next == null ? "no native engine" : null;
            return old;
        } finally {
            nativeLock.writeLock().unlock();
        }
    }

    @Override
    public String failure() {
        return failure;
    }

    @Override
    public Natives natives() {
        return natives;
    }

    @Override
    public Output output() {
        return output;
    }

    @Override
    public Tasks worker() {
        return worker;
    }

    @Override
    public Tasks io() {
        return io;
    }

    @Override
    public Parallel parallel() {
        return helpers;
    }

    @Override
    public CacheFiles cacheFiles() {
        return files;
    }

    /** Closes the device, the threads and every pooled voice (game exit, tests). */
    public void close() {
        output.close();
        helpers.stop();
        worker.stop();
        io.stop();
        natives.closeAll();
    }

    // ----- native voices

    /** A voice of the backend with the numbers it was made with, so it can be filed in the pool again. */
    private record Pooled(NativeVoice inner, int rate, int oversampling) implements NativeVoice {
        @Override
        public void setParams(float male, float female, float child, float vibratoCents, float vibratoHz, float breathy, float ring, float volume) {
            inner.setParams(male, female, child, vibratoCents, vibratoHz, breathy, ring, volume);
        }

        @Override
        public int noteOn(String text, float midi, float velocity, boolean legato, boolean melisma, float bendIn, float bendOut) {
            return inner.noteOn(text, midi, velocity, legato, melisma, bendIn, bendOut);
        }

        @Override
        public int noteOff() {
            return inner.noteOff();
        }

        @Override
        public int render(float[] out, int frames) {
            return inner.render(out, frames);
        }

        @Override
        public boolean idle() {
            return inner.idle();
        }
    }

    private final class PooledNatives implements Natives {
        private final Map<Integer, ArrayDeque<Pooled>> pool = new HashMap<>();

        private int key(int rate, int os) {
            return rate * 4 + os;
        }

        @Override
        public NativeVoice acquire(int rate, int oversampling) {
            if (backend == null) throw new IllegalStateException("no native engine: " + failure);
            synchronized (pool) {
                ArrayDeque<Pooled> q = pool.get(key(rate, oversampling));
                if (q != null && !q.isEmpty()) return q.pop();
            }
            nativeLock.readLock().lock();
            try {
                return new Pooled(backend.create(rate, oversampling), rate, oversampling);
            } finally {
                nativeLock.readLock().unlock();
            }
        }

        @Override
        public void release(NativeVoice voice) {
            Pooled p = (Pooled) voice;
            try {
                p.noteOff();
            } catch (RuntimeException e) {
                backend.free(p.inner());
                return;
            }
            synchronized (pool) {
                ArrayDeque<Pooled> q = pool.computeIfAbsent(key(p.rate(), p.oversampling()), x -> new ArrayDeque<>());
                if (q.size() < MAX_POOLED) {
                    q.push(p);
                    return;
                }
            }
            backend.free(p.inner());
        }

        @Override
        public void discard(NativeVoice voice) {
            backend.free(((Pooled) voice).inner());
        }

        @Override
        public void prepare(String syllable) {
            nativeLock.readLock().lock();
            try {
                if (backend != null) backend.prepare(syllable);
            } finally {
                nativeLock.readLock().unlock();
            }
        }

        @Override
        public String fingerprint() {
            return backend == null ? "" : backend.fingerprint();
        }

        @Override
        public void loadEnglish(byte[] text) {
            nativeLock.readLock().lock();
            try {
                backend.loadEnglish(text);
            } finally {
                nativeLock.readLock().unlock();
            }
        }

        @Override
        public boolean englishLoaded() {
            return backend != null && backend.englishLoaded();
        }

        @Override
        public String word(String text, int lang) {
            nativeLock.readLock().lock();
            try {
                return backend == null ? "" : backend.word(text, lang);
            } finally {
                nativeLock.readLock().unlock();
            }
        }

        void closeAll() {
            synchronized (pool) {
                for (var q : pool.values()) for (Pooled v : q) backend.free(v.inner());
                pool.clear();
            }
        }
    }

    // ----- the device thread

    private final class Out implements Output {
        private volatile AudioSink sink;
        private volatile int bufferMs = -1;
        private Thread thread;
        private volatile boolean running;
        private volatile Mixer mixer, fading;
        private volatile CountDownLatch faded;
        private final float[] mix = new float[BLOCK * 2];

        @Override
        public int blockFrames() {
            return BLOCK;
        }

        @Override
        public int sampleRate() {
            return RATE;
        }

        @Override
        public synchronized void open(int ms) throws IOException {
            if (sink != null && bufferMs == ms) return;
            close();
            try {
                sink = sinks.open(RATE, ms);
            } catch (Exception e) {
                throw e instanceof IOException io ? io : new IOException(e);
            }
            bufferMs = ms;
            running = true;
            thread = Thread.ofPlatform().name("notevocal-mixer").daemon().unstarted(this::run);
            thread.setPriority(Thread.MAX_PRIORITY - 1);
            thread.start();
        }

        @Override
        public boolean isOpen() {
            return sink != null;
        }

        @Override
        public synchronized void reopen() throws IOException {
            int ms = bufferMs;
            if (ms < 0) return;
            Mixer keep = mixer;
            close();
            open(ms);
            mixer = keep;
            wake();
            LOG.info("NoteVocal sound device opened again: {}", sink.facts().lines().filter(l -> l.startsWith("deviceName")).findFirst().orElse(""));
        }

        private volatile long lastReopenNanos;

        @Override
        public void attach(Mixer m) {
            mixer = m;
            wake();
        }

        @Override
        public void detach(Mixer m) {
            if (mixer != m) return;
            Thread t = thread;
            if (t == null || !t.isAlive()) {
                mixer = null;
                return;
            }
            CountDownLatch done = new CountDownLatch(1);
            faded = done;
            fading = m;
            LockSupport.unpark(t);
            try {
                if (!done.await(500, TimeUnit.MILLISECONDS)) {
                    LOG.warn("NoteVocal device thread did not take the old mixer off in time");
                    if (mixer == m) mixer = null;
                    fading = null;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void wake() {
            Thread t = thread;
            if (t != null) LockSupport.unpark(t);
        }

        @Override
        public double queuedMs() {
            AudioSink s = sink;
            return s == null ? 0 : s.queuedMs();
        }

        @Override
        public String facts() {
            AudioSink s = sink;
            String os = "os=" + System.getProperty("os.name") + " " + System.getProperty("os.arch") + "\njava=" + System.getProperty("java.version")
                + "\nmixerRate=" + RATE + "\nblockFrames=" + BLOCK + "\nbufferMs=" + bufferMs + "\n";
            return os + (s == null ? "device=closed\n" : s.facts());
        }

        @Override
        public synchronized void close() {
            running = false;
            Thread t = thread;
            thread = null;
            if (t != null) {
                LockSupport.unpark(t);
                try {
                    t.join(2000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            AudioSink s = sink;
            sink = null;
            bufferMs = -1;
            mixer = null;
            if (s != null) s.close();
        }

        private void run() {
            boolean wasIdle = true;
            int failures = 0;
            AudioSink out = sink;
            while (running) {
                Mixer fm = fading;
                if (fm != null) {
                    fading = null;
                    try {
                        if (fm.fadeOut(mix)) {
                            if (wasIdle) out.resumed();
                            wasIdle = false;
                            out.write(mix, BLOCK);
                        }
                    } catch (Throwable t) {
                        LOG.warn("NoteVocal mixer failed in its last block", t);
                    }
                    if (mixer == fm) mixer = null;
                    CountDownLatch done = faded;
                    if (done != null) done.countDown();
                    continue;
                }
                Mixer m = mixer;
                boolean got = false;
                if (m != null) {
                    try {
                        got = m.render(mix);
                        failures = 0;
                    } catch (Throwable t) {
                        LOG.warn("NoteVocal mixer failed", t);
                        if (++failures >= 3) {
                            LOG.error("NoteVocal mixer failed three times in a row; it is taken off");
                            mixer = null;
                        }
                    }
                }
                if (!got) {
                    wasIdle = true;
                    LockSupport.parkNanos(20_000_000L);
                    continue;
                }
                if (wasIdle) {
                    out.resumed();
                    wasIdle = false;
                }
                out.write(mix, BLOCK);
                if (out.stalled() && System.nanoTime() - lastReopenNanos > 10_000_000_000L) {
                    lastReopenNanos = System.nanoTime();
                    LOG.warn("NoteVocal sound device stopped taking audio; opening it again");
                    worker.run(() -> {
                        try {
                            reopen();
                        } catch (IOException e) {
                            LOG.warn("NoteVocal sound device could not be opened again", e);
                        }
                    });
                }
                try {
                    m.written();
                } catch (Throwable t) {
                    LOG.warn("NoteVocal mixer failed after a block", t);
                }
            }
        }
    }

    // ----- helper threads

    /** Voice {@code i} of a block runs on helper {@code i}; helper threads are made when first needed and wait with a short park. */
    private final class Helpers implements Parallel {
        private final Helper[] helpers = new Helper[8];
        private volatile boolean stopped;

        private final class Helper {
            final Thread thread;
            volatile Runnable task;
            volatile long requested, done;

            Helper(int index) {
                thread = Thread.ofPlatform().name("notevocal-voice-" + index).daemon().unstarted(this::loop);
                thread.setPriority(Thread.NORM_PRIORITY + 2);
                thread.start();
            }

            private void loop() {
                while (!stopped) {
                    if (done == requested) {
                        LockSupport.parkNanos(5_000_000L);
                        continue;
                    }
                    try {
                        task.run();
                    } catch (Throwable t) {
                        LOG.warn("NoteVocal voice task failed", t);
                    }
                    done = requested;
                }
            }
        }

        private synchronized Helper helper(int i) {
            if (helpers[i] == null) helpers[i] = new Helper(i);
            return helpers[i];
        }

        @Override
        public void run(Runnable[] tasks) {
            if (tasks.length > helpers.length) throw new IllegalArgumentException("at most " + helpers.length + " tasks");
            for (int i = 1; i < tasks.length; i++) {
                Helper h = helper(i);
                h.task = tasks[i];
                h.requested++;
                LockSupport.unpark(h.thread);
            }
            try {
                if (tasks.length > 0) tasks[0].run();
            } finally {
                for (int i = 1; i < tasks.length; i++) {
                    Helper h = helpers[i];
                    int spins = 0;
                    while (h.done != h.requested && !stopped) {
                        if (++spins < 200) Thread.onSpinWait();
                        else LockSupport.parkNanos(50_000);
                    }
                }
            }
        }

        void stop() {
            stopped = true;
            for (Helper h : helpers) if (h != null) LockSupport.unpark(h.thread);
        }
    }

    // ----- one-thread task queues

    private static final class TaskThread implements Tasks {
        private final String name;
        private final int priority;
        private java.util.concurrent.ExecutorService pool;

        TaskThread(String name, int priority) {
            this.name = name;
            this.priority = priority;
        }

        @Override
        public synchronized void run(Runnable task) {
            if (pool == null) {
                pool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, name);
                    t.setDaemon(true);
                    t.setPriority(priority);
                    return t;
                });
            }
            pool.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    LOG.warn("NoteVocal task on {} failed", name, e);
                }
            });
        }

        synchronized void stop() {
            if (pool != null) pool.shutdown();
        }
    }

    /** The game's core: the native library from the jar (or {@code -Dnotevocal.dll}), the device or the WAV recorder ({@code -Dnotevocal.wav}). */
    public static AudioCore forGame(Path gameDir, ClassLoader loader) {
        NativeBackend backend = null;
        String failure = null;
        try {
            backend = NativeLoader.load(gameDir, loader);
            LOG.info("NoteVocal native engine loaded");
        } catch (Throwable t) {
            failure = t.getMessage() == null ? t.toString() : t.getMessage();
            LOG.error("NoteVocal native engine could not be loaded; the mod stays inert", t);
        }
        return new AudioCore(backend, failure, (rate, ms) -> {
            String wav = System.getProperty("notevocal.wav", "");
            return wav.isBlank() ? new DeviceSink(rate, ms) : new WavSink(Path.of(wav), rate);
        }, new DirCacheFiles(gameDir.resolve(".cache").resolve("note-vocal").resolve("audio")));
    }
}
