package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceOverride;
import kr.noteblock.notevocal.voice.VoiceParams;

import kr.noteblock.notevocal.core.Wire.Reader;
import kr.noteblock.notevocal.core.Wire.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Codecs of the NoteVocal protocol version 1 (docs/note-vocal.md). Every {@code encode*}/{@code decode*} works on the
 * payload bytes after the channel id. Decoders reject trailing bytes and out-of-range counts.
 */
public final class Messages {
    /** The newest protocol this mod speaks. 3 adds the block's own voice settings ({@link VoiceOverride}) after phon in every VocalData and the region edit ops (2.26.0). 2 adds {@code string phon} after melisma in every VocalData (0.3.0); a server that does not know it is spoken to in 1. */
    public static final int PROTOCOL = 3;
    public static final int MAX_PHON_BYTES = VocalData.MAX_PHON_BYTES;
    public static final int MAX_EDIT = 256, MAX_BLOCKS = 4096, MAX_VOICES = 4096, MAX_NAME = 24, MAX_BOX = 64;

    private Messages() {
    }

    // ----- shared parts

    static void writeData(Writer w, VocalData d, int protocol) {
        w.string(d.syllable()).varint(d.voiceId()).b(d.lengthMode()).varint(d.lengthMs()).b(d.bendIn()).b(d.bendOut()).bool(d.melisma());
        if (protocol >= 2) w.string(d.phon());
        if (protocol >= 3) writeOverride(w, d.ext());
    }

    static void writeOverride(Writer w, VoiceOverride o) {
        int mask = o.mask();
        w.varint(mask);
        for (int i = 0; i < VoiceOverride.FIELDS - 1; i++) if (o.get(i) != null) w.f(o.get(i));
        if (o.transpose() != null) w.b(o.transpose());
    }

    static VoiceOverride readOverride(Reader r) {
        int mask = r.varint();
        if ((mask & ~VoiceOverride.ALL) != 0) throw new Wire.FormatException("unknown override bits " + mask);
        Float[] v = new Float[VoiceOverride.FIELDS];
        for (int i = 0; i < VoiceOverride.FIELDS - 1; i++) if ((mask & (1 << i)) != 0) v[i] = r.f();
        if ((mask & (1 << (VoiceOverride.FIELDS - 1))) != 0) v[VoiceOverride.FIELDS - 1] = (float) r.sb();
        return VoiceOverride.of(v);
    }

    static VocalData readData(Reader r, int protocol) {
        VocalData d = new VocalData(r.string(VocalData.MAX_SYLLABLE_BYTES), r.varint(), r.ub(), r.varint(), r.sb(), r.sb(), r.bool());
        if (protocol >= 2) d = d.withPhon(r.string(MAX_PHON_BYTES));
        return protocol >= 3 ? d.withExt(readOverride(r)) : d;
    }

    static void writeParams(Writer w, VoiceParams p) {
        w.f(p.male()).f(p.female()).f(p.child()).f(p.vibratoCents()).f(p.vibratoHz()).f(p.breathy()).f(p.ring()).f(p.volume())
            .b(p.transpose());
    }

    static VoiceParams readParams(Reader r) {
        return new VoiceParams(r.f(), r.f(), r.f(), r.f(), r.f(), r.f(), r.f(), r.f(), r.sb());
    }

    // ----- serverbound

    public record Hello(int protocol, String modVersion) {
    }

    public record Box(int x1, int y1, int z1, int x2, int y2, int z2) {
    }

    /** One edit: {@code data == null} clears the block. */
    public record EditOp(int x, int y, int z, VocalData data, Region region, boolean undo) {
        public EditOp(int x, int y, int z, VocalData data) {
            this(x, y, z, data, null, false);
        }
    }

    /**
     * A region edit (protocol 3, edit op 2): every vocal note block in the box (x,y,z of the op to {@code x2,y2,z2}), or in the player's WorldEdit selection
     * when {@code selection}; {@code clear} drops the block settings, else the fields of {@code ext} are set.
     */
    public record Region(boolean selection, int x2, int y2, int z2, boolean clear, VoiceOverride ext) {
    }

    public record VoiceEdit(int voiceId, String name, VoiceParams params) {
    }

    public static byte[] encodeHello(Hello m) {
        return new Writer().varint(m.protocol()).string(m.modVersion()).bytes();
    }

    public static Hello decodeHello(byte[] data) {
        Reader r = new Reader(data);
        Hello m = new Hello(r.varint(), r.string(64));
        r.end();
        return m;
    }

    public static byte[] encodeQuery(Box b) {
        return new Writer().i(b.x1()).i(b.y1()).i(b.z1()).i(b.x2()).i(b.y2()).i(b.z2()).bytes();
    }

    public static Box decodeQuery(byte[] data) {
        Reader r = new Reader(data);
        Box b = new Box(r.i(), r.i(), r.i(), r.i(), r.i(), r.i());
        r.end();
        return b;
    }

    public static byte[] encodeEdit(List<EditOp> ops) {
        return encodeEdit(ops, 1);
    }

    public static byte[] encodeEdit(List<EditOp> ops, int protocol) {
        if (ops.size() > MAX_EDIT) throw new IllegalArgumentException("at most " + MAX_EDIT + " edits per message");
        Writer w = new Writer().varint(ops.size());
        for (EditOp op : ops) {
            w.i(op.x()).i(op.y()).i(op.z());
            if (op.undo()) {
                w.b(3);
            } else if (op.region() != null) {
                Region g = op.region();
                w.b(2).b(g.selection() ? 1 : 0).i(g.x2()).i(g.y2()).i(g.z2()).b(g.clear() ? 1 : 0);
                writeOverride(w, g.ext());
            } else if (op.data() == null) {
                w.b(1);
            } else {
                w.b(0);
                writeData(w, op.data(), protocol);
            }
        }
        return w.bytes();
    }

    public static List<EditOp> decodeEdit(byte[] data) {
        return decodeEdit(data, 1);
    }

    public static List<EditOp> decodeEdit(byte[] data, int protocol) {
        Reader r = new Reader(data);
        int n = r.count(MAX_EDIT);
        List<EditOp> ops = new ArrayList<>(n);
        for (int k = 0; k < n; k++) {
            int x = r.i(), y = r.i(), z = r.i(), op = r.ub();
            if (op == 2 && protocol >= 3) {
                int source = r.ub();
                if (source > 1) throw new Wire.FormatException("region source " + source);
                int x2 = r.i(), y2 = r.i(), z2 = r.i(), action = r.ub();
                if (action > 1) throw new Wire.FormatException("region action " + action);
                ops.add(new EditOp(x, y, z, null, new Region(source == 1, x2, y2, z2, action == 1, readOverride(r)), false));
            } else if (op == 3 && protocol >= 3) ops.add(new EditOp(x, y, z, null, null, true));
            else if (op > 1) throw new Wire.FormatException("unknown edit op " + op);
            else ops.add(new EditOp(x, y, z, op == 0 ? readData(r, protocol) : null));
        }
        r.end();
        return ops;
    }

    public static byte[] encodeVoiceEdit(VoiceEdit m) {
        Writer w = new Writer().varint(m.voiceId()).string(m.name());
        writeParams(w, m.params());
        return w.bytes();
    }

    public static VoiceEdit decodeVoiceEdit(byte[] data) {
        Reader r = new Reader(data);
        VoiceEdit m = new VoiceEdit(r.varint(), r.string(MAX_NAME * 4), readParams(r));
        r.end();
        return m;
    }

    public static byte[] encodeVoiceDelete(int voiceId) {
        return new Writer().varint(voiceId).bytes();
    }

    public static int decodeVoiceDelete(byte[] data) {
        Reader r = new Reader(data);
        int id = r.varint();
        r.end();
        return id;
    }

    // ----- clientbound

    public record HelloReply(int protocol, boolean canEdit, int maxVoicesPerPlayer) {
    }

    public record Sing(int x, int y, int z, float midi, VocalData data) {
    }

    public record BlockData(int x, int y, int z, VocalData data) {
    }

    public record Result(int changed, int denied, int invalid, String message) {
    }

    /** A block position of {@code notevocal:cleared}. */
    public record Pos(int x, int y, int z) {
    }

    public static byte[] encodeHelloReply(HelloReply m) {
        return new Writer().varint(m.protocol()).bool(m.canEdit()).varint(m.maxVoicesPerPlayer()).bytes();
    }

    public static HelloReply decodeHelloReply(byte[] data) {
        Reader r = new Reader(data);
        HelloReply m = new HelloReply(r.varint(), r.bool(), r.varint());
        r.end();
        return m;
    }

    public static byte[] encodeVoices(List<VoiceInfo> voices) {
        Writer w = new Writer().varint(voices.size());
        for (VoiceInfo v : voices) {
            w.varint(v.id()).string(v.name()).uuid(v.owner());
            writeParams(w, v.params());
        }
        return w.bytes();
    }

    public static List<VoiceInfo> decodeVoices(byte[] data) {
        Reader r = new Reader(data);
        int n = r.count(MAX_VOICES);
        List<VoiceInfo> out = new ArrayList<>(n);
        for (int k = 0; k < n; k++) {
            int id = r.varint();
            String name = r.string(MAX_NAME * 4);
            UUID owner = r.uuid();
            out.add(new VoiceInfo(id, name, owner, readParams(r)));
        }
        r.end();
        return out;
    }

    public static byte[] encodeSing(Sing m) {
        return encodeSing(m, 1);
    }

    public static byte[] encodeSing(Sing m, int protocol) {
        Writer w = new Writer().i(m.x()).i(m.y()).i(m.z()).f(m.midi());
        writeData(w, m.data(), protocol);
        return w.bytes();
    }

    public static Sing decodeSing(byte[] data) {
        return decodeSing(data, 1);
    }

    public static Sing decodeSing(byte[] data, int protocol) {
        Reader r = new Reader(data);
        Sing m = new Sing(r.i(), r.i(), r.i(), r.f(), readData(r, protocol));
        r.end();
        return m;
    }

    public static byte[] encodeBlocks(List<BlockData> blocks) {
        return encodeBlocks(blocks, 1);
    }

    public static byte[] encodeBlocks(List<BlockData> blocks, int protocol) {
        Writer w = new Writer().varint(blocks.size());
        for (BlockData b : blocks) {
            w.i(b.x()).i(b.y()).i(b.z());
            writeData(w, b.data(), protocol);
        }
        return w.bytes();
    }

    public static List<BlockData> decodeBlocks(byte[] data) {
        return decodeBlocks(data, 1);
    }

    public static List<BlockData> decodeBlocks(byte[] data, int protocol) {
        Reader r = new Reader(data);
        int n = r.count(MAX_BLOCKS);
        List<BlockData> out = new ArrayList<>(n);
        for (int k = 0; k < n; k++) out.add(new BlockData(r.i(), r.i(), r.i(), readData(r, protocol)));
        r.end();
        return out;
    }

    public static byte[] encodeCleared(List<Pos> blocks) {
        Writer w = new Writer().varint(blocks.size());
        for (Pos p : blocks) w.i(p.x()).i(p.y()).i(p.z());
        return w.bytes();
    }

    public static List<Pos> decodeCleared(byte[] data) {
        Reader r = new Reader(data);
        int n = r.count(MAX_BLOCKS);
        List<Pos> out = new ArrayList<>(n);
        for (int k = 0; k < n; k++) out.add(new Pos(r.i(), r.i(), r.i()));
        r.end();
        return out;
    }

    public static byte[] encodeResult(Result m) {
        return new Writer().varint(m.changed()).varint(m.denied()).varint(m.invalid()).string(m.message()).bytes();
    }

    public static Result decodeResult(byte[] data) {
        Reader r = new Reader(data);
        Result m = new Result(r.varint(), r.varint(), r.varint(), r.string(4096));
        r.end();
        return m;
    }
}
