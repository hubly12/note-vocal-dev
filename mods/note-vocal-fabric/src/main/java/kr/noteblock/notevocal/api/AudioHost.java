package kr.noteblock.notevocal.api;

import java.io.IOException;
import java.util.List;

/**
 * What the loader gives the audio part of a module, and all of it: the native voices (the {@code nv_*} calls), the audio device thread, a few helper
 * threads, the cache's file store and the clock of the device. The loader owns the native library, the device, every thread and every file; a module
 * owns the logic (which note goes to which voice, how the mix is made, which clips are cached) and runs it inside the callbacks below. When a module is
 * replaced, its mixer is faded out over one block and the next module takes the same voices ({@link Natives#release}) and the same open device.
 */
public interface AudioHost {
    /** True when the native engine loaded. A module may still run without it (inert), like the release mod does. */
    boolean available();

    /** Why {@link #available()} is false (a message fit for a screen), or null. */
    String failure();

    Natives natives();

    Output output();

    /** Slow one-off work off the game thread: building an engine, warming dictionaries. One thread, in order. */
    Tasks worker();

    /** The cache's disk work. One low-priority thread, in order. */
    Tasks io();

    Parallel parallel();

    /** The folder of the audio cache ({@code .cache/note-vocal/audio} in the game folder). */
    CacheFiles cacheFiles();

    // ----- native voices

    /** One native singer (an {@code NvVoice}). Not thread-safe: one thread at a time. */
    interface NativeVoice {
        void setParams(float male, float female, float child, float vibratoCents, float vibratoHz, float breathy, float ring, float volume);

        int noteOn(String text, float midi, float velocity, boolean legato, boolean melisma, float bendIn, float bendOut);

        int noteOff();

        /** Mono samples into {@code out}; returns the frames written or a negative code. */
        int render(float[] out, int frames);

        boolean idle();
    }

    interface Natives {
        /**
         * A voice of {@code oversampling} 1 or 2 at {@code rate}: one that an earlier module gave back, else a new one (building takes about 0.2 s,
         * so do it on {@link #worker}).
         */
        NativeVoice acquire(int rate, int oversampling);

        /** Gives a voice back (it is released and kept for the next module or engine). */
        void release(NativeVoice voice);

        /** Frees a voice for good. */
        void discard(NativeVoice voice);

        /** Parses a syllable now so a later note with it allocates nothing. */
        void prepare(String syllable);

        /** SHA-256 of the native library: the audio cache's keys include it. */
        String fingerprint();

        void loadEnglish(byte[] cmudictText);

        boolean englishLoaded();

        /** One written word split into sung syllables: lines {@code spelling TAB pronunciation TAB stress LF}; empty when the language does not read it. */
        String word(String text, int lang);
    }

    // ----- the device

    /** Called only on the device thread. */
    interface Mixer {
        /**
         * Fills {@code mix} (interleaved stereo, {@link Output#blockFrames()} frames) with the next block and returns true; returns false, writing nothing,
         * when nothing sounds and nothing is due (the device thread then sleeps until {@link Output#wake()}).
         */
        boolean render(float[] mix);

        /** The device has queued the block {@link #render} returned (it may have waited for room): latency probes. */
        void written();

        /**
         * This mixer is being replaced: writes one more block of what sounds now, faded to zero over the block, and starts no note. Returns false when
         * nothing sounded.
         */
        boolean fadeOut(float[] mix);
    }

    interface Output {
        int blockFrames();

        int sampleRate();

        /**
         * Opens the device (or the test recorder) with this much queued audio, once: a second call with the same buffer does nothing, another buffer
         * reopens it.
         *
         * @throws IOException when the device cannot be opened
         */
        void open(int bufferMs) throws IOException;

        boolean isOpen();

        /** Opens the sound device again (the system default may have changed, or the line is wedged); the engine that is attached keeps playing on the new one. Loader 0.3.0; older loaders throw a LinkageError. */
        void reopen() throws IOException;

        /** Makes {@code mixer} the one the device thread renders; it starts at the next block. */
        void attach(Mixer mixer);

        /** Takes {@code mixer} off: returns after its {@link Mixer#fadeOut} block was queued (at most about half a second). */
        void detach(Mixer mixer);

        /** There is something to render: wakes the device thread if it sleeps. */
        void wake();

        /** Milliseconds queued in the device right now. */
        double queuedMs();

        /** Device facts for a bug report: sample rate, buffer, underruns, the sound devices Java sees. Empty while the device is closed. */
        String facts();

        /** Closes the device and the thread (disconnect, a new buffer size, game exit); the voices stay. */
        void close();
    }

    // ----- threads

    interface Tasks {
        void run(Runnable task);
    }

    /** Runs the tasks at once, the first on the calling thread and the others on helper threads, and returns when all are done. At most 8. */
    interface Parallel {
        void run(Runnable[] tasks);
    }

    // ----- the cache folder

    interface CacheFiles {
        record Info(String name, long size, long modifiedMs) {
        }

        /** The files in the folder (a missing folder is empty). */
        List<Info> list() throws IOException;

        /** The file's bytes, or null when there is none. */
        byte[] read(String name) throws IOException;

        /** Writes the whole file at once (a crash leaves the old one) and creates the folder. */
        void write(String name, byte[] data) throws IOException;

        void delete(String name) throws IOException;

        /** Marks the file as used now. */
        void touch(String name) throws IOException;
    }
}
