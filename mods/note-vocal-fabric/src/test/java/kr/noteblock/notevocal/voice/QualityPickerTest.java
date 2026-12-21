package kr.noteblock.notevocal.voice;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class QualityPickerTest {
    private static final VoiceParams FEMALE = new VoiceParams(0, 1, 0, 0, 0, 0, 0, 1, 0);
    private static final VoiceParams MALE = new VoiceParams(1, 0, 0, 0, 0, 0, 0, 1, 0);
    private static final VoiceParams CHILD = new VoiceParams(0, 0, 1, 0, 0, 0, 0, 1, 0);

    @Test
    void thresholdsPerBodyAndMixed() {
        assertEquals(72, QualityPicker.threshold(FEMALE));
        assertEquals(62, QualityPicker.threshold(MALE));
        assertEquals(75, QualityPicker.threshold(CHILD));
        assertEquals(72, QualityPicker.threshold(new VoiceParams(0, 0, 0, 0, 0, 0, 0, 1, 0)), "all zero = female");
        assertEquals(67, QualityPicker.threshold(new VoiceParams(1, 1, 0, 0, 0, 0, 0, 1, 0)));
        assertEquals(64.5f, QualityPicker.threshold(new VoiceParams(3, 1, 0, 0, 0, 0, 0, 1, 0)), 1e-4);
    }

    @Test
    void aNewPhraseIsHighAtOrAboveTheThresholdOnly() {
        QualityPicker q = new QualityPicker();
        assertFalse(q.choose(1, 60, false, false, FEMALE));
        assertFalse(q.choose(1, 71.9f, false, false, FEMALE));
        assertTrue(q.choose(1, 72, false, false, FEMALE));
        assertTrue(q.choose(2, 62, false, false, MALE));
        assertFalse(q.choose(2, 61, false, false, MALE));
    }

    @Test
    void aGlidedNoteStaysOnThePhrasesEngine() {
        QualityPicker q = new QualityPicker();
        assertTrue(q.choose(1, 60, true, true, FEMALE), "a high phrase stays high when the melody comes down");
        assertFalse(q.choose(1, 80, true, false, FEMALE), "a light phrase does not switch mid-legato even for a high note");
    }

    @Test
    void aHighNoteInALightPhraseMakesTheNextFreshAttackHigh() {
        QualityPicker q = new QualityPicker();
        assertFalse(q.choose(1, 73, true, false, FEMALE), "72 + 1 is below threshold + 3: nothing is remembered");
        assertFalse(q.choose(1, 60, false, false, FEMALE));
        assertFalse(q.choose(1, 75, true, false, FEMALE), "no switch inside the phrase");
        assertTrue(q.choose(1, 60, false, false, FEMALE), "threshold + 3 was reached: the next fresh attack is high, even though it is low");
        assertFalse(q.choose(1, 60, false, false, FEMALE), "only once");
        assertFalse(q.choose(2, 60, false, false, FEMALE), "another voice is not affected");
    }
}
