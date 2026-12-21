package kr.noteblock.notevocal.engine;

import kr.noteblock.notevocal.api.AudioHost;
import kr.noteblock.notevocal.api.AudioHost.NativeVoice;
import kr.noteblock.notevocal.voice.VoiceParams;

/** What the {@link VocalEngine} needs of its surroundings: where voices come from, the device, the helper threads. */
public record EngineHost(Synth.Factory synths, AudioHost.Output output, AudioHost.Parallel parallel, AudioHost.Tasks worker) {
    /** The loader's audio: voices from its pool, so a replaced module's voices carry on. */
    public static EngineHost of(AudioHost host) {
        return new EngineHost((rate, os) -> new HostSynth(host.natives(), host.natives().acquire(rate, os)), host.output(), host.parallel(), host.worker());
    }

    /** A native voice of the host as a {@link Synth}. */
    private static final class HostSynth implements Synth {
        private final AudioHost.Natives natives;
        private final NativeVoice voice;
        private boolean closed;

        HostSynth(AudioHost.Natives natives, NativeVoice voice) {
            this.natives = natives;
            this.voice = voice;
        }

        @Override
        public void setParams(VoiceParams p) {
            voice.setParams(p.male(), p.female(), p.child(), p.vibratoCents(), p.vibratoHz(), p.breathy(), p.ring(), p.volume());
        }

        @Override
        public int noteOn(String syllable, float midi, float velocity, boolean legato, boolean melisma, float bendInSt, float bendOutSt) {
            return voice.noteOn(syllable, midi, velocity, legato, melisma, bendInSt, bendOutSt);
        }

        @Override
        public int noteOff() {
            return voice.noteOff();
        }

        @Override
        public int render(float[] out, int frames) {
            return voice.render(out, frames);
        }

        @Override
        public boolean idle() {
            return voice.idle();
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            natives.release(voice);
        }

        @Override
        public void discard() {
            if (closed) return;
            closed = true;
            natives.discard(voice);
        }
    }
}
