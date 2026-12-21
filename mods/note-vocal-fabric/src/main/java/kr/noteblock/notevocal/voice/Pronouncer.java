package kr.noteblock.notevocal.voice;

import java.util.List;

/**
 * Turns one written word into the syllables it is sung in: the engine's English, Spanish or Turkish front end (see
 * {@code nv_word}), or a fake in tests. An empty list means the language does not read this word.
 */
public interface Pronouncer {
    /**
     * @param text   the part of the spelling this syllable carries ({@code twin}, {@code kle}); {@code ~} when it has no letters of its own
     *               (the second syllable of "fire")
     * @param phon   {@code onset|nucleus|coda}, IPA segments joined by {@code .}; empty when it is too long to store
     * @param stress stress of the vowel: 0 none, 1 primary, 2 secondary
     */
    record Piece(String text, String phon, int stress) {
    }

    List<Piece> word(String word);
}
