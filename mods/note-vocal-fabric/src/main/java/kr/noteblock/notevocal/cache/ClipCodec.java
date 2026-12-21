package kr.noteblock.notevocal.cache;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The file format of one clip ({@code NVC1}), lossless for the 16-bit samples:
 * magic, 16 bytes of the key's hash, frame count, flags, CRC-32 of the raw samples, then the samples as differences between
 * neighbours, the low bytes first and the high bytes after them (so that the many small differences compress well), deflated.
 */
public final class ClipCodec {
    private static final int MAGIC = 0x4E564331; // NVC1
    private static final int HEADER = 4 + 16 + 4 + 1 + 4;
    /** A note is at most 4 s held plus its tail; a file that says it has more samples than this is damaged. */
    public static final int MAX_FRAMES = 48000 * 20;

    private ClipCodec() {
    }

    public static byte[] encode(byte[] digest, Clip clip) {
        short[] pcm = clip.pcm();
        int n = pcm.length;
        byte[] planes = new byte[2 * n];
        CRC32 crc = new CRC32();
        ByteBuffer raw = ByteBuffer.allocate(2 * n).order(ByteOrder.LITTLE_ENDIAN);
        int previous = 0;
        for (int i = 0; i < n; i++) {
            raw.putShort(pcm[i]);
            int delta = (short) (pcm[i] - previous);
            previous = pcm[i];
            planes[i] = (byte) delta;
            planes[n + i] = (byte) (delta >> 8);
        }
        crc.update(raw.array());
        Deflater deflater = new Deflater(6, true);
        deflater.setInput(planes);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(HEADER + n);
        ByteBuffer head = ByteBuffer.allocate(HEADER);
        head.putInt(MAGIC).put(digest, 0, 16).putInt(n).put((byte) (clip.cut() ? 1 : 0)).putInt((int) crc.getValue());
        out.writeBytes(head.array());
        byte[] chunk = new byte[8192];
        while (!deflater.finished()) out.write(chunk, 0, deflater.deflate(chunk));
        deflater.end();
        return out.toByteArray();
    }

    /** The clip, or null when the bytes are not a whole, undamaged clip of the key with this digest. */
    public static Clip decode(byte[] digest, byte[] file) {
        if (file.length < HEADER) return null;
        ByteBuffer in = ByteBuffer.wrap(file);
        if (in.getInt() != MAGIC) return null;
        byte[] stored = new byte[16];
        in.get(stored);
        if (!Arrays.equals(stored, Arrays.copyOf(digest, 16))) return null;
        int n = in.getInt();
        boolean cut = in.get() != 0;
        int crc = in.getInt();
        if (n < 0 || n > MAX_FRAMES) return null;
        byte[] planes = new byte[2 * n];
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(file, HEADER, file.length - HEADER);
            int done = 0;
            while (done < planes.length) {
                int got = inflater.inflate(planes, done, planes.length - done);
                if (got == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) break;
                done += got;
            }
            if (done != planes.length) return null;
        } catch (DataFormatException e) {
            return null;
        } finally {
            inflater.end();
        }
        short[] pcm = new short[n];
        ByteBuffer raw = ByteBuffer.allocate(2 * n).order(ByteOrder.LITTLE_ENDIAN);
        int previous = 0;
        for (int i = 0; i < n; i++) {
            int delta = (planes[i] & 0xFF) | (planes[n + i] << 8);
            previous = (short) (previous + delta);
            pcm[i] = (short) previous;
            raw.putShort(pcm[i]);
        }
        CRC32 check = new CRC32();
        check.update(raw.array());
        if ((int) check.getValue() != crc) return null;
        return new Clip(pcm, cut);
    }
}
