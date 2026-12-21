package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.core.ChordGrouper.Hit;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

/** 녹음: several note blocks played at the same moment (a chord); the user picks which one takes the syllable. */
final class ChordPickScreen extends VScreen {
    private final SongSession session;

    ChordPickScreen(SongSession session) {
        super("화음: 어느 블록에 넣을까요?", null);
        this.session = session;
    }

    @Override
    protected void init() {
        List<Hit<Long>> group = session.asking.peek();
        if (group == null) {
            onClose();
            return;
        }
        int x0 = this.width / 2 - 120, y = Math.max(8, this.height / 2 - 20 - group.size() * 12);
        centered(y, "화음이 들렸어요. 다음 글자 '" + (session.cursor.current() == null ? "" : session.cursor.current().label()) + "' 을(를) 넣을 블록을 고르세요.");
        y += 18;
        for (int i = 0; i < group.size(); i++) {
            Hit<Long> h = group.get(i);
            BlockPos p = BlockPos.of(h.key());
            String label = (i == 0 ? "★ 가장 높은 음  " : i == group.size() - 1 ? "가장 낮은 음  " : "") + SessionController.fmt(p)
                + "  (" + noteName(h.pitch()) + ")";
            button(x0, y, 240, label, () -> {
                session.answer(h.key());
                next();
            });
            y += 22;
        }
        button(x0, y + 4, 118, "건너뛰기", "이 화음에는 글자를 넣지 않아요", () -> {
            session.answer(null);
            next();
        });
        button(x0 + 122, y + 4, 118, "나중에", () -> {
            SessionController.dismissChordAsk();
            Minecraft.getInstance().gui.setScreen(null);
        });
    }

    private void next() {
        if (session.asking.isEmpty()) Minecraft.getInstance().gui.setScreen(null);
        else rebuildWidgets();
    }

    /** The pitch of a note block sound in semitones above its lowest note, for the list. */
    static String noteName(float semitones) {
        return Math.round(semitones + 12) + "번째 반음";
    }

    @Override
    public void onClose() {
        SessionController.dismissChordAsk();
        Minecraft.getInstance().gui.setScreen(null);
    }
}
