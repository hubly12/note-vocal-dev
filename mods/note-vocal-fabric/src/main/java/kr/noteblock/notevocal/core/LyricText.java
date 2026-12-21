package kr.noteblock.notevocal.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Lyrics pasted from the web, made ready to split into syllables: curly quotes and apostrophes straightened, emoji and symbols dropped,
 * section tags ({@code [Chorus]}, {@code [Verse 1]}), repeat marks ({@code (x2)}, {@code ×2}) and other bracketed asides removed when
 * asked, punctuation turned into spaces, and every line break kept (a line break is a word break). Letters, digits, apostrophes inside
 * words and the lyric marks {@code - ~ =} stay.
 */
public final class LyricText {
    /** The longest lyric the screen accepts, in characters. */
    public static final int MAX_CHARS = 8000;

    private static final Pattern BRACKETED = Pattern.compile("\\[[^\\]\\n]*\\]|\\{[^}\\n]*\\}|\\([^)\\n]*\\)|（[^）\\n]*）|【[^】\\n]*】");
    private static final Pattern REPEAT_AFTER = Pattern.compile("(?i)(?<![\\p{L}\\p{N}])[x×]\\s?\\d{1,2}(?![\\p{L}\\p{N}])");
    private static final Pattern REPEAT_BEFORE = Pattern.compile("(?i)(?<![\\p{L}\\p{N}])\\d{1,2}\\s?[x×](?![\\p{L}\\p{N}])");

    private LyricText() {
    }

    /** @param dropTags remove what is inside {@code [ ]}, {@code ( )}, {@code { }} and repeat marks; false keeps the words inside the brackets */
    public static String clean(String raw, boolean dropTags) {
        if (raw == null) return "";
        String s = raw.replace("\r\n", "\n").replace('\r', '\n');
        s = s.replace('‘', '\'').replace('’', '\'').replace('ʼ', '\'').replace('`', '\'').replace('´', '\'');
        if (dropTags) {
            s = BRACKETED.matcher(s).replaceAll(" ");
            s = REPEAT_AFTER.matcher(s).replaceAll(" ");
            s = REPEAT_BEFORE.matcher(s).replaceAll(" ");
        }
        StringBuilder out = new StringBuilder(s.length());
        int[] cps = s.codePoints().toArray();
        for (int i = 0; i < cps.length; i++) {
            int cp = cps[i];
            if (cp == '\n') {
                out.append('\n');
            } else if (Character.isLetter(cp) || Character.isDigit(cp) || cp == '~' || cp == '=') {
                out.appendCodePoint(cp);
            } else if (cp == '\'') {
                // an apostrophe inside a word (don't) or at its ends (singin', 'cause) belongs to the word
                boolean next = i + 1 < cps.length && Character.isLetter(cps[i + 1]), prev = i > 0 && Character.isLetter(cps[i - 1]);
                out.append(next || prev ? "'" : " ");
            } else if (cp == '-') {
                // a hyphen between letters is a typed break; a lone one is a held note (the parser decides); runs and dashes are spaces
                boolean prev = i > 0 && cps[i - 1] == '-', next = i + 1 < cps.length && cps[i + 1] == '-';
                out.append(prev || next ? " " : "-");
            } else if (Character.isWhitespace(cp) || Character.getType(cp) == Character.SPACE_SEPARATOR) {
                out.append(' ');
            } else {
                // punctuation, symbols, emoji, joiners, variation selectors, control characters: a gap
                out.append(' ');
            }
        }
        List<String> lines = new ArrayList<>();
        for (String line : out.toString().split("\n", -1)) {
            String t = line.replaceAll(" +", " ").strip();
            if (!t.isEmpty()) lines.add(t);
        }
        return String.join("\n", lines);
    }
}
