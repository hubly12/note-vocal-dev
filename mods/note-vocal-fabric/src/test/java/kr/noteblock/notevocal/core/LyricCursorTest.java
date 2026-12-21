package kr.noteblock.notevocal.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class LyricCursorTest {
    private static List<String> labels(String line) {
        return LyricCursor.parse(line).stream().map(LyricCursor.Syllable::label).toList();
    }

    @Test
    void hangulIsOneNotePerSyllable() {
        assertEquals(List.of("학", "교", "종", "이", "땡", "땡", "땡"), labels("학교 종이 땡땡땡"));
        assertEquals(List.of("어", "서", "모", "이", "자"), labels("어서, 모이자!"));
    }

    @Test
    void latinSplitsAtHyphenAndMelismaIsATilde() {
        assertEquals(List.of("hel", "lo", "wor", "ld"), labels("hel-lo wor-ld"));
        assertEquals(List.of("라", "~", "~", "라"), labels("라~~ 라"));
        assertTrue(LyricCursor.parse("a~").get(1).melisma());
    }

    @Test
    void longRunsAreCutAtEightBytes() {
        List<String> parts = labels("abcdefghijkl");
        assertEquals(List.of("abcdefgh", "ijkl"), parts);
        for (String p : labels("한글abc가나다defghijklm")) assertTrue(p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 8);
    }

    @Test
    void cursorAdvancesBacksAndStops() {
        LyricCursor c = new LyricCursor("가나");
        assertEquals("가", c.current().text());
        assertFalse(c.back(), "no step back from the start");
        assertTrue(c.advance());
        assertEquals("나", c.current().text());
        assertTrue(c.advance());
        assertTrue(c.done());
        assertNull(c.current());
        assertFalse(c.advance(), "no step past the end");
        assertTrue(c.back());
        assertEquals("나", c.current().text());
        c.seek(99);
        assertTrue(c.done());
        assertEquals("[가] 나", new LyricCursor("가나").render(2, 2));
    }

    @Test
    void emptyLineIsDoneAtOnce() {
        assertTrue(new LyricCursor("  ,. ").done());
    }
}
