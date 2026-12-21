package kr.noteblock.notevocal.client;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.VocalData;
import net.minecraft.ChatFormatting;
import org.junit.jupiter.api.Test;

class LabelColorTest {
    static VocalData data(int voice, int mode, int ms) {
        return new VocalData("라", voice, mode, ms, 0, 0, false);
    }

    private static final long MS = 1_000_000L;

    @Test
    void singingBeatsPendingBeatsSaved() {
        assertEquals(ChatFormatting.YELLOW, LabelRenderer.colorOf(true, true));
        assertEquals(ChatFormatting.YELLOW, LabelRenderer.colorOf(true, false));
        assertEquals(ChatFormatting.AQUA, LabelRenderer.colorOf(false, true));
        assertEquals(ChatFormatting.WHITE, LabelRenderer.colorOf(false, false));
    }

    @Test
    void aFixedNoteIsYellowForItsLength() {
        NowSinging.clear();
        long t = 10_000 * MS;
        NowSinging.sing(1, data(1, VocalData.FIXED, 300), t);
        assertTrue(NowSinging.active(1, t + 100 * MS));
        assertFalse(NowSinging.active(1, t + 301 * MS));
        assertFalse(NowSinging.active(2, t), "another block never sang");
    }

    @Test
    void anOpenEndedNoteLastsUntilTheVoiceMovesOnOrFourSeconds() {
        NowSinging.clear();
        long t = 10_000 * MS;
        NowSinging.sing(1, data(1, VocalData.LEGATO, 0), t);
        assertTrue(NowSinging.active(1, t + 3900 * MS));
        assertFalse(NowSinging.active(1, t + 4001 * MS), "at most 4 s");
        NowSinging.sing(1, data(1, VocalData.LEGATO, 0), t);
        NowSinging.sing(2, data(1, VocalData.DETACHED, 0), t + 500 * MS);
        assertFalse(NowSinging.active(1, t + 500 * MS), "the next note of the voice ends the previous one");
        assertTrue(NowSinging.active(2, t + 600 * MS));
    }

    @Test
    void voicesAreIndependentAndAFinishedFixedNoteStaysFinished() {
        NowSinging.clear();
        long t = 10_000 * MS;
        NowSinging.sing(1, data(1, VocalData.LEGATO, 0), t);
        NowSinging.sing(2, data(2, VocalData.LEGATO, 0), t + 10 * MS);
        assertTrue(NowSinging.active(1, t + 20 * MS));
        assertTrue(NowSinging.active(2, t + 20 * MS));
        NowSinging.sing(3, data(3, VocalData.FIXED, 100), t);
        NowSinging.sing(4, data(3, VocalData.FIXED, 100), t + 500 * MS);
        assertFalse(NowSinging.active(3, t + 600 * MS));
        NowSinging.clear();
        assertFalse(NowSinging.active(1, t + 20 * MS));
    }
}
