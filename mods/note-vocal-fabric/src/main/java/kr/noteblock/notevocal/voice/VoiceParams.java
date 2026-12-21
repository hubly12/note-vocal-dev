package kr.noteblock.notevocal.voice;

/** A voice's timbre (the native NvParams) and its transposition in semitones, which the mod applies itself. */
public record VoiceParams(float male, float female, float child, float vibratoCents, float vibratoHz, float breathy,
                          float ring, float volume, int transpose) {
    public static final VoiceParams DEFAULT = new VoiceParams(0, 1, 0, 25, 5, 0.1f, 0, 1, 0);

    public VoiceParams clamped() {
        return new VoiceParams(c(male, 0, 1), c(female, 0, 1), c(child, 0, 1), c(vibratoCents, 0, 100), c(vibratoHz, 0, 10),
            c(breathy, 0, 1), c(ring, 0, 1), c(volume, 0, 2), Math.max(-24, Math.min(24, transpose)));
    }

    private static float c(float v, float lo, float hi) {
        return Float.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
    }
}
