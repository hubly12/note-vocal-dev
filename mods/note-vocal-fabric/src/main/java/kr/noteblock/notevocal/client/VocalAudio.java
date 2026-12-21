package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.api.AudioHost;
import kr.noteblock.notevocal.cache.ClipStore;
import kr.noteblock.notevocal.engine.EngineHost;
import kr.noteblock.notevocal.engine.VocalEngine;
import kr.noteblock.notevocal.voice.Quality;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The module's side of the audio: it builds the {@link VocalEngine} (the voice pool and mixer) on the host's worker when the first sound asks for it and
 * keeps the settings, the cache and the listener. The native library, the device, the threads and the cache folder are the loader's ({@link AudioHost});
 * they stay when this module is replaced, and {@link #handOver()} fades the engine out so that the next module starts with the same voices and device.
 */
final class VocalAudio {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    /** Previews use this voice key (the server's ids are positive). */
    static final int PREVIEW_KEY = -1;
    static final String PHRASE = "학교 종이 땡땡땡";
    private static final String[] PHRASE_SYLLABLES = {"학", "교", "종", "이", "땡", "땡", "땡"};
    private static final float[] PHRASE_MIDI = {67, 67, 69, 69, 67, 67, 64};

    private static AudioHost host;
    private static String fingerprint;
    private static ClipStore store;
    private static volatile VocalEngine engine;
    private static volatile boolean engineFailed, starting;
    private static volatile Runnable afterStart;

    private VocalAudio() {
    }

    /** The module's start: the host's audio is what this module sings with. */
    static void bind(AudioHost h) {
        host = h;
        fingerprint = null;
        store = null;
        engine = null;
        engineFailed = false;
        starting = false;
        afterStart = null;
    }

    private static kr.noteblock.notevocal.api.ModuleHost.Storage files;
    private static boolean recording;

    static void bindStorage(kr.noteblock.notevocal.api.ModuleHost.Storage s) {
        files = s;
    }

    /**
     * K menu "소리 기록 (10초)": the final mix the device gets for 10 seconds goes to config/notevocal-debug-<time>.wav, with the device facts and the
     * engine's counters in a .txt beside it, to send with a bug report.
     */
    static String recordDebug() {
        VocalEngine e = engine();
        if (e == null || files == null) return "소리 엔진이 아직 준비되지 않았어요. 노래를 한 번 들은 뒤에 다시 눌러 주세요.";
        if (recording) return "이미 기록 중이에요.";
        recording = true;
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date());
        e.record(10, wav -> {
            try {
                StringBuilder t = new StringBuilder("NoteVocal sound record " + stamp + "\n");
                t.append("module=").append(host.available() ? "ok" : "no native").append('\n');
                t.append("quality=").append(VocalSettings.quality).append(" stepDown=").append(VocalSettings.stepDown).append(" voices=").append(VocalSettings.voices)
                    .append(" bufferMs=").append(VocalSettings.bufferMs).append(" cacheOn=").append(VocalSettings.cacheOn).append(" leadSkipMs=")
                    .append(VocalSettings.leadSkipMs).append(" autoFold=").append(VocalSettings.autoFold).append('\n');
                t.append("engineErrors=").append(e.errorCount()).append(" counters=").append(e.cacheCounters()).append('\n');
                t.append(host.output().facts());
                files.write("notevocal-debug-" + stamp + ".wav", wav);
                files.write("notevocal-debug-" + stamp + ".txt", t.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                note("[노래 블록] 소리 기록을 config/notevocal-debug-" + stamp + ".wav/.txt 로 저장했어요.");
            } catch (java.io.IOException | RuntimeException x) {
                note("[노래 블록] 소리 기록을 저장하지 못했어요: " + x.getMessage());
            } finally {
                recording = false;
            }
        });
        return "10초 동안 소리를 기록해요. 그 사이에 문제가 나는 노래를 틀어 주세요.";
    }

    private static void note(String text) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null) mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(text));
        });
    }

    static AudioHost host() {
        return host;
    }

    static boolean available() {
        return host != null && host.available();
    }

    static String failure() {
        return host == null ? "no audio" : host.failure();
    }

    /** The engine when it is ready; otherwise starts creating it on the host's worker (voices a replaced module left are reused, new ones take about 0.2 s each) and returns null. */
    static VocalEngine engine() {
        if (!available() || engineFailed) return null;
        VocalEngine e = engine;
        if (e != null) return e;
        if (!starting) {
            starting = true;
            host.worker().run(VocalAudio::create);
        }
        return null;
    }

    /** Starts the engine ahead of the first sound. */
    static void warm() {
        engine();
    }

    private static void create() {
        try {
            VocalSettings.load();
            host.output().open(VocalSettings.bufferMs);
            Quality q = VocalSettings.stepDown ? Quality.LIGHT : VocalSettings.quality;
            VocalEngine created = new VocalEngine(EngineHost.of(host), VocalSettings.voices, q);
            created.setAutoFold(VocalSettings.autoFold);
            created.setLeadSkipMs(VocalSettings.leadSkipMs);
            created.setCache(cache(), fingerprint());
            if (q != Quality.LIGHT) created.onOverload(VocalAudio::overloaded);
            created.start();
            engine = created;
            Runnable later = afterStart;
            afterStart = null;
            if (later != null) later.run();
        } catch (Throwable t) {
            engineFailed = true;
            LOG.error("NoteVocal could not start its sound engine", t);
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                if (mc.player != null) mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "[노래 블록] 소리 장치를 열지 못해서 노래가 나오지 않아요."));
            });
        } finally {
            starting = false;
        }
    }

    /** Device thread: the blocks keep taking too long. New engine with oversampling 1, once, with a notice. */
    private static void overloaded() {
        LOG.warn("NoteVocal mixer missed its deadline repeatedly; switching to oversampling 1 (가벼움)");
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            VocalSettings.stepDown = true;
            if (mc.player != null) mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                "[노래 블록] 컴퓨터가 노래를 따라가지 못해서 음질을 '가벼움'으로 낮췄어요. (설정에서 동시 목소리 수를 줄여도 돼요)"));
            restart();
        });
    }

    /** The cache of rendered notes, or null while 연산 방식 is 실시간 계산. Created once; the size cap follows the setting. */
    static synchronized ClipStore cache() {
        if (!VocalSettings.cacheOn) return null;
        if (store == null) store = new ClipStore(host.cacheFiles(), host.io(), VocalSettings.cacheMb * 1024L * 1024L, 32L * 1024 * 1024);
        return store;
    }

    private static synchronized String fingerprint() {
        if (fingerprint == null && available()) fingerprint = host.natives().fingerprint();
        return fingerprint == null ? "" : fingerprint;
    }

    /** Bytes the cache holds on disk right now (0 without a cache). */
    static long cacheBytes() {
        return store == null ? 0 : store.diskBytes();
    }

    /** The cache settings changed (연산 방식, size cap, 빠른 시작): a running engine follows without restarting. */
    static void applyCache() {
        ClipStore c = cache();
        if (c != null) c.setCap(VocalSettings.cacheMb * 1024L * 1024L);
        VocalEngine e = engine;
        if (e != null) {
            e.setCache(c, fingerprint());
            e.setLeadSkipMs(VocalSettings.leadSkipMs);
        }
    }

    /** 캐시 비우기. */
    static void clearCache() {
        ClipStore c = store;
        if (c != null) c.clear();
    }

    /** "소리 장치 다시 열기": the sound device is opened again (a changed system default, a wedged line). False on a loader that cannot. */
    static boolean reopenDevice() {
        if (host == null) return false;
        try {
            host.output().reopen();
            return true;
        } catch (java.io.IOException | LinkageError e) {
            LOG.warn("NoteVocal could not reopen the sound device", e);
            return false;
        }
    }

    /** Settings changed (pool size, quality): the engine is rebuilt on the next sound. */
    static void restart() {
        shutdown();
        engineFailed = false;
        warm();
    }

    static boolean running() {
        return engine != null;
    }

    /** Warms the native syllable cache off the game thread. */
    static void prepare(Iterable<String> syllables) {
        if (!available()) return;
        AudioHost.Natives natives = host.natives();
        host.worker().run(() -> {
            for (String s : syllables) natives.prepare(s);
        });
    }

    static void sing(int voiceId, VoiceParams params, VocalData data, float midi, double x, double y, double z, long group) {
        VocalEngine e = engine();
        if (e != null) e.sing(voiceId, params, data, midi, new VocalEngine.Position(x, y, z), group, 0);
    }

    /** Plays the phrase (or {@code syllable} alone) in the head with the given parameters. */
    static void preview(VoiceParams params, String syllable) {
        VocalEngine e = engine();
        if (e == null) {
            afterStart = () -> preview(params, syllable);
            return;
        }
        e.cancel(PREVIEW_KEY);
        if (syllable != null && !syllable.isBlank()) {
            e.sing(PREVIEW_KEY, params, new VocalData(syllable, PREVIEW_KEY, VocalData.FIXED, 700, 0, 0, false), 67, null, 1, 0);
            return;
        }
        for (int i = 0; i < PHRASE_SYLLABLES.length; i++)
            e.sing(PREVIEW_KEY, params, new VocalData(PHRASE_SYLLABLES[i], PREVIEW_KEY, VocalData.FIXED, 360, 0, 0, false),
                PHRASE_MIDI[i], null, i + 1, i * 450.0);
    }

    /** Previews one block's data on its own pitch. */
    static void previewData(VoiceParams params, VocalData data, float midi) {
        VocalEngine e = engine();
        if (e == null) {
            afterStart = () -> previewData(params, data, midi);
            return;
        }
        e.cancel(PREVIEW_KEY);
        VocalData d = data.lengthMode() == VocalData.FIXED ? data : new VocalData(data.syllable(), PREVIEW_KEY, VocalData.FIXED, 700,
            data.bendIn(), data.bendOut(), data.melisma(), data.phon());
        e.sing(PREVIEW_KEY, params, d, midi, null, 1, 0);
    }

    /** Every client tick: the listener and the master volume follow the camera and the sound options. */
    static void tick(Minecraft mc) {
        if (engine != null) refresh(mc);
    }

    private static void refresh(Minecraft mc) {
        VocalEngine e = engine;
        if (e == null) return;
        float category = VocalSettings.source() == net.minecraft.sounds.SoundSource.MASTER
            ? mc.options.getFinalSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER)
            : mc.options.getFinalSoundSourceVolume(VocalSettings.source());
        String fixed = System.getProperty("notevocal.fixedMaster");
        e.setMaster(fixed != null ? Float.parseFloat(fixed) : category * VocalSettings.volume);
        Camera camera = mc.gameRenderer.mainCamera();
        if (camera != null && camera.isInitialized()) {
            Vec3 p = camera.position();
            Vector3fc left = camera.leftVector();
            e.setListener(new VocalEngine.Listener(p.x, p.y, p.z, -left.x(), -left.z()));
        }
    }

    static void stopAll() {
        if (engine != null) engine.stopAll();
    }

    /**
     * The module is being replaced: the engine is faded out over one block and takes itself off the device, its voices go back to the host. The
     * device stays open and the next module's engine picks up the same voices.
     */
    static void handOver() {
        VocalEngine e = engine;
        engine = null;
        if (e != null) {
            try {
                e.close();
            } catch (Throwable t) {
                LOG.warn("NoteVocal engine did not hand over cleanly", t);
            }
        }
    }

    /** Disconnect or game exit: the engine is closed and so is the sound device. */
    static void shutdown() {
        handOver();
        if (host != null) host.output().close();
    }

    static VocalEngine currentEngine() {
        return engine;
    }
}
