package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceOverride;
import kr.noteblock.notevocal.voice.VoiceParams;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.core.Messages.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The shared vectors in docs/note-vocal-vectors.txt: every message must decode to the documented values and encode back to the same bytes. */
class MessagesTest {
    private static final VocalData LA = new VocalData("라", 3, 2, 400, -4, 2, false);
    private static final VoiceParams SOPRANO = new VoiceParams(0, 1, 0.25f, 30, 5.5f, 0.5f, 0, 1, -12);
    private static final UUID OWNER = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

    /** vectors by "channel direction", in file order for repeated ones. */
    private static Map<String, List<byte[]>> vectors() throws Exception {
        Map<String, List<byte[]>> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(Path.of("../../docs/note-vocal-vectors.txt"))) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] f = line.trim().split(" ");
            out.computeIfAbsent(f[0] + " " + f[1], k -> new java.util.ArrayList<>()).add(HexFormat.of().parseHex(f.length > 2 ? f[2] : ""));
        }
        return out;
    }

    private static byte[] only(String key) throws Exception {
        List<byte[]> l = vectors().get(key);
        assertNotNull(l, key);
        return l.getFirst();
    }

    @Test
    void protocolTwoVectorsCarryThePronunciation() throws Exception {
        List<String[]> lines = new java.util.ArrayList<>();
        for (String line : Files.readAllLines(Path.of("../../docs/note-vocal-vectors-v2.txt")))
            if (!line.isBlank() && !line.startsWith("#")) lines.add(line.trim().split(" "));
        assertEquals(3, lines.size());
        VocalData kle = new VocalData("kle", 3, 0, 0, 0, 0, false, "k.ə.l");
        byte[] edit = HexFormat.of().parseHex(lines.get(0)[2]);
        assertEquals(List.of(new EditOp(1, 64, -2, kle), new EditOp(1, 65, -2, null)), Messages.decodeEdit(edit, 2));
        assertArrayEquals(edit, Messages.encodeEdit(Messages.decodeEdit(edit, 2), 2));
        byte[] sing = HexFormat.of().parseHex(lines.get(1)[2]);
        assertEquals(new Sing(5, 70, -9, 64f, kle), Messages.decodeSing(sing, 2));
        assertArrayEquals(sing, Messages.encodeSing(Messages.decodeSing(sing, 2), 2));
        byte[] blocks = HexFormat.of().parseHex(lines.get(2)[2]);
        List<BlockData> b = Messages.decodeBlocks(blocks, 2);
        assertEquals(new BlockData(5, 70, -9, kle), b.get(0));
        assertTrue(b.get(1).data().melisma() && b.get(1).data().phon().isEmpty());
        assertArrayEquals(blocks, Messages.encodeBlocks(b, 2));
        assertThrows(Wire.FormatException.class, () -> Messages.decodeSing(sing, 1), "a v1 reader refuses the v2 payload");
        assertTrue(Messages.encodeSing(new Sing(0, 0, 0, 60f, kle), 1).length < Messages.encodeSing(new Sing(0, 0, 0, 60f, kle), 2).length, "v1 leaves the pronunciation out");
    }

    @Test
    void protocolThreeVectorsCarryTheBlocksOwnVoiceSettings() throws Exception {
        List<String[]> lines = new java.util.ArrayList<>();
        for (String line : Files.readAllLines(Path.of("../../docs/note-vocal-vectors-v3.txt")))
            if (!line.isBlank() && !line.startsWith("#")) lines.add(line.trim().split(" "));
        assertEquals(3, lines.size());
        VoiceOverride vib = new VoiceOverride(null, null, null, 40f, 6.5f, null, null, null, null);
        VocalData kle = new VocalData("kle", 3, 0, 0, 0, 0, false, "k.ə.l").withExt(vib);
        byte[] edit = HexFormat.of().parseHex(lines.get(0)[2]);
        List<EditOp> ops = Messages.decodeEdit(edit, 3);
        assertEquals(5, ops.size());
        assertEquals(new EditOp(1, 64, -2, kle), ops.get(0));
        assertEquals(new Region(true, 0, 0, 0, false, new VoiceOverride(null, null, null, null, null, 0.5f, null, null, -5)), ops.get(2).region());
        assertEquals(new EditOp(10, 60, 10, null, new Region(false, 20, 70, 20, true, VoiceOverride.NONE), false), ops.get(3));
        assertTrue(ops.get(4).undo());
        assertArrayEquals(edit, Messages.encodeEdit(ops, 3));
        byte[] sing = HexFormat.of().parseHex(lines.get(1)[2]);
        assertEquals(new Sing(5, 70, -9, 64f, kle), Messages.decodeSing(sing, 3));
        assertArrayEquals(sing, Messages.encodeSing(Messages.decodeSing(sing, 3), 3));
        byte[] blocks = HexFormat.of().parseHex(lines.get(2)[2]);
        List<BlockData> b = Messages.decodeBlocks(blocks, 3);
        assertEquals(new VoiceOverride(.25f, .75f, .5f, 12.5f, 4f, .1f, .2f, 1.5f, 7), b.get(0).data().ext());
        assertTrue(b.get(1).data().ext().isEmpty());
        assertArrayEquals(blocks, Messages.encodeBlocks(b, 3));
        assertThrows(Wire.FormatException.class, () -> Messages.decodeSing(sing, 2), "a v2 reader refuses the v3 payload");
        assertThrows(Wire.FormatException.class, () -> Messages.decodeEdit(edit, 2), "a v2 edit decoder refuses the region ops");
        assertTrue(Messages.encodeSing(new Sing(0, 0, 0, 60f, kle), 2).length < Messages.encodeSing(new Sing(0, 0, 0, 60f, kle), 3).length, "v2 leaves the settings out");
    }

    @Test
    void overrideLaysOverTheVoiceAndClampsLikeAVoice() {
        VoiceParams voice = new VoiceParams(0, 1, 0, 25, 5, 0.1f, 0, 1, 0);
        assertSame(voice, VoiceOverride.NONE.apply(voice));
        VoiceParams p = new VoiceOverride(null, null, null, 500f, 7f, null, null, null, -30).apply(voice);
        assertEquals(100f, p.vibratoCents());
        assertEquals(7f, p.vibratoHz());
        assertEquals(-24, p.transpose());
        assertEquals(1f, p.female(), "fields that are not set follow the voice");
        assertEquals(0b11000, new VoiceOverride(null, null, null, 1f, 1f, null, null, null, null).mask());
    }

    @Test
    void helloBothWays() throws Exception {
        assertEquals(new Hello(1, "1.0.0"), Messages.decodeHello(only("notevocal:hello C2S")));
        assertArrayEquals(only("notevocal:hello C2S"), Messages.encodeHello(new Hello(1, "1.0.0")));
        assertEquals(new HelloReply(1, true, 8), Messages.decodeHelloReply(only("notevocal:hello S2C")));
        assertArrayEquals(only("notevocal:hello S2C"), Messages.encodeHelloReply(new HelloReply(1, true, 8)));
    }

    @Test
    void queryBox() throws Exception {
        Box box = new Box(-10, 64, 100, 5, 80, 120);
        assertEquals(box, Messages.decodeQuery(only("notevocal:query C2S")));
        assertArrayEquals(only("notevocal:query C2S"), Messages.encodeQuery(box));
    }

    @Test
    void editSetAndClear() throws Exception {
        List<EditOp> ops = List.of(new EditOp(1, 64, -2, LA), new EditOp(1, 65, -2, null));
        assertEquals(ops, Messages.decodeEdit(only("notevocal:edit C2S")));
        assertArrayEquals(only("notevocal:edit C2S"), Messages.encodeEdit(ops));
    }

    @Test
    void voiceEditAndDelete() throws Exception {
        VoiceEdit edit = new VoiceEdit(0, "소프라노", SOPRANO);
        assertEquals(edit, Messages.decodeVoiceEdit(only("notevocal:voice_edit C2S")));
        assertArrayEquals(only("notevocal:voice_edit C2S"), Messages.encodeVoiceEdit(edit));
        assertEquals(300, Messages.decodeVoiceDelete(only("notevocal:voice_delete C2S")));
        assertArrayEquals(only("notevocal:voice_delete C2S"), Messages.encodeVoiceDelete(300));
    }

    @Test
    void voicesList() throws Exception {
        List<VoiceInfo> voices = List.of(new VoiceInfo(1, "소프라노", OWNER, SOPRANO),
            new VoiceInfo(300, "Bass", OWNER, new VoiceParams(1, 0, 0, 0, 0, 0, 0.25f, 2, 24)));
        assertEquals(voices, Messages.decodeVoices(only("notevocal:voices S2C")));
        assertArrayEquals(only("notevocal:voices S2C"), Messages.encodeVoices(voices));
    }

    @Test
    void singBoth() throws Exception {
        List<byte[]> sings = vectors().get("notevocal:sing S2C");
        Sing a = new Sing(1, 64, -2, 66.5f, LA);
        Sing b = new Sing(0, -60, 7, 54f, new VocalData("", 1, 0, 0, 0, 0, true));
        assertEquals(a, Messages.decodeSing(sings.get(0)));
        assertEquals(b, Messages.decodeSing(sings.get(1)));
        assertArrayEquals(sings.get(0), Messages.encodeSing(a));
        assertArrayEquals(sings.get(1), Messages.encodeSing(b));
    }

    @Test
    void blocksAndResult() throws Exception {
        List<BlockData> blocks = List.of(new BlockData(1, 64, -2, LA), new BlockData(-1, 70, 9, new VocalData("abc", 2, 1, 0, 0, -8, false)));
        assertEquals(blocks, Messages.decodeBlocks(only("notevocal:blocks S2C")));
        assertArrayEquals(only("notevocal:blocks S2C"), Messages.encodeBlocks(blocks));
        Result r = new Result(1, 0, 2, "일부 블록은 저장하지 못했어요");
        assertEquals(r, Messages.decodeResult(only("notevocal:result S2C")));
        assertArrayEquals(only("notevocal:result S2C"), Messages.encodeResult(r));
    }

    @Test
    void clearedBlocks() throws Exception {
        List<Pos> blocks = List.of(new Pos(1, 64, -2), new Pos(-1, 70, 9));
        assertEquals(blocks, Messages.decodeCleared(only("notevocal:cleared S2C")));
        assertArrayEquals(only("notevocal:cleared S2C"), Messages.encodeCleared(blocks));
        assertEquals(List.of(), Messages.decodeCleared(Messages.encodeCleared(List.of())));
        assertThrows(Wire.FormatException.class, () -> Messages.decodeCleared(new Wire.Writer().varint(4097).bytes()));
        byte[] cut = Messages.encodeCleared(blocks);
        assertThrows(Wire.FormatException.class, () -> Messages.decodeCleared(java.util.Arrays.copyOf(cut, cut.length - 1)));
    }

    @Test
    void rejectsTrailingBytesTruncationAndOversize() throws Exception {
        byte[] padded = java.util.Arrays.copyOf(only("notevocal:voice_delete C2S"), 3);
        assertThrows(Wire.FormatException.class, () -> Messages.decodeVoiceDelete(padded));
        byte[] edit = only("notevocal:edit C2S");
        assertThrows(Wire.FormatException.class, () -> Messages.decodeEdit(java.util.Arrays.copyOf(edit, edit.length - 3)));
        // 257 edits in a message is refused by the decoder and by the encoder
        byte[] big = new Wire.Writer().varint(257).bytes();
        assertThrows(Wire.FormatException.class, () -> Messages.decodeEdit(big));
        List<EditOp> many = java.util.Collections.nCopies(257, new EditOp(0, 0, 0, null));
        assertThrows(IllegalArgumentException.class, () -> Messages.encodeEdit(many));
        // a syllable of 9 bytes is not valid on the wire
        byte[] nine = new Wire.Writer().i(0).i(0).i(0).f(60f).string("abcdefghi").bytes();
        assertThrows(Wire.FormatException.class, () -> Messages.decodeSing(nine));
    }

    @Test
    void validityMatchesServerRules() {
        assertTrue(LA.valid());
        assertFalse(new VocalData("", 1, 0, 0, 0, 0, false).valid(), "empty syllable only with melisma");
        assertTrue(new VocalData("", 1, 0, 0, 0, 0, true).valid());
        assertFalse(new VocalData("a", 0, 0, 0, 0, 0, false).valid(), "voice 0 is never stored");
        assertFalse(new VocalData("a", 1, 2, 10, 0, 0, false).valid(), "fixed length 30..8000");
        assertFalse(new VocalData("a", 1, 0, 0, 49, 0, false).valid(), "bend within 48 quarter-semitones");
        assertEquals(0, new VocalData("a", 1, 1, 250, 0, 0, false).normalized().lengthMs(), "only fixed keeps its length");
    }
}
