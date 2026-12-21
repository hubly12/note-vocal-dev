package kr.noteblock.notevocal.audio;

import kr.noteblock.notevocal.api.AudioHost.NativeVoice;

/** The native engine as the loader's {@link AudioCore} uses it: the real library, or a fake in tests and development checks. */
public interface NativeBackend {
    /** A new voice (about 0.2 s to build for the real engine). */
    NativeVoice create(int sampleRate, int oversampling);

    /** Frees a voice. */
    void free(NativeVoice voice);

    void prepare(String syllable);

    String fingerprint();

    void loadEnglish(byte[] text);

    boolean englishLoaded();

    String word(String text, int lang);
}
