package kr.noteblock.notevocal.voice;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.NoteScheduler.Action;
import java.util.List;
import org.junit.jupiter.api.Test;

class NoteSchedulerTest {
    private static VocalData data(int mode, int ms) {
        return new VocalData("가", 1, mode, ms, 0, 0, false);
    }

    @Test
    void legatoGlidesIntoTheNextNote() {
        NoteScheduler s = new NoteScheduler();
        assertFalse(s.sing(1, data(0, 0), 60, 0, 1).getFirst().note().legato(), "the first note attacks");
        List<Action> next = s.sing(1, data(0, 0), 62, 500, 2);
        assertEquals(1, next.size());
        assertTrue(next.getFirst().note().legato(), "next note of a legato note glides");
    }

    @Test
    void detachedReattacksAndFixedEnds() {
        NoteScheduler s = new NoteScheduler();
        s.sing(1, data(1, 0), 60, 0, 1);
        assertFalse(s.sing(1, data(1, 0), 62, 500, 2).getFirst().note().legato(), "after a detached note: fresh attack");
        NoteScheduler f = new NoteScheduler();
        f.sing(2, data(2, 400), 60, 1000, 1);
        assertTrue(f.advance(1399).isEmpty());
        List<Action> off = f.advance(1400);
        assertEquals(1, off.size());
        assertTrue(off.getFirst().isRelease());
        assertEquals(1400, off.getFirst().atMs(), 0.001);
        assertFalse(f.sing(2, data(2, 400), 62, 5000, 2).getFirst().note().legato(), "after the release a note attacks");
    }

    @Test
    void holdsAtMostFourSecondsAndThenAttacksFresh() {
        NoteScheduler s = new NoteScheduler();
        s.sing(1, data(0, 0), 60, 0, 1);
        assertTrue(s.advance(3999).isEmpty());
        List<Action> off = s.advance(4000);
        assertEquals(1, off.size());
        assertTrue(off.getFirst().isRelease());
        assertFalse(s.sing(1, data(0, 0), 62, 4500, 2).getFirst().note().legato(), "a legato note that timed out does not glide");
    }

    @Test
    void releaseComesBeforeTheNextNoteWhenBothAreDue() {
        NoteScheduler s = new NoteScheduler();
        s.sing(1, data(2, 100), 60, 0, 1);
        List<Action> out = s.sing(1, data(0, 0), 62, 100, 2);
        assertTrue(out.getFirst().isRelease(), "the earlier note is released first");
        assertFalse(out.getLast().isRelease());
        assertFalse(out.getLast().note().legato());
    }

    @Test
    void sameTickLaterNoteWinsWithoutGlide() {
        NoteScheduler s = new NoteScheduler();
        s.sing(1, data(0, 0), 60, 0, 7);
        Action later = s.sing(1, data(0, 0), 64, 10, 7).getLast();
        assertFalse(later.note().legato(), "two notes of one voice in one tick: a fresh attack replaces the first");
        assertEquals(64, later.note().midi());
    }

    @Test
    void voicesAreIndependentAndBendOutReleasesEarly() {
        NoteScheduler s = new NoteScheduler();
        s.sing(1, data(2, 1000), 60, 0, 1);
        assertFalse(s.sing(2, data(0, 0), 60, 10, 1).getLast().note().legato());
        s.sing(3, new VocalData("가", 3, 2, 1000, 0, 8, false), 60, 0, 1);
        List<Action> offs = s.advance(900);
        assertEquals(1, offs.size());
        assertEquals(850, offs.getFirst().atMs(), 0.001, "bend out: note_off 150 ms early so the slide ends on the length");
        assertEquals(2f, new NoteScheduler().sing(1, new VocalData("가", 1, 0, 0, 0, 8, false), 60, 0, 1).getFirst().note().bendOutSemitones());
    }

    @Test
    void forgetAndReleaseAll() {
        NoteScheduler s = new NoteScheduler();
        s.sing(1, data(0, 0), 60, 0, 1);
        s.sing(2, data(0, 0), 60, 0, 1);
        s.forget(1);
        assertFalse(s.sounding(1));
        List<Action> all = s.releaseAll(50);
        assertEquals(1, all.size());
        assertEquals(2, all.getFirst().voiceId());
        assertTrue(Double.isNaN(s.nextRelease()));
    }
}
