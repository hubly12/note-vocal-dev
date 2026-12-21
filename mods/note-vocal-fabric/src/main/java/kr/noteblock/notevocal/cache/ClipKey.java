package kr.noteblock.notevocal.cache;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Everything that changes the audio of one sung note, hashed. Two notes with the same key sound the same:
 * the engine and native build, the sample rate, the oversampling, the syllable and melisma, the final pitch (after transpose and any
 * folding), the voice's timbre, the length mode and (for a fixed note) its length, the bends, the engine's velocity, and, for a note that
 * glides out of the previous one, what that note was.
 *
 * <p>A note whose end is not known when it starts (legato, detached) has no hold time in its key: its sound is the same however long it is held, so one clip (the longest recorded) serves every hold up to its length. {@link #note()} leaves out the previous note, so every clip of one note can be
 * found with one number.
 */
public final class ClipKey {
    /** Changes whenever the clip format or how clips are recorded changes: old files are then simply not found. */
    public static final int FORMAT = 1;

    private final String engine;
    private final int rate, os, lengthMode, bendIn, bendOut;
    private final boolean melisma;
    private final String syllable;
    private final int midiBits;
    private final float[] params;
    private final float velocity;
    private final int hold;
    private final long previous;
    private final String note;
    private final String full;

    private ClipKey(String engine, int rate, int os, String syllable, boolean melisma, float midi, VoiceParams p, float velocity,
                    int lengthMode, int bendIn, int bendOut, int hold, long previous) {
        this.engine = engine;
        this.rate = rate;
        this.os = os;
        this.syllable = syllable;
        this.melisma = melisma;
        this.midiBits = Float.floatToIntBits(midi);
        this.params = new float[] {p.male(), p.female(), p.child(), p.vibratoCents(), p.vibratoHz(), p.breathy(), p.ring(), p.volume()};
        this.velocity = velocity;
        this.lengthMode = lengthMode;
        this.bendIn = bendIn;
        this.bendOut = bendOut;
        this.hold = hold;
        this.previous = previous;
        this.note = hash(false);
        this.full = hash(true);
    }

    /**
     * @param engine   the native library's fingerprint (its SHA-256) so a new engine never reuses old audio
     * @param midi     the pitch the engine is asked for: transposed and folded
     * @param previous 0, or {@link #id()} of the note this one glides out of
     */
    public static ClipKey of(String engine, int rate, int os, VocalData d, float midi, VoiceParams p, float velocity, long previous) {
        int hold = d.lengthMode() == VocalData.FIXED ? d.lengthMs() : 0;
        return new ClipKey(engine, rate, os, d.singText(), d.melisma(), midi, p, velocity, d.lengthMode(), d.bendIn(), d.bendOut(), hold, previous);
    }

    /** The hold time in the key (the length for a fixed note), 0 while unknown. */
    public int hold() {
        return hold;
    }

    /** The pitch this clip was rendered at. */
    public float midi() {
        return Float.intBitsToFloat(midiBits);
    }

    public int os() {
        return os;
    }

    public boolean fixed() {
        return lengthMode == VocalData.FIXED;
    }

    public boolean glides() {
        return previous != 0;
    }

    /** Hex of the key without the neighbours: the first part of a clip's file name. */
    public String note() {
        return note;
    }

    /** Hex of the whole key. */
    public String full() {
        return full;
    }

    /** A number that stands for this note, used as {@code previous} of the next one. */
    public long id() {
        return Long.parseUnsignedLong(note.substring(0, 16), 16) | 1L;
    }

    /** The first 16 bytes of the whole key's hash, stored inside the file to check it belongs to the name. */
    public byte[] digest() {
        return HexFormat.of().parseHex(full.substring(0, 32));
    }

    private String hash(boolean withNeighbours) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(128);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(FORMAT);
            out.writeUTF(engine);
            out.writeInt(rate);
            out.writeInt(os);
            byte[] text = syllable.getBytes(StandardCharsets.UTF_8);
            out.writeInt(text.length);
            out.write(text);
            out.writeBoolean(melisma);
            out.writeInt(midiBits);
            for (float f : params) out.writeInt(Float.floatToIntBits(f));
            out.writeInt(Float.floatToIntBits(velocity));
            out.writeInt(lengthMode);
            out.writeInt(bendIn);
            out.writeInt(bendOut);
            if (withNeighbours) {
                out.writeInt(hold);
                out.writeLong(previous);
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())).substring(0, 32);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ClipKey k && k.full.equals(full);
    }

    @Override
    public int hashCode() {
        return full.hashCode();
    }

    @Override
    public String toString() {
        return syllable + "@" + Float.intBitsToFloat(midiBits) + "/os" + os + " hold " + hold + (previous != 0 ? " glide" : "") + " " + full.substring(0, 8);
    }
}
