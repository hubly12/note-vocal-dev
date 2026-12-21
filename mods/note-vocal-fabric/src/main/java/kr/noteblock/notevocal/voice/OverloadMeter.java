package kr.noteblock.notevocal.voice;

/**
 * Decides when the mixer cannot keep up: a block counts as late when rendering it took longer than the block lasts; when at
 * least {@link #LATE_LIMIT} of the last {@link #WINDOW} blocks were late (about a quarter of a second of trouble), the
 * meter trips once. The engine then asks for cheaper voices (oversampling 1).
 */
public final class OverloadMeter {
    public static final int WINDOW = 200, LATE_LIMIT = 20;
    private final boolean[] ring = new boolean[WINDOW];
    private int position, late;
    private boolean tripped;

    /** Records a block; true exactly once, when the limit is first reached. */
    public boolean record(double renderMs, double blockMs) {
        boolean isLate = renderMs > blockMs;
        if (ring[position]) late--;
        ring[position] = isLate;
        if (isLate) late++;
        position = (position + 1) % WINDOW;
        if (!tripped && late >= LATE_LIMIT) {
            tripped = true;
            return true;
        }
        return false;
    }

    public boolean tripped() {
        return tripped;
    }
}
