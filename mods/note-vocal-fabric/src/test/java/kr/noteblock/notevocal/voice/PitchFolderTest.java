package kr.noteblock.notevocal.voice;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class PitchFolderTest {
    private static final VoiceParams FEMALE = new VoiceParams(0, 1, 0, 0, 0, 0, 0, 1, 0);
    private static final VoiceParams MALE = new VoiceParams(1, 0, 0, 0, 0, 0, 0, 1, 0);
    private static final VoiceParams CHILD = new VoiceParams(0, 0, 1, 0, 0, 0, 0, 1, 0);

    @Test
    void rangesPerBodyAndMixed() {
        assertArrayEquals(new float[] {55, 76}, PitchFolder.range(FEMALE));
        assertArrayEquals(new float[] {45, 67}, PitchFolder.range(MALE));
        assertArrayEquals(new float[] {58, 79}, PitchFolder.range(CHILD));
        assertArrayEquals(new float[] {55, 76}, PitchFolder.range(new VoiceParams(0, 0, 0, 0, 0, 0, 0, 1, 0)), "all zero = female");
        float[] even = PitchFolder.range(new VoiceParams(1, 1, 0, 0, 0, 0, 0, 1, 0));
        assertEquals(50, even[0], 1e-4);
        assertEquals(71.5, even[1], 1e-4);
        float[] weighted = PitchFolder.range(new VoiceParams(3, 1, 0, 0, 0, 0, 0, 1, 0));
        assertEquals(47.5, weighted[0], 1e-4, "weights are normalized, not summed");
    }

    @Test
    void notesInRangeStayAndOthersMoveByWholeOctaves() {
        PitchFolder f = new PitchFolder();
        assertEquals(60, f.fold(1, 60, false, FEMALE));
        assertEquals(64, f.fold(1, 40, false, FEMALE));
        assertEquals(72, f.fold(1, 84, false, FEMALE));
        assertEquals(66, f.fold(1, 90, false, FEMALE));
        assertEquals(60.5f, f.fold(1, 60.5f, false, FEMALE), "fractions are kept");
        assertEquals(52, f.fold(2, 40, false, MALE));
        assertEquals(72, f.fold(3, 84, false, CHILD));
    }

    @Test
    void aPhraseKeepsOneOffsetUntilANoteLeavesTheRangeByMoreThanThree() {
        PitchFolder f = new PitchFolder();
        assertEquals(64, f.fold(1, 40, false, FEMALE)); // +24 from the first note
        assertEquals(67, f.fold(1, 43, true, FEMALE));
        assertEquals(71, f.fold(1, 47, true, FEMALE));
        assertEquals(74, f.fold(1, 50, true, FEMALE));
        assertEquals(78, f.fold(1, 54, true, FEMALE), "2 over the top is within the slack: no octave jump inside the phrase");
        assertEquals(56, f.fold(1, 56, true, FEMALE), "80 would be 4 over: refolded");
        assertEquals(64, f.fold(1, 40, false, FEMALE), "a fresh attack starts a new phrase");
    }

    @Test
    void voicesAreIndependentAndForgettingDropsThePhrase() {
        PitchFolder f = new PitchFolder();
        assertEquals(64, f.fold(1, 40, false, FEMALE));
        assertEquals(52, f.fold(2, 40, false, MALE));
        assertEquals(67, f.fold(1, 43, true, FEMALE));
        assertEquals(55, f.fold(2, 43, true, MALE));
        f.forget(1);
        assertEquals(55, f.fold(1, 43, true, FEMALE), "a glide without a phrase folds from its own note");
    }

    @Test
    void foldFirstIsWhatAPhraseStartWouldSing() {
        assertEquals(64, PitchFolder.foldFirst(40, FEMALE));
        assertEquals(66, PitchFolder.foldFirst(90, FEMALE));
        assertEquals(60, PitchFolder.foldFirst(60, FEMALE));
    }
}
