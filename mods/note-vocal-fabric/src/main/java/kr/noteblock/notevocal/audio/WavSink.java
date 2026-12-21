package kr.noteblock.notevocal.audio;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.concurrent.locks.LockSupport;

/**
 * Records the mix to a 16-bit stereo WAV instead of playing it (development checks: no audio device, muted). It paces the
 * mixer in real time like a device would and pads the gaps while the mixer was idle, so the file has the real timeline.
 */
public final class WavSink implements AudioSink {
    private final RandomAccessFile file;
    private final int rate;
    private long frames, startNanos = -1, idleSince = -1;
    private boolean closed;

    public WavSink(Path path, int rate) {
        this.rate = rate;
        try {
            file = new RandomAccessFile(path.toFile(), "rw");
            file.setLength(0);
            file.write(header(0));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private byte[] header(long dataFrames) {
        long dataBytes = dataFrames * 4;
        ByteBuffer b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[] {'R', 'I', 'F', 'F'}).putInt((int) (36 + dataBytes)).put(new byte[] {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '})
            .putInt(16).putShort((short) 1).putShort((short) 2).putInt(rate).putInt(rate * 4).putShort((short) 4).putShort((short) 16)
            .put(new byte[] {'d', 'a', 't', 'a'}).putInt((int) dataBytes);
        return b.array();
    }

    @Override
    public int sampleRate() {
        return rate;
    }

    @Override
    public synchronized void write(float[] in, int n) {
        long now = System.nanoTime();
        if (startNanos < 0) startNanos = now;
        if (idleSince >= 0) {
            // Pad the time the mixer slept so the file follows the wall clock.
            long wanted = (now - startNanos) * rate / 1_000_000_000L;
            if (wanted > frames) append(new float[(int) (wanted - frames) * 2], (int) (wanted - frames));
            idleSince = -1;
        }
        append(in, n);
        // Real-time pacing: do not run ahead of the wall clock by more than ~10 ms.
        long ahead = frames * 1_000_000_000L / rate - (System.nanoTime() - startNanos);
        if (ahead > 10_000_000L) LockSupport.parkNanos(ahead - 10_000_000L);
    }

    private void append(float[] in, int n) {
        ByteBuffer b = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n * 2; i++) b.putShort((short) Math.round(Math.max(-1f, Math.min(1f, in[i])) * 32767f));
        try {
            file.write(b.array());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        frames += n;
    }

    @Override
    public synchronized void resumed() {
        idleSince = System.nanoTime();
    }

    @Override
    public double queuedMs() {
        return 0;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            file.seek(0);
            file.write(header(frames));
            file.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
