package kr.noteblock.notevocal.core;

import java.nio.charset.StandardCharsets;

/** Small text helpers shared by the lyric code. */
final class Chars {
    private Chars() {
    }

    static int bytes(int codePoint) {
        return codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
    }

    static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    /** {@code s} cut after the last whole character that fits in {@code maxBytes} of UTF-8. */
    static String cut(String s, int maxBytes) {
        int used = 0, i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int n = bytes(cp);
            if (used + n > maxBytes) break;
            used += n;
            i += Character.charCount(cp);
        }
        return s.substring(0, i);
    }

    static boolean isHangul(int cp) {
        return (cp >= 0xAC00 && cp <= 0xD7A3) || (cp >= 0x3131 && cp <= 0x318E);
    }

    /** A letter of a Latin-script alphabet (ASCII letters and the accented ones Spanish and Turkish use). */
    static boolean isLatinLetter(int cp) {
        return Character.isLetter(cp) && Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN;
    }
}
