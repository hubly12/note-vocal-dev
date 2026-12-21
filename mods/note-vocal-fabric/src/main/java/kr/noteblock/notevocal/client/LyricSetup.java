package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.core.LyricCursor.Syllable;
import kr.noteblock.notevocal.core.LyricParser;
import kr.noteblock.notevocal.core.LyricText;
import kr.noteblock.notevocal.voice.Pronouncer;
import java.util.List;

/** Pasted or typed lyrics to notes: cleaned, then split by the engine's pronunciation of the chosen language. */
final class LyricSetup {
    private LyricSetup() {
    }

    static List<Syllable> split(String raw, boolean dropTags, int lang) {
        return split(raw, dropTags, Phonetics.pronouncer(lang));
    }

    static List<Syllable> split(String raw, boolean dropTags, Pronouncer pronouncer) {
        return new LyricParser(pronouncer).parse(LyricText.clean(raw, dropTags));
    }

    /**
     * The preview: one line per lyric line, syllables of a word joined with {@code ·}, words with spaces. {@code twin·kle twin·kle lit·tle star}.
     */
    static String preview(List<Syllable> syllables) {
        StringBuilder sb = new StringBuilder();
        Syllable prev = null;
        for (Syllable s : syllables) {
            if (prev != null) {
                if (s.line() != prev.line()) sb.append('\n');
                else if (s.word() != prev.word()) sb.append(' ');
                else sb.append('·');
            }
            sb.append(s.label());
            prev = s;
        }
        return sb.toString();
    }

    static int lines(List<Syllable> syllables) {
        return syllables.isEmpty() ? 0 : syllables.getLast().line() - syllables.getFirst().line() + 1;
    }
}
