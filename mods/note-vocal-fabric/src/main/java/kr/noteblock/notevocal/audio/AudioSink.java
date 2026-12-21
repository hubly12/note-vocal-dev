package kr.noteblock.notevocal.audio;

/** Where the mixed stereo goes: the sound device, or a WAV file in the development checks. */
public interface AudioSink extends AutoCloseable {
    int sampleRate();

    /** Blocks until the sink can take {@code frames} more frames (this paces the mixer), then queues them. Interleaved L/R. */
    void write(float[] interleaved, int frames);

    /** The mixer was idle and starts again: the sink may drop what it queued or pad silence for the gap. */
    void resumed();

    /** Milliseconds of audio queued in the sink right now (device buffer), for latency measurements. */
    double queuedMs();

    /** The device stopped taking audio (a wedged line, an unplugged or switched device): it does not drain for seconds. The loader then opens it again. */
    default boolean stalled() {
        return false;
    }

    /** Device facts for a bug report (rate, buffer, underruns, mixers); empty when there is nothing to tell. */
    default String facts() {
        return "";
    }

    @Override
    void close();
}
