package kr.noteblock.notevocal.core;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * The wire primitives of the NoteVocal protocol (docs/note-vocal.md): Minecraft VarInt, strings as a VarInt UTF-8 byte
 * length and the bytes, big-endian ints and floats, one-byte booleans, UUIDs as two longs. No Minecraft classes, so the
 * codecs can be tested in a plain JVM.
 */
public final class Wire {
    private Wire() {
    }

    /** Thrown by {@link Reader} for malformed or truncated input. */
    public static final class FormatException extends RuntimeException {
        public FormatException(String message) {
            super(message);
        }
    }

    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(64);

        public Writer varint(int value) {
            int v = value;
            while ((v & ~0x7F) != 0) {
                out.write((v & 0x7F) | 0x80);
                v >>>= 7;
            }
            out.write(v);
            return this;
        }

        public Writer b(int value) {
            out.write(value);
            return this;
        }

        public Writer bool(boolean value) {
            out.write(value ? 1 : 0);
            return this;
        }

        public Writer i(int value) {
            out.write(value >>> 24);
            out.write(value >>> 16);
            out.write(value >>> 8);
            out.write(value);
            return this;
        }

        public Writer l(long value) {
            i((int) (value >>> 32));
            return i((int) value);
        }

        public Writer f(float value) {
            return i(Float.floatToIntBits(value));
        }

        public Writer string(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            varint(bytes.length);
            out.write(bytes, 0, bytes.length);
            return this;
        }

        public Writer uuid(UUID value) {
            l(value.getMostSignificantBits());
            return l(value.getLeastSignificantBits());
        }

        public byte[] bytes() {
            return out.toByteArray();
        }
    }

    public static final class Reader {
        private final ByteBuffer in;

        public Reader(byte[] data) {
            this.in = ByteBuffer.wrap(data);
        }

        public int varint() {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                int b = ub();
                value |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return value;
            }
            throw new FormatException("VarInt too long");
        }

        /** A VarInt that must be 0..max (list sizes and the like). */
        public int count(int max) {
            int n = varint();
            if (n < 0 || n > max) throw new FormatException("count " + n + " out of range 0.." + max);
            return n;
        }

        public int ub() {
            need(1);
            return in.get() & 0xFF;
        }

        public byte sb() {
            need(1);
            return in.get();
        }

        public boolean bool() {
            return ub() != 0;
        }

        public int i() {
            need(4);
            return in.getInt();
        }

        public long l() {
            need(8);
            return in.getLong();
        }

        public float f() {
            need(4);
            return in.getFloat();
        }

        public String string(int maxBytes) {
            int n = varint();
            if (n < 0 || n > maxBytes) throw new FormatException("string of " + n + " bytes, at most " + maxBytes);
            need(n);
            byte[] bytes = new byte[n];
            in.get(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }

        public UUID uuid() {
            long msb = l();
            return new UUID(msb, l());
        }

        /** Rejects trailing bytes: the protocol has none. */
        public void end() {
            if (in.hasRemaining()) throw new FormatException(in.remaining() + " trailing bytes");
        }

        private void need(int n) {
            if (in.remaining() < n) throw new FormatException("truncated message");
        }
    }
}
