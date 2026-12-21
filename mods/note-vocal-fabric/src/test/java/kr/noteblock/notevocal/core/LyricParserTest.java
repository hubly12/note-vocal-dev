package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.Pronouncer;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.core.LyricCursor.Syllable;
import kr.noteblock.notevocal.voice.Pronouncer.Piece;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The splitting rules against a fixed dictionary (the engine's own answers are checked in {@code EnglishLyricsTest}). */
class LyricParserTest {
    private static Piece p(String text, String phon, int stress) {
        return new Piece(text, phon, stress);
    }

    static final Map<String, List<Piece>> DICT = Map.of(
        "twinkle", List.of(p("twin", "t.w|ɪ|ŋ", 1), p("kle", "k|ə|l", 0)),
        "little", List.of(p("lit", "l|ɪ|", 1), p("tle", "t|ə|l", 0)),
        "star", List.of(p("star", "s.t|ɑ|ɹ", 1)),
        "fire", List.of(p("fire", "f|aɪ|", 1), p("~", "|ɚ|", 0)),
        "every", List.of(p("e", "|ɛ|", 1), p("ve", "v|ɚ|", 0), p("ry", "|i|", 0)),
        "you", List.of(p("you", "j|u|", 1)),
        "to", List.of(p("to", "t|u|", 0)));
    static final Pronouncer FAKE = w -> DICT.getOrDefault(w, List.of());

    private static List<Syllable> parse(String text) {
        return new LyricParser(FAKE).parse(LyricText.clean(text, true));
    }

    private static List<String> labels(List<Syllable> s) {
        return s.stream().map(Syllable::label).toList();
    }

    @Test
    void aWordIsSplitByItsPronunciationAndKeepsTheSyllablesPhonemes() {
        List<Syllable> s = parse("twinkle twinkle little star");
        assertEquals(List.of("twin", "kle", "twin", "kle", "lit", "tle", "star"), labels(s));
        assertEquals("k|ə|l", s.get(1).phon(), "the kle of twinkle is sung /kəl/");
        assertEquals("t|ə|l", s.get(5).phon());
        assertEquals(List.of(0, 0, 1, 1, 2, 2, 3), s.stream().map(Syllable::word).toList());
    }

    @Test
    void aWordTheEngineDoesNotReadFallsBackToChunksAndHangulIsOneNoteEach() {
        assertEquals(List.of("abcdefgh", "ijkl"), labels(parse("abcdefghijkl")));
        assertEquals(List.of("학", "교", "종"), labels(parse("[후렴] 학교, 종")));
        assertTrue(parse("학교").stream().allMatch(x -> x.phon().isEmpty()));
        assertEquals(List.of("hel", "lo"), labels(parse("hel-lo")), "an unknown word split at the typed hyphen");
    }

    @Test
    void aTypedHyphenDecidesTheBreaksAndTheDictionaryStillPronounces() {
        // every = e·ve·ry in the dictionary; ev-ery puts e+ve on one note and ry on the next, eve-ry the same split by letters
        List<Syllable> a = parse("ev-ery");
        assertEquals(List.of("ev", "ery"), labels(a));
        assertEquals("|ɛ|v.ɹ", a.get(0).phon(), "e and ve share a note: one vowel, the consonants kept, the r-coloured vowel's r kept");
        assertEquals("|i|", a.get(1).phon());
        assertEquals(List.of("eve", "ry"), labels(parse("eve-ry")));
        List<Syllable> b = parse("e-very");
        assertEquals(List.of("e", "very"), labels(b));
        assertEquals("v.ɹ|i|", b.get(1).phon(), "ve and ry share a note: the plain vowel stays, the r of the r-coloured one goes before it");
        // more parts typed than the dictionary has syllables there: the middle part is a held note
        List<Syllable> over = parse("tw-in-kle");
        assertEquals(List.of("tw", "~", "kle"), labels(over));
        assertTrue(over.get(1).melisma());
        assertEquals("k|ə|l", over.get(2).phon());
    }

    @Test
    void equalsSignPutsTheWholeTokenOnOneNote() {
        List<Syllable> fire = parse("=fire");
        assertEquals(1, fire.size());
        assertEquals("fire", fire.getFirst().label());
        assertEquals("f|aɪ|ɹ", fire.getFirst().phon());
        List<Syllable> toYou = parse("to=you star");
        assertEquals(List.of("toyou", "star"), labels(toYou));
        assertEquals("t.j|u|", toYou.getFirst().phon(), "the stressed vowel of to=you is you's, the t of to stays before it");
        assertEquals(1, parse("fire=").size());
    }

    @Test
    void tildeAndLoneHyphenAreMelismaAndLineBreaksAreWordBreaks() {
        List<Syllable> s = parse("star ~ star - star~");
        assertEquals(List.of("star", "~", "star", "~", "star", "~"), labels(s));
        assertTrue(s.get(1).melisma() && s.get(3).melisma() && s.get(5).melisma());
        List<Syllable> lines = parse("little star\nyou");
        assertEquals(List.of(0, 0, 0, 1), lines.stream().map(Syllable::line).toList());
        assertEquals("lit·tle star\nyou", previewOf(lines));
    }

    private static String previewOf(List<Syllable> s) {
        StringBuilder sb = new StringBuilder();
        Syllable prev = null;
        for (Syllable y : s) {
            if (prev != null) sb.append(y.line() != prev.line() ? '\n' : y.word() != prev.word() ? ' ' : '·');
            sb.append(y.label());
            prev = y;
        }
        return sb.toString();
    }

    @Test
    void aSplitWordKeepsItsDigraphsTogether() {
        Pronouncer birthday = w -> w.equals("birthday") ? List.of(p("birt", "b|ɝ|θ", 1), p("hday", "d|eɪ|", 0)) : List.of();
        assertEquals(List.of("birth", "day"), labels(new LyricParser(birthday).parse("birthday")));
    }

    @Test
    void phonMergeKeepsTheStressedVowelAndEveryConsonantInOrder() {
        Piece m = PhonMerge.merge(List.of(p("peop", "p|i|", 1), p("le", "p|ə|l", 0)), 8);
        assertEquals("p|i|p.l", m.phon());
        assertEquals("people", m.text());
        assertEquals("|aʊ|ɹ", PhonMerge.merge(List.of(p("hour", "|aʊ|", 1), p("~", "|ɚ|", 0)), 8).phon());
        assertEquals("d|eɪ|", PhonMerge.merge(List.of(p("a", "|ə|", 0), p("day", "d|eɪ|", 1)), 8).phon(), "an unstressed vowel before the stressed one is given up");
        assertEquals("", PhonMerge.merge(List.of(p("abcdefghijklmnopqr", "", 0)), 8).phon());
    }
}
