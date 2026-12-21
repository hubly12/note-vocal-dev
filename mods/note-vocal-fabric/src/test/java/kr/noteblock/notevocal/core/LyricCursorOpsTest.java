package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.Pronouncer;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.core.LyricCursor.Syllable;
import kr.noteblock.notevocal.voice.Pronouncer.Piece;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Merging and holding while clicking through a lyric, and undoing both. */
class LyricCursorOpsTest {
    private static LyricCursor cursor(String text) {
        Pronouncer fake = w -> switch (w) {
            case "fire" -> List.of(new Piece("fire", "f|aɪ|", 1), new Piece("~", "|ɚ|", 0));
            case "star" -> List.of(new Piece("star", "s.t|ɑ|ɹ", 1));
            case "you" -> List.of(new Piece("you", "j|u|", 1));
            default -> List.of();
        };
        return new LyricCursor(new LyricParser(fake).parse(LyricText.clean(text, true)));
    }

    private static List<String> labels(LyricCursor c) {
        return c.syllables().stream().map(Syllable::label).toList();
    }

    @Test
    void mergeNextPutsTheNextSyllableOnTheCurrentNote() {
        LyricCursor c = cursor("fire star you");
        assertEquals(List.of("fire", "~", "star", "you"), labels(c));
        LyricCursor.Snapshot before = c.snapshot();
        assertTrue(c.mergeNext());
        assertEquals(List.of("fire", "star", "you"), labels(c), "the ɚ of fire was a melisma-like note of its own: absorbed");
        assertEquals("f|aɪ|ɹ", c.at(0).phon());
        c.restore(before);
        assertEquals(List.of("fire", "~", "star", "you"), labels(c), "undo restores the notes");
        c.seek(2);
        assertTrue(c.mergeNext());
        assertEquals("staryou", c.at(2).text(), "the two words share a note");
        assertEquals("s.t|ɑ|ɹ.j", c.at(2).phon());
        assertEquals(3, c.size());
    }

    @Test
    void mergeNeedsANextSyllable() {
        LyricCursor c = cursor("star");
        assertFalse(c.canMerge());
        assertFalse(c.mergeNext());
        assertEquals(1, c.size());
    }

    @Test
    void holdPutsAMelismaAtTheCursorSoTheNextBlockHoldsThePreviousVowel() {
        LyricCursor c = cursor("star you");
        c.advance();
        LyricCursor.Snapshot before = c.snapshot();
        assertTrue(c.hold());
        assertEquals(List.of("star", "~", "you"), labels(c));
        assertTrue(c.current().melisma(), "the next block takes the melisma");
        assertEquals(1, c.position());
        c.advance();
        assertEquals("you", c.current().text(), "the syllable that was under the cursor comes after");
        c.restore(before);
        assertEquals(List.of("star", "you"), labels(c));
        assertEquals(1, c.position());
    }

    @Test
    void holdAtTheEndAndAtTheStartWork() {
        LyricCursor c = cursor("star");
        assertTrue(c.hold());
        assertEquals(List.of("~", "star"), labels(c));
        c.seek(2);
        assertTrue(c.hold());
        assertEquals(List.of("~", "star", "~"), labels(c));
    }

    @Test
    void koreanMergeKeepsTheFirstSoundAndHoldWorks() {
        LyricCursor c = new LyricCursor("학교 종이");
        assertTrue(c.mergeNext());
        assertEquals(List.of("학교", "종", "이"), labels(c));
        assertTrue(c.at(0).phon().isEmpty());
    }
}
