package kr.noteblock.notevocal.client;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.Quality;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class SettingsMigrationTest {
    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void aZeroDotOneDotOneFileGetsFoldingOffOnceAndQualityAuto() {
        // what 0.1.1 wrote: folding on, highQuality true
        assertTrue(VocalSettings.apply(json("{\"configVersion\":2,\"highQuality\":true,\"autoFold\":true,\"voices\":3}")), "an old file is saved again");
        assertFalse(VocalSettings.autoFold);
        assertEquals(Quality.AUTO, VocalSettings.quality);
        assertEquals(3, VocalSettings.voices, "other values are kept");
    }

    @Test
    void aZeroDotOneDotZeroFileGetsTheSameStart() {
        assertTrue(VocalSettings.apply(json("{\"highQuality\":false,\"muteInstrument\":false}")));
        assertEquals(Quality.AUTO, VocalSettings.quality);
        assertFalse(VocalSettings.muteInstrument);
    }

    @Test
    void aCurrentFileKeepsTheUsersChoices() {
        assertFalse(VocalSettings.apply(json("{\"configVersion\":4,\"quality\":\"light\",\"autoFold\":true}")));
        assertEquals(Quality.LIGHT, VocalSettings.quality);
        assertTrue(VocalSettings.autoFold, "after the migration the user may turn folding on and it stays");
        VocalSettings.apply(json("{\"configVersion\":4,\"quality\":\"nonsense\"}"));
        assertEquals(Quality.AUTO, VocalSettings.quality);
        assertFalse(VocalSettings.autoFold);
    }

    @Test
    void anOlderFileGetsTheCacheOnAndTheFirstRunScreen() {
        assertTrue(VocalSettings.apply(json("{\"configVersion\":3,\"voices\":3}")));
        assertTrue(VocalSettings.cacheOn);
        assertEquals(256, VocalSettings.cacheMb);
        assertFalse(VocalSettings.firstRunDone, "shown once to everyone who had an older file");
    }

    @Test
    void aCurrentFileKeepsTheCacheChoicesAndTheCapIsClamped() {
        assertFalse(VocalSettings.apply(json("{\"configVersion\":4,\"cacheOn\":false,\"cacheMb\":8,\"firstRunDone\":true,\"leadSkipMs\":0}")));
        assertFalse(VocalSettings.cacheOn);
        assertEquals(64, VocalSettings.cacheMb, "at least 64 MB");
        assertTrue(VocalSettings.firstRunDone);
        assertEquals(0, VocalSettings.leadSkipMs);
        VocalSettings.apply(json("{\"configVersion\":4,\"cacheMb\":99999}"));
        assertEquals(2048, VocalSettings.cacheMb, "at most 2 GB");
    }
}
