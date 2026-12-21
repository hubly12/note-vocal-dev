package kr.noteblock.notevocal.cache;

/**
 * The audio of one sung note: mono 16-bit PCM at the engine's sample rate, from its first sample to the moment the voice
 * was handed to the next note or fell silent. {@code cut} says the recording ended because the next note took the voice over,
 * not because the sound ended by itself; the player fades such a clip out when it runs to its end.
 */
public final class Clip {
    private final short[] pcm;
    private final boolean cut;
    private int vowel = -1;

    public Clip(short[] pcm, boolean cut) {
        this.pcm = pcm;
        this.cut = cut;
    }

    public short[] pcm() {
        return pcm;
    }

    public boolean cut() {
        return cut;
    }

    public int frames() {
        return pcm.length;
    }

    public long bytes() {
        return 2L * pcm.length + 48;
    }

    /**
     * How many samples after the note's start the sound reaches half of its loudest level (a 5 ms RMS window over the first
     * 400 ms, at 48 kHz): when the vowel arrives. The engine builds a syllable up for 40 to 180 ms (fricatives and affricates
     * slowest); this is the time a listener waits for the beat.
     */
    public int vowelFrames() {
        if (vowel >= 0) return vowel;
        int window = 240, limit = Math.min(pcm.length / window, 80);
        double[] rms = new double[limit];
        double max = 0;
        for (int w = 0; w < limit; w++) {
            double sum = 0;
            for (int i = 0; i < window; i++) {
                double v = pcm[w * window + i] / 32768.0;
                sum += v * v;
            }
            rms[w] = Math.sqrt(sum / window);
            max = Math.max(max, rms[w]);
        }
        int w = 0;
        while (w < limit && rms[w] < 0.5 * max) w++;
        vowel = w * window;
        return vowel;
    }

    private int silent = -1;

    /** How many samples at the start are silent (under about -50 dB): what 빠른 시작 may skip without touching the sound. */
    public int silentLead() {
        if (silent >= 0) return silent;
        int n = 0;
        while (n < pcm.length && Math.abs(pcm[n]) < 100) n++;
        silent = n;
        return n;
    }

    public static short[] toPcm(float[] samples, int count) {
        short[] out = new short[count];
        for (int i = 0; i < count; i++) {
            float v = samples[i];
            out[i] = (short) Math.round(Math.max(-1f, Math.min(1f, v)) * 32767f);
        }
        return out;
    }
}
