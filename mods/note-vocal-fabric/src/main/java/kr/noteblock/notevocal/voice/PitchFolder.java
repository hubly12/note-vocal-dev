package kr.noteblock.notevocal.voice;

import java.util.HashMap;
import java.util.Map;

/**
 * Folds a note by whole octaves into the comfortable range of a voice's body (docs/vocal-mod-spike.md, "Oversampling and
 * pitch": notes far outside a body's range sing wrong or unvoiced). The range is the body-mix weighted mean of
 * female 55..76, male 45..67, child 58..79 (all weights 0 = female).
 *
 * <p>A phrase is a run of glided notes of one voice key: its fold offset is chosen from the first note and kept while the notes
 * stay within {@link #SLACK} semitones of the range, so a melody does not jump octaves in the middle; a note beyond that
 * refolds. A fresh attack starts a new phrase.
 */
public final class PitchFolder {
    public static final float FEMALE_LO = 55, FEMALE_HI = 76, MALE_LO = 45, MALE_HI = 67, CHILD_LO = 58, CHILD_HI = 79;
    public static final float SLACK = 3;

    private final Map<Integer, Integer> offsets = new HashMap<>();

    /** {lo, hi} of the body mix of {@code p}. */
    public static float[] range(VoiceParams p) {
        float m = Math.max(0, p.male()), f = Math.max(0, p.female()), c = Math.max(0, p.child());
        float sum = m + f + c;
        if (sum <= 0) {
            m = 0;
            f = 1;
            c = 0;
            sum = 1;
        }
        return new float[] {(m * MALE_LO + f * FEMALE_LO + c * CHILD_LO) / sum, (m * MALE_HI + f * FEMALE_HI + c * CHILD_HI) / sum};
    }

    /** The whole-octave shift (in semitones) of the smallest size that puts {@code midi} into {@code lo..hi}. */
    static int shiftInto(float midi, float lo, float hi) {
        int n = 0;
        if (midi < lo) n = (int) Math.ceil((lo - midi) / 12.0);
        else if (midi > hi) n = -(int) Math.ceil((midi - hi) / 12.0);
        return n * 12;
    }

    /** The folded pitch of a note that starts a phrase, for display (no state). */
    public static float foldFirst(float midi, VoiceParams p) {
        float[] r = range(p);
        return midi + shiftInto(midi, r[0], r[1]);
    }

    /**
     * Folds {@code midi} for voice {@code key}. {@code glide} = the note joins the sounding one (same phrase).
     */
    public float fold(int key, float midi, boolean glide, VoiceParams p) {
        float[] r = range(p);
        Integer offset = glide ? offsets.get(key) : null;
        if (offset != null) {
            float folded = midi + offset;
            if (folded >= r[0] - SLACK && folded <= r[1] + SLACK) return folded;
        }
        int shift = shiftInto(midi, r[0], r[1]);
        offsets.put(key, shift);
        return midi + shift;
    }

    public void forget(int key) {
        offsets.remove(key);
    }

    public void clear() {
        offsets.clear();
    }
}
