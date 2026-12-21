package kr.noteblock.notevocal.cache;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ClipKeyTest {
    static final VoiceParams P = VoiceParams.DEFAULT;
    static final VocalData LEGATO = new VocalData("라", 1, VocalData.LEGATO, 0, 0, 0, false);

    static ClipKey key(String engine, int os, VocalData d, float midi, VoiceParams p, long previous) {
        return ClipKey.of(engine, 48000, os, d, midi, p, 0.9f, previous);
    }

    @Test
    void everyThingThatChangesTheSoundChangesTheKey() {
        ClipKey base = key("e1", 1, LEGATO, 60, P, 0);
        Set<String> all = new HashSet<>();
        all.add(base.full());
        all.add(key("e2", 1, LEGATO, 60, P, 0).full());
        all.add(key("e1", 2, LEGATO, 60, P, 0).full());
        all.add(key("e1", 1, new VocalData("마", 1, VocalData.LEGATO, 0, 0, 0, false), 60, P, 0).full());
        all.add(key("e1", 1, new VocalData("라", 1, VocalData.LEGATO, 0, 0, 0, true), 60, P, 0).full());
        all.add(key("e1", 1, new VocalData("라", 1, VocalData.DETACHED, 0, 0, 0, false), 60, P, 0).full());
        all.add(key("e1", 1, new VocalData("라", 1, VocalData.FIXED, 300, 0, 0, false), 60, P, 0).full());
        all.add(key("e1", 1, new VocalData("라", 1, VocalData.FIXED, 400, 0, 0, false), 60, P, 0).full());
        all.add(key("e1", 1, new VocalData("라", 1, VocalData.LEGATO, 0, 1, 0, false), 60, P, 0).full());
        all.add(key("e1", 1, new VocalData("라", 1, VocalData.LEGATO, 0, 0, 1, false), 60, P, 0).full());
        all.add(key("e1", 1, LEGATO, 61, P, 0).full());
        all.add(key("e1", 1, LEGATO, 60.5f, P, 0).full());
        all.add(key("e1", 1, LEGATO, 60, new VoiceParams(1, 0, 0, 25, 5, 0.1f, 0, 1, 0), 0).full());
        all.add(key("e1", 1, LEGATO, 60, P, 12345).full());
        assertEquals(14, all.size(), "no two of these notes may share a clip");
    }

    @Test
    void theVoiceNumberAndAnOpenEndedNotesHoldAreNotPartOfTheKey() {
        VocalData other = new VocalData("라", 7, VocalData.LEGATO, 0, 0, 0, false);
        assertEquals(key("e", 1, LEGATO, 60, P, 0), key("e", 1, other, 60, P, 0), "two voices of the same timbre sing the same clip");
        assertEquals(0, key("e", 1, LEGATO, 60, P, 0).hold());
        assertEquals(300, key("e", 1, new VocalData("라", 1, VocalData.FIXED, 300, 0, 0, false), 60, P, 0).hold());
    }

    @Test
    void noteIsTheKeyWithoutTheNeighbourAndIdIsStable() {
        ClipKey a = key("e", 1, LEGATO, 60, P, 0), b = key("e", 1, LEGATO, 60, P, 99);
        assertEquals(a.note(), b.note());
        assertNotEquals(a.full(), b.full());
        assertEquals(a.id(), key("e", 1, LEGATO, 60, P, 0).id());
        assertNotEquals(0, a.id());
        assertTrue(b.glides());
        assertFalse(a.glides());
        assertEquals(32, a.full().length());
    }
}
