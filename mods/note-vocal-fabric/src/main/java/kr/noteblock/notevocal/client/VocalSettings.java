package kr.noteblock.notevocal.client;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kr.noteblock.notevocal.voice.Quality;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import kr.noteblock.notevocal.api.ModuleHost;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The mod's settings in {@code config/notevocal.json}. Missing or invalid values fall back to the defaults (and the file is
 * written again).
 */
public final class VocalSettings {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    /** Sound categories the master volume can follow, in the order the settings button cycles through. */
    static final SoundSource[] CATEGORIES = {SoundSource.RECORDS, SoundSource.BLOCKS, SoundSource.MUSIC, SoundSource.MASTER};
    static final String[] CATEGORY_NAMES = {"음반", "블록", "음악", "마스터만"};

    /** Mutes the note block's own instrument sound where the block sings. */
    static boolean muteInstrument = true;
    /** Concurrent voices, 1..4. */
    static int voices = 2;
    /** 음질: 자동 (default; 고음 phrases on oversampling 2, the rest on 1), 가벼움 or 고품질. */
    static Quality quality = Quality.AUTO;
    /** 음역 자동 맞추기: fold notes into the voice's comfortable range (default off, 0.1.1 had it on). */
    static boolean autoFold = false;
    /** Set for this run when the mixer kept missing its deadline: new engines use oversampling 1. */
    static boolean stepDown;
    /** The mod's own volume, 0..1, on top of the sound category. */
    static float volume = 1f;
    static int category = 0;
    /** Labels above vocal blocks even when nothing is being edited. */
    static boolean labelsAlways = false;
    /** Milliseconds of audio the mixer keeps queued in the sound device: the latency this mod adds. */
    static int bufferMs = 30;
    /** 연산 방식: true = 캐시 사용 (default), false = 실시간 계산. */
    static boolean cacheOn = true;
    /** The cache's size cap in MB: 64 to 2048. */
    static int cacheMb = 256;
    /** 빠른 시작: at most this many ms of the beginning of a cached note are skipped so the vowel lands nearer the beat. */
    static int leadSkipMs = 40;
    /** The language Latin-script lyrics are read in: 0 자동 (English), 1 스페인어, 2 터키어. */
    static int lyricLang = 0;
    static final String[] LYRIC_LANG_NAMES = {"자동 (영어)", "스페인어", "터키어"};
    /** The first-run screen has been answered. */
    static boolean firstRunDone;
    private static boolean loaded;

    private VocalSettings() {
    }

    private static final String FILE = "notevocal.json";
    private static ModuleHost.Storage storage;

    /** Where the settings file lives (the host's config folder); call before {@link #load()}. Also forgets what an earlier module loaded. */
    static synchronized void bind(ModuleHost.Storage s) {
        storage = s;
        loaded = false;
    }

    static float master() {
        return volume;
    }

    static SoundSource source() {
        return CATEGORIES[Math.max(0, Math.min(CATEGORIES.length - 1, category))];
    }

    static synchronized void load() {
        if (loaded) return;
        loaded = true;
        try {
            byte[] bytes = storage.read(FILE);
            if (bytes == null) {
                save();
                return;
            }
            if (apply(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject())) save();
        } catch (IOException | RuntimeException e) {
            LOG.warn("NoteVocal settings {} could not be read ({}); using the defaults", FILE, e.toString());
            save();
        }
    }

    /** Takes the values of a settings file; true when it was written by an older version and should be saved again. */
    static boolean apply(JsonObject json) {
        muteInstrument = bool(json, "muteInstrument", true);
        voices = Math.max(1, Math.min(4, num(json, "voices", 2)));
        int version = num(json, "configVersion", 1);
        // config version 3 (0.1.2): 음질 has three values; 음역 자동 맞추기 of 0.1.1 is switched off once
        quality = version >= 3 ? parseQuality(json.get("quality")) : Quality.AUTO;
        autoFold = version >= 3 && bool(json, "autoFold", false);
        volume = Math.max(0, Math.min(1, num(json, "volumePercent", 100) / 100f));
        category = Math.max(0, Math.min(CATEGORIES.length - 1, num(json, "category", 0)));
        labelsAlways = bool(json, "labelsAlways", false);
        bufferMs = Math.max(10, Math.min(120, num(json, "bufferMs", 30)));
        // config version 4 (0.2.0): 연산 방식 and the cache; the first-run screen is shown once to everyone who had an older file
        cacheOn = version >= 4 ? bool(json, "cacheOn", true) : true;
        cacheMb = Math.max(64, Math.min(2048, num(json, "cacheMb", 256)));
        leadSkipMs = Math.max(0, Math.min(100, num(json, "leadSkipMs", 40)));
        firstRunDone = version >= 4 && bool(json, "firstRunDone", false);
        lyricLang = Math.max(0, Math.min(2, num(json, "lyricLang", 0)));
        return version < 4;
    }

    static synchronized void save() {
        JsonObject json = new JsonObject();
        json.addProperty("configVersion", 4);
        json.addProperty("muteInstrument", muteInstrument);
        json.addProperty("voices", voices);
        json.addProperty("quality", quality.name().toLowerCase(java.util.Locale.ROOT));
        json.addProperty("autoFold", autoFold);
        json.addProperty("volumePercent", Math.round(volume * 100));
        json.addProperty("category", category);
        json.addProperty("labelsAlways", labelsAlways);
        json.addProperty("bufferMs", bufferMs);
        json.addProperty("cacheOn", cacheOn);
        json.addProperty("cacheMb", cacheMb);
        json.addProperty("leadSkipMs", leadSkipMs);
        json.addProperty("firstRunDone", firstRunDone);
        json.addProperty("lyricLang", lyricLang);
        if (storage == null) return; // unit tests of apply()
        try {
            storage.write(FILE, (new GsonBuilder().setPrettyPrinting().create().toJson(json) + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            LOG.warn("NoteVocal settings could not be written to {}", FILE, e);
        }
    }

    static Quality parseQuality(com.google.gson.JsonElement e) {
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString())
            for (Quality q : Quality.values()) if (q.name().equalsIgnoreCase(e.getAsString())) return q;
        return Quality.AUTO;
    }

    private static boolean bool(JsonObject json, String key, boolean def) {
        var e = json.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : def;
    }

    private static int num(JsonObject json, String key, int def) {
        var e = json.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsInt() : def;
    }
}
