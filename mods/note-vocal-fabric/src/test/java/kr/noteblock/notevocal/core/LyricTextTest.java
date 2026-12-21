package kr.noteblock.notevocal.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class LyricTextTest {
    @Test
    void sectionTagsRepeatMarksAndAsidesAreRemovedWhenAsked() {
        String raw = "[Verse 1]\nTwinkle, twinkle, little star (x2)\nHow I wonder what you are\n\n[Chorus]\nUp above the world so high ×2\n(ooh, yeah)";
        assertEquals("Twinkle twinkle little star\nHow I wonder what you are\nUp above the world so high", LyricText.clean(raw, true));
        assertEquals("Verse 1\nTwinkle twinkle little star x2\nHow I wonder what you are\nChorus\nUp above the world so high 2\nooh yeah", LyricText.clean(raw, false),
            "with the option off the words inside brackets stay (only the bracket characters go)");
    }

    @Test
    void curlyQuotesApostrophesEmojiAndPunctuation() {
        assertEquals("don't stop believin' 'cause", LyricText.clean("don’t stop “believin’” ‘cause", true).replace("\"", ""));
        assertEquals("love you more", LyricText.clean("love 💖 you… more 🎵!", true));
        assertEquals("one two three", LyricText.clean("one,two;three", true), "punctuation between words is a gap");
        assertEquals("a b", LyricText.clean("a — b", true), "dashes are gaps");
        assertEquals("star how", LyricText.clean("star—how", true));
    }

    @Test
    void lineBreaksAreKeptAsLinesAndBlankLinesDropped() {
        assertEquals("a b\nc d", LyricText.clean("a b\r\n\r\n  \nc d\r\n", true));
        assertEquals("", LyricText.clean(" \n [Intro] \n", true));
        assertEquals("", LyricText.clean(null, true));
    }

    @Test
    void lyricMarksSurvive() {
        assertEquals("ev-ery =fire la~ - ~", LyricText.clean("ev-ery =fire la~ - ~", true));
        assertEquals("a b", LyricText.clean("a -- b", true), "a run of hyphens is a gap, not a held note");
        assertEquals("한글 가사\n학교", LyricText.clean("[후렴]\n한글, 가사!\n(x2) 학교", true));
    }
}
