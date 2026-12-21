package kr.noteblock.notevocal.voice;

/**
 * A note block's own voice settings (protocol 3): each field that is set replaces the same field of the block's voice for this block only; a null field
 * follows the voice. Bits on the wire: 0 male, 1 female, 2 child, 3 vibratoCents, 4 vibratoHz, 5 breathy, 6 ring, 7 volume, 8 transpose.
 */
public record VoiceOverride(Float male, Float female, Float child, Float vibratoCents, Float vibratoHz, Float breathy, Float ring, Float volume,
                            Integer transpose) {
    public static final int FIELDS = 9, ALL = (1 << FIELDS) - 1;
    public static final VoiceOverride NONE = new VoiceOverride(null, null, null, null, null, null, null, null, null);
    /** Field names (Korean, as the editors show them) and the ranges the server clamps to; transpose is bit 8. */
    public static final String[] NAMES = {"남성", "여성", "어린이", "떨림 깊이", "떨림 속도", "숨소리", "울림", "음량", "음높이 이동"};
    public static final float[] MAX = {1, 1, 1, 100, 10, 1, 1, 2, 24};

    public boolean isEmpty() {
        return mask() == 0;
    }

    public int mask() {
        int m = 0;
        for (int i = 0; i < FIELDS; i++) if (get(i) != null) m |= 1 << i;
        return m;
    }

    /** The field by bit as a number (transpose too), or null when it follows the voice. */
    public Float get(int bit) {
        return switch (bit) {
            case 0 -> male; case 1 -> female; case 2 -> child; case 3 -> vibratoCents; case 4 -> vibratoHz;
            case 5 -> breathy; case 6 -> ring; case 7 -> volume; default -> transpose == null ? null : Float.valueOf(transpose);
        };
    }

    /** Built from one value per bit (null = follows the voice). */
    public static VoiceOverride of(Float[] v) {
        return new VoiceOverride(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8] == null ? null : Integer.valueOf(Math.round(v[8])));
    }

    public VoiceOverride with(int bit, Float value) {
        Float[] v = new Float[FIELDS];
        for (int i = 0; i < FIELDS; i++) v[i] = get(i);
        v[bit] = value;
        return of(v);
    }

    /** The voice's parameters with this block's fields on top, clamped like a voice. */
    public VoiceParams apply(VoiceParams base) {
        if (isEmpty()) return base;
        return new VoiceParams(male != null ? male : base.male(), female != null ? female : base.female(), child != null ? child : base.child(),
            vibratoCents != null ? vibratoCents : base.vibratoCents(), vibratoHz != null ? vibratoHz : base.vibratoHz(),
            breathy != null ? breathy : base.breathy(), ring != null ? ring : base.ring(), volume != null ? volume : base.volume(),
            transpose != null ? transpose : base.transpose()).clamped();
    }

    /** What a voice has in this field, as the editors' starting value. */
    public static float of(VoiceParams p, int bit) {
        return switch (bit) {
            case 0 -> p.male(); case 1 -> p.female(); case 2 -> p.child(); case 3 -> p.vibratoCents(); case 4 -> p.vibratoHz();
            case 5 -> p.breathy(); case 6 -> p.ring(); case 7 -> p.volume(); default -> p.transpose();
        };
    }
}
