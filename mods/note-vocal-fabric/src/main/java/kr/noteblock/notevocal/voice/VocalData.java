package kr.noteblock.notevocal.voice;

import java.nio.charset.StandardCharsets;

/**
 * What a note block sings: one syllable on a voice and how long it is held. Length modes: 0 legato until the next note of
 * the same voice (the next note glides), 1 detached until the next (the next note starts afresh), 2 fixed
 * {@code lengthMs}. Bends are in quarter-semitones.
 *
 * <p>{@code phon} (protocol 2, 0.3.0) is how the syllable is pronounced: {@code onset|nucleus|coda} with IPA segments joined by
 * {@code .}, written by the lyric splitter so that the "kle" of "little" is sung /kəl/ although "kle" alone would read otherwise; the
 * syllable stays the spelling shown as the label. Empty = sing the spelling as before.
 *
 * <p>{@code ext} (protocol 3) is this block's own voice settings: the fields it sets replace the voice's for this block only.
 */
public record VocalData(String syllable, int voiceId, int lengthMode, int lengthMs, int bendIn, int bendOut, boolean melisma, String phon, VoiceOverride ext) {
    public static final int LEGATO = 0, DETACHED = 1, FIXED = 2;
    public static final int MAX_SYLLABLE_BYTES = 8, MAX_PHON_BYTES = 32, MIN_FIXED_MS = 30, MAX_FIXED_MS = 8000, MAX_BEND = 48;

    public VocalData {
        if (syllable == null) syllable = "";
        if (phon == null || melisma) phon = "";
        if (ext == null) ext = VoiceOverride.NONE;
    }

    public VocalData(String syllable, int voiceId, int lengthMode, int lengthMs, int bendIn, int bendOut, boolean melisma, String phon) {
        this(syllable, voiceId, lengthMode, lengthMs, bendIn, bendOut, melisma, phon, VoiceOverride.NONE);
    }

    public VocalData(String syllable, int voiceId, int lengthMode, int lengthMs, int bendIn, int bendOut, boolean melisma) {
        this(syllable, voiceId, lengthMode, lengthMs, bendIn, bendOut, melisma, "", VoiceOverride.NONE);
    }

    /** True when the server would accept this (same rules as the plugin): used before sending and by the editors. */
    public boolean valid() {
        int bytes = syllable.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_SYLLABLE_BYTES || (bytes == 0 && !melisma)) return false;
        if (phon.getBytes(StandardCharsets.UTF_8).length > MAX_PHON_BYTES || phon.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) return false;
        if (voiceId <= 0 || lengthMode < 0 || lengthMode > 2) return false;
        if (lengthMode == FIXED && (lengthMs < MIN_FIXED_MS || lengthMs > MAX_FIXED_MS)) return false;
        return Math.abs(bendIn) <= MAX_BEND && Math.abs(bendOut) <= MAX_BEND;
    }

    /** The same data with the length normalised as the server does (lengthMs only matters for fixed). */
    public VocalData normalized() {
        return lengthMode == FIXED ? this : new VocalData(syllable, voiceId, lengthMode, 0, bendIn, bendOut, melisma, phon, ext);
    }

    /** Another spelling: the pronunciation no longer fits it and is dropped. */
    public VocalData withSyllable(String s) {
        return new VocalData(s, voiceId, lengthMode, lengthMs, bendIn, bendOut, melisma, "", ext);
    }

    public VocalData withPhon(String p) {
        return new VocalData(syllable, voiceId, lengthMode, lengthMs, bendIn, bendOut, melisma, p, ext);
    }

    public VocalData withVoice(int id) {
        return new VocalData(syllable, id, lengthMode, lengthMs, bendIn, bendOut, melisma, phon, ext);
    }

    public VocalData withExt(VoiceOverride e) {
        return new VocalData(syllable, voiceId, lengthMode, lengthMs, bendIn, bendOut, melisma, phon, e);
    }

    /** What the engine is asked to sing: the pronunciation when there is one (marked with byte 0x02), else the spelling. */
    public String singText() {
        return phon.isEmpty() ? syllable : "\u0002" + phon;
    }

    /** The label shown above a block. */
    public String label() {
        return melisma && syllable.isEmpty() ? "~" : syllable;
    }
}
