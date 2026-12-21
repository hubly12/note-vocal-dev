package kr.noteblock.notevocal.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;

/** Glue between the game (clicks, ticks) and {@link SongSession}: assigning clicks, picking the 녹음 area, asking about chords. */
final class SessionController {
    private static boolean picking, dismissed;
    private static int chordsSeen;

    private SessionController() {
    }

    static boolean picking() {
        return picking;
    }

    /** Where the screen goes back to after the second corner (the 녹음 set-up when null). */
    private static java.util.function.Supplier<Screen> afterPick;

    static void pickArea(Screen from) {
        pickArea(from, null);
    }

    static void pickArea(Screen from, java.util.function.Supplier<Screen> after) {
        afterPick = after;
        picking = true;
        SessionSetupScreen.cornerA = null;
        SessionSetupScreen.cornerB = null;
        Minecraft mc = Minecraft.getInstance();
        mc.gui.setScreen(null);
        say(mc, "영역의 첫 번째 모서리 블록을 우클릭하세요.");
    }

    /** A right click on a block (client side). */
    static InteractionResult use(BlockPos pos) {
        Minecraft mc = Minecraft.getInstance();
        if (picking) {
            if (SessionSetupScreen.cornerA == null) {
                SessionSetupScreen.cornerA = pos;
                say(mc, "첫 번째 모서리: " + fmt(pos) + ". 반대쪽 모서리 블록을 우클릭하세요.");
            } else {
                SessionSetupScreen.cornerB = pos;
                picking = false;
                say(mc, "영역: " + fmt(SessionSetupScreen.cornerA) + " ~ " + fmt(pos));
                mc.gui.setScreen(afterPick != null ? afterPick.get() : new SessionSetupScreen(null, SongSession.Kind.RECORD));
            }
            return InteractionResult.FAIL;
        }
        if (SheetState.adding && SongSession.isNoteBlock(mc, pos)) {
            say(mc, SheetState.add(pos.asLong()) ? "시트에 넣었어요 (" + SheetState.sheet.size() + "칸)" : "이미 시트에 있는 블록이에요.");
            return InteractionResult.FAIL;
        }
        SongSession s = SongSession.current();
        if (s != null && s.kind == SongSession.Kind.DIRECT && SongSession.isNoteBlock(mc, pos)) {
            if (!s.assign(pos.asLong())) {
                say(mc, "가사가 끝났어요. K 키로 열어서 적용하세요.");
            } else {
                if (s.cursor.done()) say(mc, "마지막 글자까지 넣었어요. K 키로 열어서 적용하세요.");
                NotePreview.preview(pos);
            }
            return InteractionResult.FAIL;
        }
        return InteractionResult.PASS;
    }

    /** A left click on a block: 되돌리기 in 직접 지정. */
    static InteractionResult attack(BlockPos pos) {
        Minecraft mc = Minecraft.getInstance();
        SongSession s = SongSession.current();
        if (s != null && s.kind == SongSession.Kind.DIRECT && SongSession.isNoteBlock(mc, pos)) {
            s.undo();
            return InteractionResult.FAIL;
        }
        return InteractionResult.PASS;
    }

    static void skipKey() {
        SongSession s = SongSession.current();
        if (s != null) s.skip();
    }

    /** The next syllable goes onto the current note. */
    static void mergeKey() {
        SongSession s = SongSession.current();
        if (s == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (!s.merge()) say(mc, "합칠 다음 글자가 없어요.");
    }

    /** The next block takes a melisma: the syllable sung last is held. */
    static void holdKey() {
        SongSession s = SongSession.current();
        if (s != null) s.hold();
    }

    static void backKey() {
        SongSession s = SongSession.current();
        if (s != null) s.undo();
    }

    static void tick(Minecraft mc) {
        if (mc.player == null) return;
        SongSession s = SongSession.current();
        if (picking) {
            if (mc.level.getGameTime() % 20 == 0) mc.player.sendOverlayMessage(Component.literal("녹음 영역: 모서리 블록을 우클릭하세요 ("
                + (SessionSetupScreen.cornerA == null ? "1/2" : "2/2") + ")"));
            return;
        }
        if (s == null) {
            if (!VocalState.pending.isEmpty() && mc.level.getGameTime() % 40 == 0)
                mc.player.sendOverlayMessage(Component.literal("노래 블록 대기 " + VocalState.pending.size() + "개 · K 키로 열어서 적용하세요"));
            return;
        }
        flushLeaving(mc, s);
        if (s.tick()) {
            s.recording = false;
            say(mc, "가사가 끝났어요. 대기 중인 " + VocalState.pending.size() + "개는 K 키로 열어서 적용하세요.");
            SongSession.end();
            return;
        }
        if (s.asking.size() != chordsSeen) {
            if (s.asking.size() > chordsSeen) dismissed = false;
            chordsSeen = s.asking.size();
        }
        if (!s.asking.isEmpty() && mc.gui.screen() == null && !dismissed) mc.gui.setScreen(new ChordPickScreen(s));
        if (mc.level.getGameTime() % 5 == 0) mc.player.sendOverlayMessage(s.status());
    }

    /**
     * The server only takes edits of blocks near the player, and a song's first blocks are far behind by the time the whole lyric is assigned. So
     * while a run goes on, the moment a pending block is three chunks away every pending edit is sent (the ones that would otherwise be dropped),
     * and the steps of the run before that can no longer be undone with the left click.
     */
    private static void flushLeaving(Minecraft mc, SongSession s) {
        if (VocalState.pending.isEmpty() || mc.level.getGameTime() % 10 != 0 || !VocalState.canEdit) return;
        int px = mc.player.getBlockX() >> 4, pz = mc.player.getBlockZ() >> 4;
        boolean leaving = false;
        for (long pos : VocalState.pending.keySet()) {
            if (Math.max(Math.abs((BlockPos.getX(pos) >> 4) - px), Math.abs((BlockPos.getZ(pos) >> 4) - pz)) >= 3) {
                leaving = true;
                break;
            }
        }
        if (!leaving) return;
        int n = VocalNet.applyPending();
        s.forgetSteps();
        if (n > 0) say(mc, "멀어지는 블록이 있어서 " + n + "개를 먼저 서버에 보냈어요. (멀리 있는 블록은 서버가 받지 않아요)");
    }

    static void dismissChordAsk() {
        dismissed = true;
    }

    static void allowChordAsk() {
        dismissed = false;
    }

    static void reset() {
        picking = false;
        dismissed = false;
        chordsSeen = 0;
        SongSession.end();
    }

    static String fmt(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    static void say(Minecraft mc, String text) {
        if (mc.player != null) mc.player.sendSystemMessage(Component.literal(VocalNet.PREFIX + text));
    }
}
