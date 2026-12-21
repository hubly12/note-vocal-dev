package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.Pronouncer;

import kr.noteblock.notevocal.core.LyricCursor.Syllable;
import kr.noteblock.notevocal.voice.Pronouncer.Piece;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits cleaned lyric text ({@link LyricText#clean}) into the notes it is sung on.
 *
 * <ul>
 *   <li>Every Hangul syllable is one note.</li>
 *   <li>A Latin word is split by how it is pronounced: the {@link Pronouncer} gives its syllables, each with the part of the spelling it
 *       carries and its pronunciation, so "twinkle" is {@code twin·kle} and the "kle" is sung /kəl/. Without a pronouncer (or for a word it
 *       does not read) the word is cut into chunks of at most 8 bytes at its hyphens, as before.</li>
 *   <li>{@code -} inside a word is a typed break and decides the notes: {@code ev-ery} is two notes, {@code eve-ry} two others; the
 *       pronunciation is still the dictionary's, spread over the parts you typed (several syllables in one part are put on one note, a
 *       part with none left is held as a melisma).</li>
 *   <li>{@code =} in a token puts the whole token on one note: {@code =fire}, {@code fire=} or {@code to=you}.</li>
 *   <li>A lone {@code ~} or {@code -} is a melisma (the previous vowel again on a new pitch); {@code ~} after a syllable too.</li>
 *   <li>Anything else (kana, Cyrillic, ...) is cut into chunks of at most 8 bytes.</li>
 *   <li>A line break or a space ends a word.</li>
 * </ul>
 */
public final class LyricParser {
    private final Pronouncer pronouncer;

    public LyricParser(Pronouncer pronouncer) {
        this.pronouncer = pronouncer;
    }

    public List<Syllable> parse(String text) {
        List<Syllable> out = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        int word = 0;
        for (int line = 0; line < lines.length; line++) {
            for (String token : lines[line].split("[ \\t]+")) {
                if (token.isEmpty()) continue;
                if (token.equals("-")) {
                    out.add(new Syllable("", true, "", word++, line));
                    continue;
                }
                word = token(token, word, line, out);
            }
        }
        return out;
    }

    /** One whitespace-free token; returns the next word number. */
    private int token(String token, int word, int line, List<Syllable> out) {
        if (token.indexOf('=') >= 0) {
            // one note for everything in the token
            List<Piece> all = new ArrayList<>();
            StringBuilder spelling = new StringBuilder();
            for (String part : token.split("=")) {
                String w = letters(part);
                if (w.isEmpty()) continue;
                spelling.append(w);
                List<Piece> pieces = pronouncer == null ? List.of() : pronouncer.word(w.toLowerCase());
                all.addAll(pieces);
            }
            if (spelling.isEmpty()) return word;
            if (all.isEmpty()) {
                out.add(new Syllable(Chars.cut(spelling.toString(), VocalData.MAX_SYLLABLE_BYTES), false, "", word, line));
            } else {
                Piece merged = PhonMerge.merge(all, VocalData.MAX_SYLLABLE_BYTES);
                // the typed spelling, not the dictionary's pieces: "to=you" shows toyou
                out.add(new Syllable(Chars.cut(spelling.toString(), VocalData.MAX_SYLLABLE_BYTES), false, merged.phon(), word, line));
            }
            return word + 1;
        }
        StringBuilder run = new StringBuilder();
        boolean any = false;
        for (int i = 0; i < token.length(); ) {
            int cp = token.codePointAt(i);
            i += Character.charCount(cp);
            if (Chars.isHangul(cp)) {
                any |= flushLatin(run, word, line, out);
                out.add(new Syllable(new String(Character.toChars(cp)), false, "", word, line));
                any = true;
            } else if (cp == '~') {
                any |= flushLatin(run, word, line, out);
                out.add(new Syllable("", true, "", word, line));
                any = true;
            } else if (Chars.isLatinLetter(cp) || cp == '\'' || cp == '-' || Character.isDigit(cp)) {
                run.appendCodePoint(cp);
            } else {
                any |= flushLatin(run, word, line, out);
                run.appendCodePoint(cp);
                any |= flushOther(run, word, line, out);
            }
        }
        any |= flushLatin(run, word, line, out);
        return any ? word + 1 : word;
    }

    private static String letters(String part) {
        StringBuilder sb = new StringBuilder();
        part.codePoints().filter(cp -> Chars.isLatinLetter(cp) || cp == '\'' || Character.isDigit(cp)).forEach(sb::appendCodePoint);
        return sb.toString();
    }

    private boolean flushOther(StringBuilder run, int word, int line, List<Syllable> out) {
        boolean any = false;
        for (String chunk : chunks(run.toString())) {
            out.add(new Syllable(chunk, false, "", word, line));
            any = true;
        }
        run.setLength(0);
        return any;
    }

    /** A run of letters (and digits, apostrophes, hyphens): one word, typed with hyphens or not. */
    private boolean flushLatin(StringBuilder run, int word, int line, List<Syllable> out) {
        if (run.isEmpty()) return false;
        String raw = run.toString();
        run.setLength(0);
        List<String> parts = new ArrayList<>();
        for (String p : raw.split("-")) if (!p.isEmpty() && !p.equals("'")) parts.add(p);
        if (parts.isEmpty()) return false;
        String joined = String.join("", parts);
        List<Piece> pieces = pronouncer == null || joined.codePoints().anyMatch(Character::isDigit) ? List.of() : pronouncer.word(joined.toLowerCase());
        if (pieces.isEmpty()) {
            // old way: every typed part is cut into chunks of at most 8 bytes
            for (String p : parts) for (String chunk : chunks(p)) out.add(new Syllable(chunk, false, "", word, line));
            return true;
        }
        if (parts.size() == 1) {
            pieces = keepDigraphs(pieces);
            for (Piece p : pieces) out.add(new Syllable(Chars.cut(p.text(), VocalData.MAX_SYLLABLE_BYTES), false, p.phon(), word, line));
            return true;
        }
        // typed breaks: spread the dictionary's syllables over the parts by where their letters are
        int[] partStart = new int[parts.size()];
        int at = 0;
        for (int i = 0; i < parts.size(); i++) {
            partStart[i] = at;
            at += parts.get(i).length();
        }
        List<List<Piece>> groups = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) groups.add(new ArrayList<>());
        int offset = 0, group = 0;
        for (Piece p : pieces) {
            if (!p.text().equals("~")) {
                while (group + 1 < parts.size() && partStart[group + 1] <= offset) group++;
                offset += p.text().length();
            }
            groups.get(group).add(p);
        }
        for (int i = 0; i < parts.size(); i++) {
            String label = Chars.cut(parts.get(i), VocalData.MAX_SYLLABLE_BYTES);
            List<Piece> g = groups.get(i);
            if (g.isEmpty()) {
                out.add(new Syllable("", true, "", word, line)); // more parts typed than syllables: the vowel is held
            } else {
                Piece merged = g.size() == 1 ? g.getFirst() : PhonMerge.merge(g, VocalData.MAX_SYLLABLE_BYTES);
                out.add(new Syllable(label, false, merged.phon(), word, line));
            }
        }
        return true;
    }

    /**
     * The spelling of a split word can cut a digraph in two ("birt|hday"); the sound is right, only the label is odd: the h goes back to the
     * letter it belongs to ("birth|day").
     */
    static List<Piece> keepDigraphs(List<Piece> pieces) {
        if (pieces.size() < 2) return pieces;
        List<Piece> out = new ArrayList<>(pieces);
        for (int i = 0; i + 1 < out.size(); i++) {
            String left = out.get(i).text(), right = out.get(i + 1).text();
            if (left.length() > 1 && right.length() > 1 && Character.toLowerCase(right.charAt(0)) == 'h' && "tscpw".indexOf(Character.toLowerCase(left.charAt(left.length() - 1))) >= 0) {
                out.set(i, new Piece(left + right.charAt(0), out.get(i).phon(), out.get(i).stress()));
                out.set(i + 1, new Piece(right.substring(1), out.get(i + 1).phon(), out.get(i + 1).stress()));
            }
        }
        return out;
    }

    /** A run cut into pieces of at most 8 bytes. */
    static List<String> chunks(String s) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            String piece = Chars.cut(s.substring(i), VocalData.MAX_SYLLABLE_BYTES);
            if (piece.isEmpty()) break;
            out.add(piece);
            i += piece.length();
        }
        return out;
    }
}
