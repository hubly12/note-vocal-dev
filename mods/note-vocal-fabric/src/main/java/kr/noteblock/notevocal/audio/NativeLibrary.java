package kr.noteblock.notevocal.audio;

import kr.noteblock.notevocal.api.AudioHost.NativeVoice;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * The native engine {@code note_vocal} bound through Java FFM (ABI version 2, contract section 1; 2 added the lyric functions). Opening checks the ABI
 * version; every call goes through a method handle, so a missing function fails here, not later in the audio thread.
 */
public final class NativeLibrary implements NativeBackend {
    public static final int ABI = 2;

    private final MethodHandle englishLoad, englishLoaded, word, prepare, abi, voiceNew, voiceFree, setParams, noteOn, noteOff, render, isIdle, lastError;
    private final Path path;

    private final Arena libraryArena;

    private NativeLibrary(Path path, Arena libraryArena) {
        this.path = path;
        this.libraryArena = libraryArena;
        Linker linker = Linker.nativeLinker();
        SymbolLookup lib = SymbolLookup.libraryLookup(path, libraryArena);
        abi = bind(linker, lib, "nv_abi_version", FunctionDescriptor.of(ValueLayout.JAVA_INT));
        voiceNew = bind(linker, lib, "nv_voice_new", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        voiceFree = bind(linker, lib, "nv_voice_free", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
        setParams = bind(linker, lib, "nv_voice_set_params", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        noteOn = bind(linker, lib, "nv_note_on", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        noteOff = bind(linker, lib, "nv_note_off", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        render = bind(linker, lib, "nv_render", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        isIdle = bind(linker, lib, "nv_is_idle", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        lastError = bind(linker, lib, "nv_last_error", FunctionDescriptor.of(ValueLayout.ADDRESS));
        englishLoad = bind(linker, lib, "nv_english_load", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        englishLoaded = bind(linker, lib, "nv_english_loaded", FunctionDescriptor.of(ValueLayout.JAVA_INT));
        word = bind(linker, lib, "nv_word", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        prepare = bind(linker, lib, "nv_prepare_syllable", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    }

    private static MethodHandle bind(Linker linker, SymbolLookup lib, String name, FunctionDescriptor fd) {
        return linker.downcallHandle(lib.find(name).orElseThrow(() -> new UnsatisfiedLinkError("missing " + name)), fd);
    }

    /** Loads the DLL at {@code path} for the rest of the process; throws when it cannot be loaded or speaks another ABI. */
    public static NativeLibrary open(Path path) {
        return open(path, false);
    }

    /**
     * Loads the DLL at {@code path}; with {@code unloadable} the library lives in an arena of its own and {@link #close()} unloads it (the file can then be replaced or
     * deleted). Throws when it cannot be loaded or speaks another ABI.
     */
    public static NativeLibrary open(Path path, boolean unloadable) {
        Arena arena = unloadable ? Arena.ofShared() : Arena.global();
        NativeLibrary lib;
        try {
            lib = new NativeLibrary(path, arena);
        } catch (RuntimeException | Error e) {
            if (unloadable) arena.close();
            throw e;
        }
        int version;
        try {
            version = (int) lib.abi.invokeExact();
        } catch (Throwable t) {
            if (unloadable) arena.close();
            throw new IllegalStateException("nv_abi_version failed", t);
        }
        if (version != ABI) {
            if (unloadable) arena.close();
            throw new IllegalStateException("native ABI " + version + ", this mod needs " + ABI);
        }
        return lib;
    }

    /** Unloads a library opened with {@code unloadable}; nothing may call it afterwards (every voice must be freed and no call may be running). */
    public void close() {
        if (libraryArena.scope().isAlive() && libraryArena != Arena.global()) libraryArena.close();
    }

    /**
     * A short render with a fresh voice: the library answers, the numbers are finite, something sounds and the lengths are right. Returns null when it is fine,
     * else the reason. This is what a downloaded native has to pass before it replaces the one in use.
     */
    public String selfTest() {
        NativeVoice v = null;
        try {
            v = create(48000, 1);
            v.setParams(0, 1, 0, 25, 5, 0.1f, 0, 1);
            if (v.noteOn("라", 60, 0.8f, false, false, 0, 0) < 0) return "noteOn failed";
            float[] block = new float[256];
            float peak = 0;
            for (int i = 0; i < 40; i++) {
                if (v.render(block, 256) != 256) return "render returned a wrong length";
                for (float f : block) {
                    if (!Float.isFinite(f)) return "render produced a non-finite sample";
                    peak = Math.max(peak, Math.abs(f));
                }
            }
            if (peak < 1e-3f) return "render is silent";
            if (peak > 2f) return "render is far too loud";
            return null;
        } catch (RuntimeException e) {
            return "self-test threw " + e;
        } finally {
            if (v != null) free(v);
        }
    }

    /** SHA-256 of the library file: the cache's key includes it, so audio of another engine build is never reused. */
    @Override
    public String fingerprint() {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(path)));
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            return "unknown";
        }
    }

    public Path path() {
        return path;
    }

    @Override
    public NativeVoice create(int sampleRate, int oversampling) {
        return new NativeSynth(sampleRate, oversampling);
    }

    @Override
    public void free(NativeVoice voice) {
        ((NativeSynth) voice).close();
    }

    /** Parses a syllable now, off the audio thread, so a later note with it allocates nothing. Failures are ignored. */
    @Override
    public void prepare(String syllable) {
        byte[] bytes = syllable.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > 64) return;
        try (Arena a = Arena.ofConfined()) {
            MemorySegment seg = a.allocate(bytes.length, 1);
            MemorySegment.copy(bytes, 0, seg, ValueLayout.JAVA_BYTE, 0, bytes.length);
            int rc = (int) prepare.invokeExact(seg, bytes.length);
        } catch (Throwable t) {
            // a warm-up only
        }
    }

    /** Gives English the pronouncing dictionary (CMUdict text, UTF-8). Slow (about a tenth of a second) and 25 MB: once, off the audio thread. */
    @Override
    public void loadEnglish(byte[] text) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment seg = a.allocate(text.length, 1);
            MemorySegment.copy(text, 0, seg, ValueLayout.JAVA_BYTE, 0, text.length);
            int rc = (int) englishLoad.invokeExact(seg, text.length);
            if (rc < 0) throw new IllegalStateException(lastError());
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    @Override
    public boolean englishLoaded() {
        try {
            return (int) englishLoaded.invokeExact() == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * One written word split into sung syllables in {@code lang} (0 English, 1 Spanish, 2 Turkish): the native text, lines
     * {@code spelling TAB pronunciation TAB stress LF}; empty when the language does not read it. Not for the audio thread.
     */
    @Override
    public String word(String text, int lang) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > 64) return "";
        try (Arena a = Arena.ofConfined()) {
            MemorySegment in = a.allocate(bytes.length, 1);
            MemorySegment.copy(bytes, 0, in, ValueLayout.JAVA_BYTE, 0, bytes.length);
            int cap = 1024;
            MemorySegment out = a.allocate(cap, 1);
            int need = (int) word.invokeExact(in, bytes.length, lang, out, cap);
            if (need > cap) {
                cap = need;
                out = a.allocate(cap, 1);
                need = (int) word.invokeExact(in, bytes.length, lang, out, cap);
            }
            if (need <= 0) return "";
            return new String(out.asSlice(0, need).toArray(ValueLayout.JAVA_BYTE), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    /** The thread-local message of the last failed call on this thread. */
    String lastError() {
        try {
            MemorySegment s = (MemorySegment) lastError.invokeExact();
            if (s.equals(MemorySegment.NULL)) return "unknown error";
            return s.reinterpret(1024).getString(0, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return t.toString();
        }
    }

    private final class NativeSynth implements NativeVoice {
        private final Arena arena = Arena.ofShared();
        private final MemorySegment voice;
        private final MemorySegment params = arena.allocate(32, 8), note = arena.allocate(40, 8), syllable = arena.allocate(96, 1);
        private final MemorySegment out = arena.allocate(4L * 4096, 8);
        private boolean closed;

        NativeSynth(int sampleRate, int oversampling) {
            try {
                voice = (MemorySegment) voiceNew.invokeExact(sampleRate, oversampling);
            } catch (Throwable t) {
                arena.close();
                throw new IllegalStateException("nv_voice_new failed", t);
            }
            if (voice.equals(MemorySegment.NULL)) {
                String why = lastError();
                arena.close();
                throw new IllegalStateException("nv_voice_new returned NULL: " + why);
            }
        }

        @Override
        public void setParams(float male, float female, float child, float vibratoCents, float vibratoHz, float breathy, float ring, float volume) {
            params.set(ValueLayout.JAVA_FLOAT, 0, male);
            params.set(ValueLayout.JAVA_FLOAT, 4, female);
            params.set(ValueLayout.JAVA_FLOAT, 8, child);
            params.set(ValueLayout.JAVA_FLOAT, 12, vibratoCents);
            params.set(ValueLayout.JAVA_FLOAT, 16, vibratoHz);
            params.set(ValueLayout.JAVA_FLOAT, 20, breathy);
            params.set(ValueLayout.JAVA_FLOAT, 24, ring);
            params.set(ValueLayout.JAVA_FLOAT, 28, volume);
            try {
                int rc = (int) setParams.invokeExact(voice, params);
                if (rc < 0) throw new IllegalStateException(lastError());
            } catch (RuntimeException e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        @Override
        public int noteOn(String text, float midi, float velocity, boolean legato, boolean melisma, float bendIn, float bendOut) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            int len = Math.min(bytes.length, 64);
            MemorySegment.copy(bytes, 0, syllable, ValueLayout.JAVA_BYTE, 0, len);
            note.set(ValueLayout.ADDRESS, 0, syllable);
            note.set(ValueLayout.JAVA_INT, 8, len);
            note.set(ValueLayout.JAVA_FLOAT, 12, midi);
            note.set(ValueLayout.JAVA_FLOAT, 16, velocity);
            note.set(ValueLayout.JAVA_INT, 20, legato ? 1 : 0);
            note.set(ValueLayout.JAVA_INT, 24, melisma ? 1 : 0);
            note.set(ValueLayout.JAVA_FLOAT, 28, bendIn);
            note.set(ValueLayout.JAVA_FLOAT, 32, bendOut);
            try {
                return (int) noteOn.invokeExact(voice, note);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        @Override
        public int noteOff() {
            try {
                return (int) noteOff.invokeExact(voice);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        @Override
        public int render(float[] buf, int frames) {
            int n = Math.min(frames, 4096);
            try {
                int rc = (int) render.invokeExact(voice, out, n);
                if (rc > 0) MemorySegment.copy(out, ValueLayout.JAVA_FLOAT, 0, buf, 0, Math.min(rc, buf.length));
                return rc;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        @Override
        public boolean idle() {
            try {
                return (int) isIdle.invokeExact(voice) == 1;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        synchronized void close() {
            if (closed) return;
            closed = true;
            try {
                voiceFree.invokeExact(voice);
            } catch (Throwable t) {
                // freeing at shutdown: nothing to do
            }
            arena.close();
        }
    }
}
