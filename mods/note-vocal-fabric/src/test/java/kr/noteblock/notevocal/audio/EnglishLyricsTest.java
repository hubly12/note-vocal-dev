package kr.noteblock.notevocal.audio;

import kr.noteblock.notevocal.engine.Synth;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.core.LyricCursor.Syllable;
import kr.noteblock.notevocal.core.LyricParser;
import kr.noteblock.notevocal.core.LyricText;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** English lyrics through the real engine and the bundled CMUdict. Skipped without the native library. */
class EnglishLyricsTest {
    static NativeLibrary lib;
    static LyricParser parser;

    @BeforeAll
    static void load() throws Exception {
        String dll = System.getProperty("notevocal.dll");
        Assumptions.assumeTrue(dll != null && Files.isRegularFile(Path.of(dll)), "no native DLL built");
        lib = NativeLibrary.open(Path.of(dll));
        try (InputStream in = EnglishLyricsTest.class.getResourceAsStream("/notevocal/cmudict.txt.gz")) {
            assertNotNull(in, "the dictionary is in the jar");
            lib.loadEnglish(new GZIPInputStream(in).readAllBytes());
        }
        assertTrue(lib.englishLoaded());
        parser = new LyricParser(w -> kr.noteblock.notevocal.voice.WordLines.parse(lib.word(w, 0)));
    }

    private static List<Syllable> split(String text) {
        return parser.parse(LyricText.clean(text, true));
    }

    private static String spelled(List<Syllable> s) {
        StringBuilder sb = new StringBuilder();
        for (Syllable y : s) if (!y.label().equals("~")) sb.append(y.label());
        return sb.toString();
    }

    @Test
    void commonWordsSplitIntoTheSyllablesTheyAreSungIn() {
        record Case(String word, int notes) {
        }
        for (Case c : List.of(new Case("twinkle", 2), new Case("little", 2), new Case("beautiful", 3), new Case("fire", 2), new Case("hour", 2), new Case("people", 2),
            new Case("I", 1), new Case("a", 1), new Case("the", 1), new Case("don't", 1), new Case("singing", 2), new Case("star", 1), new Case("hello", 2), new Case("birthday", 2))) {
            List<Syllable> s = split(c.word());
            assertEquals(c.notes(), s.size(), c.word() + " -> " + s);
            assertEquals(c.word().toLowerCase(), spelled(s).toLowerCase(), "the labels spell the word: " + s);
            assertTrue(s.stream().noneMatch(y -> y.phon().isEmpty()), c.word() + " has a pronunciation for every note");
            assertTrue(s.stream().allMatch(y -> y.label().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 8));
        }
    }

    @Test
    void theKleOfTwinkleIsSungAsItsWordSaysAndNotAsKleAlone() {
        List<Syllable> little = split("little"), lemon = split("lemon");
        assertTrue(little.get(1).phon().contains("ə"), "the le of little is a schwa: " + little.get(1).phon());
        assertTrue(lemon.get(0).phon().contains("ɛ"), "the le of lemon is not: " + lemon.get(0).phon());
        assertNotEquals(little.get(1).phon(), lemon.get(0).phon());
        // what reaches the engine differs from the spelling and the audio differs
        VocalData kle = new VocalData("kle", 1, 0, 0, 0, 0, false, split("twinkle").get(1).phon());
        assertTrue(kle.singText().startsWith("\u0002"));
        assertNotEquals(kle.syllable(), kle.singText());
        float[] spelling = render("kle"), pronounced = render(kle.singText());
        double diff = 0, energy = 0;
        for (int i = 0; i < spelling.length; i++) {
            diff += Math.abs(spelling[i] - pronounced[i]);
            energy += Math.abs(pronounced[i]);
        }
        assertTrue(energy > 10, "the pronunciation is audible");
        assertTrue(diff > 0.2 * energy, "the pronunciation sounds different from the spelling read alone");
    }

    private static float[] render(String text) {
        kr.noteblock.notevocal.api.AudioHost.NativeVoice v = lib.create(48000, 1);
        VoiceParams d = VoiceParams.DEFAULT;
        try {
            v.setParams(d.male(), d.female(), d.child(), d.vibratoCents(), d.vibratoHz(), d.breathy(), d.ring(), d.volume());
            assertEquals(0, v.noteOn(text, 64, 0.9f, false, false, 0, 0));
            float[] out = new float[48000 / 4], block = new float[256];
            for (int i = 0; i + 256 <= out.length; i += 256) {
                v.render(block, 256);
                System.arraycopy(block, 0, out, i, 256);
            }
            return out;
        } finally {
            lib.free(v);
        }
    }

    @Test
    void aMadeUpWordGoesThroughLetterToSound() {
        List<Syllable> s = split("zorbleflant");
        assertTrue(s.size() >= 2, s.toString());
        assertEquals("zorbleflant", spelled(s));
        assertTrue(s.stream().noneMatch(y -> y.phon().isEmpty()));
    }

    @Test
    void theOverrideSymbolsDecideTheNotes() {
        assertEquals(1, split("=fire").size(), "= keeps a word on one note");
        assertEquals(1, split("fire=").size());
        assertEquals(1, split("to=you").size());
        assertEquals(2, split("fire").size(), "the dictionary has two syllables");
        assertEquals(List.of("ev", "ery"), split("ev-ery").stream().map(Syllable::label).toList());
        assertEquals(List.of("eve", "ry"), split("eve-ry").stream().map(Syllable::label).toList());
        assertEquals(4, split("star ~ star -").size(), "star, ~, star, - : the held notes are melisma");
        assertTrue(split("star ~").get(1).melisma());
    }

    @Test
    void aWholeSongSplitsInTheNumberOfNotesYouWouldSingIt() {
        assertEquals(7, split("twinkle twinkle little star").size());
        assertEquals(6, split("happy birthday to you").size());
        List<Syllable> pasted = split("[Verse 1]\nTwinkle, twinkle, little star\nHow I wonder what you are\n\n[Chorus]\nUp above the world so high (x2)");
        assertEquals(7 + 7 + 7, pasted.size(), "tags, blank lines, punctuation and (x2) are gone; every word is split by its pronunciation");
    }
}
