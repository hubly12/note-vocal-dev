package kr.noteblock.notevocal.client;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import kr.noteblock.notevocal.api.ModuleHost;
import kr.noteblock.notevocal.api.ModuleHost.ClientCommand;
import kr.noteblock.notevocal.api.NoteVocalModule;
import kr.noteblock.notevocal.client.VocalAudio;
import kr.noteblock.notevocal.core.Messages;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.core.VoiceInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * NoteVocal's client side: a note block with lyrics (set with the NoteBlockTools vocal module) is sung by a native voice
 * engine on this computer, and the mod edits those lyrics. Without a loadable native engine the mod stays inert: it sends
 * no hello (so the server never sends it songs), shows one notice and never touches the game.
 */
public final class VocalModule implements NoteVocalModule {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    private static ModuleHost.Key menuKey, skipKey, backKey, mergeKey, holdKey;
    private static boolean firstRunShown;
    private static boolean openMenu, openSettings, openVoices, noticeShown;
    private static net.minecraft.client.multiplayer.ClientLevel lastLevel;
    private static long joinedTick, lastHelloTick;
    private static int helloTries;
    /** The connection of the last join: a proxy server switch makes a new one (configuration phase again), which is a new server that has to be greeted. */
    private static Object lastConnection;
    /** After this many ticks without an answer the mod stops asking by itself (the K menu has a button for more). */
    private static final long HELLO_GIVE_UP = 20L * 90;
    static String version = "0";
    private static final int BLOCKS_PER_KEY = 2048, EDITS_PER_KEY = Messages.MAX_EDIT;

    private static String name(ModuleHost.Key k) {
        return k == null ? "?" : k.label();
    }

    /** The keys of the lyric run as the player has bound them, for the status line. */
    static String keyHelp() {
        return name(skipKey) + " 건너뛰기 · " + name(backKey) + " 뒤로 · " + name(mergeKey) + " 합치기 · " + name(holdKey) + " 늘이기";
    }

    @Override
    public void start(ModuleHost host, Map<String, byte[]> state) {
        version = host.version();
        VocalSettings.bind(host.storage());
        SheetState.bind(host.storage());
        VocalSettings.load();
        VocalAudio.bind(host.audio());
        VocalAudio.bindStorage(host.storage());
        VocalNet.register(host);
        MenuScreen.devPanel = host.devPanel();
        menuKey = host.key("menu");
        skipKey = host.key("skip");
        backKey = host.key("back");
        mergeKey = host.key("merge");
        holdKey = host.key("hold");
        host.onJoin(VocalModule::onJoin);
        host.onDisconnect(VocalModule::onDisconnect);
        host.onStopping(VocalAudio::shutdown);
        host.onClientTick(VocalModule::tick);
        host.onUseBlock(pos -> VocalState.helloed ? SessionController.use(pos) : InteractionResult.PASS);
        host.onAttackBlock(pos -> VocalState.helloed ? SessionController.attack(pos) : InteractionResult.PASS);
        host.onWorldRender(LabelRenderer::render);
        host.onSound(VocalHooks::onSound);
        host.registerCommand(List.of("보컬", "notevocal"), commands());
        restore(state);
        if (VocalState.helloed) VocalAudio.warm(); // a swap while connected: the engine is back before the first note
        Minecraft now = Minecraft.getInstance();
        if (!VocalState.helloed && now.level != null && now.player != null) onJoin(now); // started while connected, nothing handed over
        LOG.info("NoteVocal module {} started ({} voices, {} blocks carried over)", version, VocalState.voices.size(), VocalState.blocks.size());
    }

    @Override
    public Map<String, byte[]> stop() {
        Map<String, byte[]> out = new HashMap<>();
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(bytes);
            d.writeBoolean(VocalState.helloed);
            d.writeBoolean(VocalState.canEdit);
            d.writeInt(VocalState.protocol);
            d.writeInt(VocalState.maxVoices);
            d.writeInt(VocalState.currentVoice);
            d.writeLong(joinedTick);
            out.put("state", bytes.toByteArray());
            out.put("voices", Messages.encodeVoices(VocalState.voiceList()));
            List<Messages.BlockData> blocks = new ArrayList<>();
            VocalState.blocks.forEach((pos, data) -> blocks.add(new Messages.BlockData(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos), data)));
            for (int i = 0, n = 0; i < blocks.size(); i += BLOCKS_PER_KEY, n++)
                out.put("blocks." + n, Messages.encodeBlocks(blocks.subList(i, Math.min(blocks.size(), i + BLOCKS_PER_KEY)), Messages.PROTOCOL));
            List<Messages.EditOp> pending = new ArrayList<>();
            VocalState.pending.forEach((pos, data) -> pending.add(new Messages.EditOp(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos), data)));
            for (int i = 0, n = 0; i < pending.size(); i += EDITS_PER_KEY, n++)
                out.put("pending." + n, Messages.encodeEdit(pending.subList(i, Math.min(pending.size(), i + EDITS_PER_KEY)), Messages.PROTOCOL));
            if (SheetState.sheet != null)
                out.put("sheet", SheetState.sheet.toJson(k -> new int[] {BlockPos.getX(k), BlockPos.getY(k), BlockPos.getZ(k)}).getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            LOG.warn("NoteVocal could not hand its state over; the next module asks the server again", e);
            out.clear();
        }
        VocalAudio.handOver();
        return out;
    }

    /** Takes over what the module before this one knew, so a world stays sung without a new hello. Anything unreadable is dropped. */
    private static void restore(Map<String, byte[]> state) {
        byte[] st = state.get("state");
        if (st == null) return;
        try {
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(st));
            VocalState.helloed = d.readBoolean();
            VocalState.canEdit = d.readBoolean();
            VocalState.protocol = d.readInt();
            VocalState.maxVoices = d.readInt();
            VocalState.currentVoice = d.readInt();
            joinedTick = d.readLong();
            byte[] voices = state.get("voices");
            if (voices != null) VocalState.setVoices(Messages.decodeVoices(voices));
            for (int n = 0; state.containsKey("blocks." + n); n++)
                for (Messages.BlockData b : Messages.decodeBlocks(state.get("blocks." + n), Messages.PROTOCOL))
                    VocalState.blocks.put(BlockPos.asLong(b.x(), b.y(), b.z()), b.data());
            for (int n = 0; state.containsKey("pending." + n); n++)
                for (Messages.EditOp op : Messages.decodeEdit(state.get("pending." + n), Messages.PROTOCOL))
                    VocalState.pending.put(BlockPos.asLong(op.x(), op.y(), op.z()), op.data());
            byte[] sheet = state.get("sheet");
            if (sheet != null) SheetState.sheet = kr.noteblock.notevocal.core.SongSheet.fromJson(new String(sheet, StandardCharsets.UTF_8),
                a -> BlockPos.asLong(a[0], a[1], a[2]), SheetState.serverView());
            Minecraft mc = Minecraft.getInstance();
            lastLevel = mc.level;
            firstRunShown = true;
            VocalHooks.tick = Math.max(VocalHooks.tick, joinedTick);
        } catch (IOException | RuntimeException e) {
            LOG.warn("NoteVocal could not take over the state of the earlier module ({}); starting empty", e.toString());
            VocalState.reset();
            SheetState.sheet = null;
        }
    }

    private static ClientCommand commands() {
        return new ClientCommand("", c -> {
            openMenu = true;
            return 1;
        },
            new ClientCommand("설정", c -> {
                openSettings = true;
                return 1;
            }),
            new ClientCommand("목소리", c -> {
                openVoices = true;
                return 1;
            }),
            new ClientCommand("적용", f -> {
                int n = VocalNet.applyPending();
                f.send(Component.literal(VocalNet.PREFIX + n + "개를 서버에 보냈어요." + MenuScreen.farNote()));
                return 1;
            }),
            new ClientCommand("취소", f -> {
                VocalState.pending.clear();
                SessionController.reset();
                f.send(Component.literal(VocalNet.PREFIX + "대기 중인 변경을 모두 취소했어요."));
                return 1;
            }),
            // The server's admin commands (NoteBlockTools: /보컬 정보, /보컬 지우기 ...) share the name; a client command that is unknown is passed on to
            // the server, so they keep working for players who have this mod.
            ClientCommand.forwarded("정보"), ClientCommand.forwarded("info"), ClientCommand.forwarded("지우기"), ClientCommand.forwarded("clear"));
    }

    private static void onJoin(Minecraft client) {
        VocalState.reset();
        VocalNet.reset();
        VocalHooks.reset();
        SessionController.reset();
        helloTries = 0;
        joinedTick = VocalHooks.tick;
        lastConnection = client.getConnection();
        if (!VocalAudio.available()) {
            if (!noticeShown && client.player != null) {
                noticeShown = true;
                client.player.sendSystemMessage(Component.literal(VocalNet.PREFIX
                    + "노래 엔진을 불러오지 못해서 노래 블록이 조용해요. (설정 화면에서 이유를 볼 수 있어요)"));
            }
            return;
        }
        VocalNet.sendHelloBoth(version);
        lastHelloTick = VocalHooks.tick;
        helloTries = 1;
    }

    /** The K menu's "다시 연결 시도": asks the server again and keeps asking for a while. */
    static void retryHello() {
        if (!VocalAudio.available()) return;
        helloTries = 0;
        joinedTick = VocalHooks.tick;
        VocalNet.sendHelloBoth(version);
        lastHelloTick = VocalHooks.tick;
        helloTries = 1;
    }

    private static void onDisconnect() {
        VocalAudio.shutdown();
        VocalState.reset();
        VocalNet.reset();
        VocalHooks.reset();
        SessionController.reset();
        lastLevel = null;
        lastConnection = null;
    }

    private static void tick(Minecraft mc) {
        VocalHooks.tick(mc);
        if (mc.level == null || mc.player == null) return;
        Object connection = mc.getConnection();
        if (connection != lastConnection) {
            // a new connection object without a join event (a server switch through a proxy re-enters the configuration phase): a new server, greet it
            boolean seenBefore = lastConnection != null;
            lastConnection = connection;
            if (seenBefore) onJoin(mc);
        }
        if (mc.level != lastLevel) {
            // another world or dimension: what sang there is silenced, what was known about its blocks is dropped
            if (lastLevel != null) {
                VocalAudio.stopAll();
                VocalState.blocks.clear();
                VocalState.pending.clear();
                SessionController.reset();
                VocalHooks.reset();
            }
            lastLevel = mc.level;
        }
        if (!VocalAudio.available()) {
            if (openMenu || openSettings) {
                openMenu = openSettings = false;
                mc.gui.setScreen(new SettingsScreen(null));
            }
            return;
        }
        if (VocalState.helloed && !VocalSettings.firstRunDone && !firstRunShown && mc.gui.screen() == null) {
            firstRunShown = true;
            if (System.getProperty("notevocal.check") == null) mc.gui.setScreen(new FirstRunScreen(null));
        }
        // unanswered: after the join, again at 5, 10 and 15 s, then every 10 s until 90 s (a proxy server switch can swallow the first ones)
        if (!VocalState.helloed && VocalHooks.tick - joinedTick < HELLO_GIVE_UP && VocalHooks.tick - lastHelloTick >= (helloTries < 4 ? 100 : 200)) {
            VocalNet.sendHelloBoth(version);
            lastHelloTick = VocalHooks.tick;
            helloTries++;
        }
        VocalAudio.tick(mc);
        VocalNet.tick(mc);
        SessionController.tick(mc);
        if (LabelRenderer.wanted(mc)) VocalNet.queryAround(mc, false);
        while (menuKey.consumeClick()) {
            if (mc.gui.screen() == null) {
                SessionController.allowChordAsk();
                openMenu = true;
            }
        }
        while (skipKey.consumeClick()) if (mc.gui.screen() == null) SessionController.skipKey();
        while (backKey.consumeClick()) if (mc.gui.screen() == null) SessionController.backKey();
        while (mergeKey.consumeClick()) if (mc.gui.screen() == null) SessionController.mergeKey();
        while (holdKey.consumeClick()) if (mc.gui.screen() == null) SessionController.holdKey();
        Screen next = null;
        if (openMenu) next = new MenuScreen();
        else if (openSettings) next = new SettingsScreen(null);
        else if (openVoices) next = new VoiceEditorScreen(null, VocalState.currentVoice);
        if (next != null && (mc.gui.screen() == null || mc.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen == false)) {
            openMenu = openSettings = openVoices = false;
            if (mc.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen) mc.gui.setScreen(null);
            mc.gui.setScreen(next);
            if (VocalState.helloed) VocalNet.queryAround(mc, true);
        }
    }
}
