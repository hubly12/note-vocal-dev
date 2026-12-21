package kr.noteblock.notevocal.cache;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ClipCodecTest {
    static short[] voiceLike(int frames) {
        short[] p = new short[frames];
        for (int i = 0; i < frames; i++) p[i] = (short) (12000 * Math.sin(i * 2 * Math.PI * 220 / 48000) * Math.min(1, i / 2400.0) + 800 * Math.sin(i * 0.37));
        return p;
    }

    static final byte[] DIGEST = new byte[16];

    @Test
    void roundTripIsLosslessAndCompresses() {
        Clip clip = new Clip(voiceLike(48000), true);
        byte[] file = ClipCodec.encode(DIGEST, clip);
        Clip back = ClipCodec.decode(DIGEST, file);
        assertNotNull(back);
        assertArrayEquals(clip.pcm(), back.pcm());
        assertTrue(back.cut());
        assertTrue(file.length < 2 * 48000 * 0.7, "smaller than raw 16-bit PCM: " + file.length);
    }

    @Test
    void silenceAndEmptyClipsSurvive() {
        assertArrayEquals(new short[4800], ClipCodec.decode(DIGEST, ClipCodec.encode(DIGEST, new Clip(new short[4800], false))).pcm());
        Clip loud = new Clip(new short[] {32767, -32768, 32767, -32768, 0, 1, -1}, false);
        assertArrayEquals(loud.pcm(), ClipCodec.decode(DIGEST, ClipCodec.encode(DIGEST, loud)).pcm());
    }

    @Test
    void damageTruncationAndAnotherKeyAreRefused() {
        byte[] file = ClipCodec.encode(DIGEST, new Clip(voiceLike(9600), false));
        byte[] flipped = file.clone();
        flipped[flipped.length / 2] ^= 0x40;
        assertNull(ClipCodec.decode(DIGEST, flipped));
        assertNull(ClipCodec.decode(DIGEST, Arrays.copyOf(file, file.length - 5)));
        assertNull(ClipCodec.decode(DIGEST, Arrays.copyOf(file, 6)));
        assertNull(ClipCodec.decode(DIGEST, new byte[0]));
        byte[] other = new byte[16];
        other[0] = 1;
        assertNull(ClipCodec.decode(other, file), "a file under the wrong name is not that note");
        byte[] magic = file.clone();
        magic[0] = 'X';
        assertNull(ClipCodec.decode(DIGEST, magic));
    }
}
