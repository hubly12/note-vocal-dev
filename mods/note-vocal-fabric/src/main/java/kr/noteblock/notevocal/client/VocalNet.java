package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.core.Messages;
import kr.noteblock.notevocal.core.Messages.BlockData;
import kr.noteblock.notevocal.core.Messages.EditOp;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.core.VoiceInfo;
import kr.noteblock.notevocal.voice.VoiceParams;
import kr.noteblock.notevocal.core.Wire;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import kr.noteblock.notevocal.api.ModuleHost;
import kr.noteblock.notevocal.client.VocalAudio;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The NoteVocal channels: registration, the handlers of the five clientbound messages and the senders. */
final class VocalNet {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    static final String PREFIX = "[노래 블록] ";
    private static final ArrayDeque<byte[]> editBatches = new ArrayDeque<>();
    private static long lastBatchTick;
    private static long lastQueryTick = Long.MIN_VALUE;
    private static BlockPos lastQueryCenter;

    private VocalNet() {
    }

    private static ModuleHost host;
    private static boolean sangOnce;

    static void register(ModuleHost h) {
        host = h;
        h.onPacket("hello", d -> guarded("hello", () -> onHello(d)));
        h.onPacket("voices", d -> guarded("voices", () -> onVoices(d)));
        h.onPacket("sing", d -> guarded("sing", () -> onSing(d)));
        h.onPacket("blocks", d -> guarded("blocks", () -> onBlocks(d)));
        h.onPacket("result", d -> guarded("result", () -> onResult(d)));
        h.onPacket("cleared", d -> guarded("cleared", () -> onCleared(d)));
    }

    /** A malformed message from the server is logged and dropped; it never reaches the game. */
    private static void guarded(String what, Runnable r) {
        try {
            r.run();
        } catch (Wire.FormatException e) {
            LOG.warn("Bad notevocal:{} message: {}", what, e.getMessage());
        } catch (RuntimeException e) {
            LOG.warn("notevocal:{} handler failed", what, e);
        }
    }

    // ----- clientbound

    private static void onHello(byte[] data) {
        Messages.HelloReply r = Messages.decodeHelloReply(data);
        // two hellos are answered (protocol 1, then 2); the newest protocol seen on this connection wins even if the answers arrive in another order,
        // because a mod that fell back to 1 would send every lyric without its pronunciation (the server then sings the bare spelling as Spanish)
        VocalState.protocol = Math.max(VocalState.protocol, Math.max(1, Math.min(Messages.PROTOCOL, r.protocol())));
        VocalState.canEdit = r.canEdit();
        VocalState.maxVoices = r.maxVoicesPerPlayer();
        VocalState.helloed = true;
        VocalAudio.warm();
        Phonetics.warmAsync();
        LOG.info("NoteVocal server hello: protocol {}, canEdit {}, max voices {}", r.protocol(), r.canEdit(), r.maxVoicesPerPlayer());
    }

    private static void onVoices(byte[] data) {
        VocalState.setVoices(Messages.decodeVoices(data));
    }

    private static void onSing(byte[] data) {
        Messages.Sing s = Messages.decodeSing(data, VocalState.protocol);
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        VoiceParams params = VocalState.paramsOf(s.data().voiceId());
        if (params == null) return; // an unknown or deleted voice: stay silent
        params = s.data().ext().apply(params);
        VocalState.lastSingParams = params;
        long pos = BlockPos.asLong(s.x(), s.y(), s.z());
        if (!sangOnce) {
            sangOnce = true;
            LOG.info("NoteVocal module {} received its first sing message (voice {})", VocalModule.version, s.data().voiceId());
        }
        VocalHooks.sang(pos);
        // the packet carries the block's data: a block that sings is known even if no query ever listed it
        VocalState.blocks.put(pos, s.data());
        NowSinging.sing(pos, s.data(), System.nanoTime());
        if (!VocalAudio.available()) return;
        VocalAudio.sing(s.data().voiceId(), params, s.data(), s.midi(), s.x() + 0.5, s.y() + 0.5, s.z() + 0.5, mc.level.getGameTime());
    }

    private static void onBlocks(byte[] data) {
        List<BlockData> list = Messages.decodeBlocks(data, VocalState.protocol);
        Set<String> syllables = new LinkedHashSet<>();
        for (BlockData b : list) {
            VocalState.blocks.put(BlockPos.asLong(b.x(), b.y(), b.z()), b.data());
            if (!b.data().syllable().isEmpty()) syllables.add(b.data().singText());
        }
        VocalAudio.prepare(syllables);
    }

    /** Stored lyrics disappeared on the server (block broken, cleared, pasted over...): the blocks leave the cache, so their labels go at once. Pending edits stay. */
    private static void onCleared(byte[] data) {
        for (Messages.Pos p : Messages.decodeCleared(data)) VocalState.blocks.remove(BlockPos.asLong(p.x(), p.y(), p.z()));
    }

    private static void onResult(byte[] data) {
        Messages.Result r = Messages.decodeResult(data);
        VocalState.lastResult = r.message();
        Minecraft mc = Minecraft.getInstance();
        VocalState.lastResultTick = mc.level == null ? 0 : mc.level.getGameTime();
        if (mc.player != null && (!r.message().isBlank() || r.denied() > 0 || r.invalid() > 0))
            mc.player.sendSystemMessage(Component.literal(PREFIX + r.message()
                + (r.denied() > 0 || r.invalid() > 0 ? " (거부 " + r.denied() + ", 잘못됨 " + r.invalid() + ")" : "")));
        if (r.changed() > 0) lastQueryTick = Long.MIN_VALUE; // look again soon
    }

    // ----- serverbound

    private static void send(String channel, byte[] data) {
        host.send(channel, data);
    }

    /**
     * Both hellos at once, protocol 1 first and then the newest. A server of protocol 1 (NoteBlockTools up to 2.23.2) answers the first and
     * silently ignores the second (it logs one line and sends nothing); a server of protocol 2 answers both, the last answer wins and is
     * the newest. The mod adopts the protocol of the latest answer, so nobody waits for a timeout.
     */
    static void sendHelloBoth(String modVersion) {
        LOG.info("NoteVocal hello sent to the server (protocols 1 to {}), no answer yet: {}", Messages.PROTOCOL, !VocalState.helloed);
        for (int p = 1; p <= Messages.PROTOCOL; p++) sendHello(modVersion, p);
    }

    /** One hello of the given protocol. */
    static void sendHello(String modVersion, int protocol) {
        send("hello", Messages.encodeHello(new Messages.Hello(protocol, modVersion)));
    }

    static void query(BlockPos a, BlockPos b) {
        send("query", Messages.encodeQuery(new Messages.Box(a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ())));
    }

    /**
     * Where the player is looking from: the player, or the camera while watching (NoteCamera puts the view on an entity far from the
     * player, and the player's own position stays where the watching began).
     */
    static BlockPos viewPos(Minecraft mc) {
        var camera = mc.gameRenderer.mainCamera();
        if (camera != null && camera.isInitialized() && mc.getCameraEntity() != mc.player) return BlockPos.containing(camera.position());
        return mc.player.blockPosition();
    }

    /** Asks for the vocal blocks around the view (a 63-block cube), when the last answer is old or far. */
    static void queryAround(Minecraft mc, boolean force) {
        if (mc.player == null || mc.level == null || !VocalState.helloed) return;
        long now = mc.level.getGameTime();
        BlockPos at = viewPos(mc);
        if (!force && lastQueryCenter != null && now - lastQueryTick < 400 && lastQueryCenter.distSqr(at) < 12 * 12) return;
        if (now - lastQueryTick < 20 && lastQueryTick != Long.MIN_VALUE && !force) return;
        lastQueryTick = now;
        lastQueryCenter = at;
        query(at.offset(-31, -31, -31), at.offset(31, 31, 31));
    }

    /** Sends one batch of edits straight away (the block editor). */
    /** Region edit by the player's WorldEdit selection (protocol 3): the server finds every vocal block in it. */
    static void sendRegionBySelection(boolean clear, kr.noteblock.notevocal.voice.VoiceOverride ext) {
        sendEdits(List.of(new EditOp(0, 0, 0, null, new Messages.Region(true, 0, 0, 0, clear, ext), false)));
    }

    /** Takes back the last region edit of this player on the server. */
    static void sendRegionUndo() {
        sendEdits(List.of(new EditOp(0, 0, 0, null, null, true)));
    }

    static void sendEdits(List<EditOp> ops) {
        for (int i = 0; i < ops.size(); i += Messages.MAX_EDIT)
            send("edit", Messages.encodeEdit(ops.subList(i, Math.min(ops.size(), i + Messages.MAX_EDIT)), VocalState.protocol));
        for (EditOp op : ops) {
            if (op.region() != null || op.undo()) continue;
            long pos = BlockPos.asLong(op.x(), op.y(), op.z());
            if (op.data() == null) VocalState.blocks.remove(pos);
            else VocalState.blocks.put(pos, op.data());
        }
    }

    /**
     * Whether the server will still take an edit of this block from where the player stands: it allows the chunks within the player's view distance
     * and at least four chunks around (docs/note-vocal.md, "Edit reach"). Three chunks always count; further out only a chunk the client has with its
     * outer neighbour (the server sent them because the player is that close). An edit outside is dropped by the server and shows only as a count.
     */
    static boolean inReach(Minecraft mc, long pos) {
        if (mc.player == null || mc.level == null) return false;
        int cx = BlockPos.getX(pos) >> 4, cz = BlockPos.getZ(pos) >> 4, px = mc.player.getBlockX() >> 4, pz = mc.player.getBlockZ() >> 4;
        int dx = cx - px, dz = cz - pz;
        if (Math.max(Math.abs(dx), Math.abs(dz)) <= 3) return true;
        return mc.level.hasChunk(cx, cz) && mc.level.hasChunk(cx + Integer.signum(dx), cz + Integer.signum(dz));
    }

    /** How many pending edits {@link #applyPending} left because their blocks are out of the server's reach (shown by the caller). */
    static int lastLeftFar;

    /**
     * Moves the pending edits that the server can still take into batches of at most 256 that {@link #tick} sends two ticks apart (the server allows
     * 20 messages a second). Edits of blocks out of reach stay pending (and {@link #lastLeftFar} counts them): sending them would only have the
     * server skip them while this client believed them saved.
     */
    static int applyPending() {
        Minecraft mc = Minecraft.getInstance();
        List<EditOp> ops = new ArrayList<>();
        var it = VocalState.pending.entrySet().iterator();
        lastLeftFar = 0;
        while (it.hasNext()) {
            var e = it.next();
            long pos = e.getKey();
            if (!inReach(mc, pos)) {
                lastLeftFar++;
                continue;
            }
            VocalData data = e.getValue();
            ops.add(new EditOp(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos), data == null ? null : data.normalized()));
            it.remove();
        }
        for (int i = 0; i < ops.size(); i += Messages.MAX_EDIT)
            editBatches.add(Messages.encodeEdit(ops.subList(i, Math.min(ops.size(), i + Messages.MAX_EDIT)), VocalState.protocol));
        for (EditOp op : ops) {
            if (op.region() != null || op.undo()) continue;
            long pos = BlockPos.asLong(op.x(), op.y(), op.z());
            if (op.data() == null) VocalState.blocks.remove(pos);
            else VocalState.blocks.put(pos, op.data());
        }
        return ops.size();
    }

    /**
     * Area actions: the edits go out in batches of at most 256 two ticks apart, like 적용, and the cache follows at once. Nothing is left
     * pending; the server's answer says what it skipped.
     */
    static int queueEdits(List<EditOp> ops) {
        for (int i = 0; i < ops.size(); i += Messages.MAX_EDIT)
            editBatches.add(Messages.encodeEdit(ops.subList(i, Math.min(ops.size(), i + Messages.MAX_EDIT)), VocalState.protocol));
        for (EditOp op : ops) {
            if (op.region() != null || op.undo()) continue;
            long pos = BlockPos.asLong(op.x(), op.y(), op.z());
            if (op.data() == null) VocalState.blocks.remove(pos);
            else VocalState.blocks.put(pos, op.data());
        }
        return ops.size();
    }

    static int queuedBatches() {
        return editBatches.size();
    }

    static void saveVoice(int id, String name, VoiceParams params) {
        send("voice_edit", Messages.encodeVoiceEdit(new Messages.VoiceEdit(id, name, params.clamped())));
    }

    static void deleteVoice(int id) {
        send("voice_delete", Messages.encodeVoiceDelete(id));
    }

    static void tick(Minecraft mc) {
        if (mc.level == null) return;
        long now = mc.level.getGameTime();
        if (!editBatches.isEmpty() && now - lastBatchTick >= 2) {
            lastBatchTick = now;
            send("edit", editBatches.poll());
        }
    }

    static void reset() {
        editBatches.clear();
        lastQueryTick = Long.MIN_VALUE;
        lastQueryCenter = null;
    }
}
