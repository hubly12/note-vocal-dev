package kr.noteblock.notevocal.voice;

import java.util.HashSet;
import java.util.Set;

/**
 * 음질 자동: which engine a phrase is sung on. High notes use the 고품질 (oversampling 2) engine, the rest 가벼움 (1).
 *
 * <p>The decision is made per phrase, at its first note (after the voice's transpose, before any octave folding): at or above the
 * body-mix weighted threshold (female 72, male 62, child 75) means high quality. A glided (legato) note stays on the phrase's
 * engine. A note of a low-quality phrase that reaches {@code threshold + 3} does not switch mid-phrase; it makes the voice's
 * next fresh attack start on the high-quality engine.
 */
public final class QualityPicker {
    public static final float FEMALE = 72, MALE = 62, CHILD = 75, SLACK = 3;

    private final Set<Integer> nextHigh = new HashSet<>();

    public static float threshold(VoiceParams p) {
        float m = Math.max(0, p.male()), f = Math.max(0, p.female()), c = Math.max(0, p.child());
        float sum = m + f + c;
        if (sum <= 0) return FEMALE;
        return (m * MALE + f * FEMALE + c * CHILD) / sum;
    }

    /** Whether a note at {@code midi} (final pitch) is sung at high quality when it starts a phrase. */
    public static boolean isHigh(float midi, VoiceParams p) {
        return midi >= threshold(p);
    }

    /**
     * @param glide        the note glides from the sounding one (same phrase)
     * @param currentHigh  the engine the sounding phrase is on (only used when {@code glide})
     * @return true = high quality (oversampling 2)
     */
    public boolean choose(int key, float midi, boolean glide, boolean currentHigh, VoiceParams p) {
        float thr = threshold(p);
        if (glide) {
            if (!currentHigh && midi >= thr + SLACK) nextHigh.add(key);
            return currentHigh;
        }
        return nextHigh.remove(key) | midi >= thr;
    }

    public void clear() {
        nextHigh.clear();
    }
}
