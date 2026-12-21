package kr.noteblock.notevocal.engine;

import kr.noteblock.notevocal.voice.VoiceParams;

/**
 * One singing voice as the engine uses it; used by one thread at a time. {@code render} returns frames written or a negative code.
 * {@link #close()} gives the voice up (the host keeps it for the next engine); {@link #discard()} frees it for good.
 */
public interface Synth extends AutoCloseable {
    void setParams(VoiceParams params);

    int noteOn(String syllable, float midi, float velocity, boolean legato, boolean melisma, float bendInSt, float bendOutSt);

    int noteOff();

    int render(float[] out, int frames);

    boolean idle();

    @Override
    void close();

    default void discard() {
        close();
    }

    /** Makes voices; {@code oversampling} is 1 (가벼움) or 2 (고품질). */
    interface Factory {
        Synth create(int sampleRate, int oversampling);
    }
}
