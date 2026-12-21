package kr.noteblock.notevocal.engine;

import java.io.IOException;
import java.nio.file.Path;
import kr.noteblock.notevocal.api.AudioHost;
import kr.noteblock.notevocal.audio.AudioCore;
import kr.noteblock.notevocal.audio.AudioSink;
import kr.noteblock.notevocal.audio.DirCacheFiles;
import kr.noteblock.notevocal.audio.NativeBackend;
import kr.noteblock.notevocal.cache.ClipStore;
import kr.noteblock.notevocal.voice.Quality;

/**
 * The loader's {@link AudioCore} around an engine, for the unit tests and the development tools (never in a jar: {@code Check*}). The engine's close
 * also closes the core, so the sink (a WAV recorder) is finished by closing the engine as before.
 */
public final class CheckAudio {
    private CheckAudio() {
    }

    /** An engine over fake voices made by {@code synths}, written to {@code sink}. */
    public static VocalEngine engine(Synth.Factory synths, AudioSink sink, int pool, Quality quality) {
        AudioCore core = new AudioCore(null, "test", (rate, ms) -> sink, null);
        return open(core, new EngineHost(synths, core.output(), core.parallel(), core.worker()), sink, pool, quality);
    }

    /** An engine over the voices of a native backend (the real library, or a fake) through the host's voice pool. */
    public static VocalEngine engine(NativeBackend backend, AudioSink sink, int pool, Quality quality) {
        AudioCore core = new AudioCore(backend, null, (rate, ms) -> sink, null);
        return open(core, EngineHost.of(core), sink, pool, quality);
    }

    /** The core of a rig, to build a second engine on the same device and voices (a module swap). */
    public static AudioCore core(NativeBackend backend, AudioSink sink) {
        return new AudioCore(backend, null, (rate, ms) -> sink, null);
    }

    /** An engine on an existing core: opens the device if it is not open yet. */
    public static VocalEngine engineOn(AudioCore core, int pool, Quality quality) {
        try {
            core.output().open(30);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        VocalEngine e = new VocalEngine(EngineHost.of(core), pool, quality);
        e.start();
        return e;
    }

    private static VocalEngine open(AudioCore core, EngineHost host, AudioSink sink, int pool, Quality quality) {
        try {
            core.output().open(30);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        VocalEngine e = new VocalEngine(host, pool, quality);
        e.onClose(core::close);
        e.start();
        return e;
    }

    /** A clip store over a folder with its own cache thread. */
    public static ClipStore store(Path dir, long capBytes, long memoryBytes) {
        AudioCore core = new AudioCore(null, "test", (rate, ms) -> null, new DirCacheFiles(dir));
        return new ClipStore(core.cacheFiles(), core.io(), capBytes, memoryBytes);
    }

    public static AudioHost.CacheFiles files(Path dir) {
        return new DirCacheFiles(dir);
    }
}
