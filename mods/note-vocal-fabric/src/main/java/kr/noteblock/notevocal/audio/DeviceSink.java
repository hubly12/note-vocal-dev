package kr.noteblock.notevocal.audio;

import java.util.concurrent.locks.LockSupport;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

/**
 * The default sound device through Java Sound: 16-bit stereo. The mixer keeps only {@code targetMs} of audio queued in the
 * line (a full device buffer would add its whole length to every note), which is the latency this sink adds.
 */
public final class DeviceSink implements AudioSink {
    private final SourceDataLine line;
    private final int rate;
    private final int bufferBytes;
    /** Bytes the mixer keeps queued; grows after an underrun (see {@link #write}). */
    private volatile int targetBytes;
    private final int maxTargetBytes;
    private int writesSinceResume;
    private volatile int underruns;
    private final int baseTargetBytes;
    private long lastUnderrunNanos = System.nanoTime(), lastShrinkNanos = System.nanoTime();
    private volatile boolean stalled;
    private final String deviceName;
    private byte[] pcm = new byte[0];

    public DeviceSink(int rate, int targetMs) throws LineUnavailableException {
        this.rate = rate;
        AudioFormat format = new AudioFormat(rate, 16, 2, true, false);
        int frameBytes = 4;
        this.targetBytes = Math.max(2, rate * targetMs / 1000) * frameBytes;
        this.baseTargetBytes = targetBytes;
        this.maxTargetBytes = Math.max(targetBytes, rate * 120 / 1000 * frameBytes);
        // The device buffer holds the target plus room for a late mixer wake-up (and for the target to grow).
        this.bufferBytes = maxTargetBytes * 3;
        line = (SourceDataLine) AudioSystem.getLine(new DataLine.Info(SourceDataLine.class, format));
        line.open(format, bufferBytes);
        line.start();
        this.deviceName = defaultDeviceName(format);
    }

    @Override
    public int sampleRate() {
        return rate;
    }

    @Override
    public void write(float[] in, int frames) {
        int bytes = frames * 4;
        if (pcm.length < bytes) pcm = new byte[bytes];
        for (int i = 0, o = 0; i < frames * 2; i++) {
            int v = (int) Math.round(Math.max(-1f, Math.min(1f, in[i])) * 32767f);
            pcm[o++] = (byte) v;
            pcm[o++] = (byte) (v >> 8);
        }
        // The device ran dry in the middle of a sound: the mixer was late (a garbage collection, a busy core). The device then repeats or
        // stops abruptly, which is the click; so the next time keep a little more queued (up to 120 ms), 15 ms at a time.
        if (writesSinceResume >= 8 && line.available() >= bufferBytes) {
            underruns++;
            lastUnderrunNanos = System.nanoTime();
            if (targetBytes < maxTargetBytes) targetBytes = Math.min(maxTargetBytes, targetBytes + rate * 15 / 1000 * 4);
        } else if (targetBytes > baseTargetBytes) {
            // a calm minute: the extra queue the underruns asked for goes back, 15 ms every half minute, to what the player set
            long now = System.nanoTime();
            if (now - lastUnderrunNanos > 60_000_000_000L && now - lastShrinkNanos > 30_000_000_000L) {
                lastShrinkNanos = now;
                targetBytes = Math.max(baseTargetBytes, targetBytes - rate * 15 / 1000 * 4);
            }
        }
        writesSinceResume++;
        // Wait until the queued audio has drained to the target, then add this block.
        long waitStart = System.nanoTime();
        while (bufferBytes - line.available() > targetBytes && line.isOpen()) {
            LockSupport.parkNanos(500_000);
            if (System.nanoTime() - waitStart > 2_000_000_000L) {
                // two seconds and the queue did not drain: the line is wedged (a device that went away); this block is dropped and the caller opens the device again
                stalled = true;
                return;
            }
        }
        line.write(pcm, 0, bytes);
    }

    @Override
    public void resumed() {
        line.flush();
        writesSinceResume = 0;
    }

    /** How many times the device ran dry in the middle of a sound since this sink was opened. */
    @Override
    public boolean stalled() {
        return stalled;
    }

    /** The first sound device Java Sound would hand out for this format: the system default at the moment the line was opened. */
    private static String defaultDeviceName(AudioFormat format) {
        try {
            var info = new DataLine.Info(SourceDataLine.class, format);
            for (var mi : AudioSystem.getMixerInfo()) if (AudioSystem.getMixer(mi).isLineSupported(info)) return mi.getName();
        } catch (RuntimeException e) {
            // unnamed
        }
        return "unknown";
    }

    @Override
    public String facts() {
        StringBuilder b = new StringBuilder();
        b.append("sink=Java Sound SourceDataLine\n");
        b.append("deviceName=").append(deviceName).append('\n');
        b.append("stalled=").append(stalled).append('\n');
        b.append("format=").append(line.getFormat()).append('\n');
        b.append("deviceBufferFrames=").append(line.getBufferSize() / 4).append('\n');
        b.append("targetQueuedMs=").append(String.format("%.1f", targetMs())).append('\n');
        b.append("maxTargetMs=").append(maxTargetBytes / 4 * 1000 / rate).append('\n');
        b.append("underruns=").append(underruns).append('\n');
        b.append("framesPlayed=").append(line.getLongFramePosition()).append('\n');
        try {
            for (var info : javax.sound.sampled.AudioSystem.getMixerInfo()) {
                var mixer = javax.sound.sampled.AudioSystem.getMixer(info);
                if (mixer.getSourceLineInfo().length > 0) b.append("mixer=").append(info.getName()).append(" | ").append(info.getDescription()).append('\n');
            }
        } catch (RuntimeException e) {
            b.append("mixers=unreadable\n");
        }
        return b.toString();
    }

    public int underruns() {
        return underruns;
    }

    /** The milliseconds the mixer keeps queued now (the setting, raised after underruns). */
    public double targetMs() {
        return targetBytes / 4.0 * 1000.0 / rate;
    }

    @Override
    public double queuedMs() {
        return (bufferBytes - line.available()) / 4.0 * 1000.0 / rate;
    }

    @Override
    public void close() {
        line.stop();
        line.flush();
        line.close();
    }
}
