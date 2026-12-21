package kr.noteblock.notevocal.client;

import java.io.IOException;
import java.util.List;
import kr.noteblock.notevocal.core.SongSheet;
import kr.noteblock.notevocal.core.SongSheet.Cell;
import kr.noteblock.notevocal.voice.VocalData;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * 가사 시트: the song as one line of cells in play order. Click a cell to select it, shift-click to select a range; the actions below work on
 * the selection (fill lyrics, clear, voice, length, melisma, merge, take out of the sheet), 되돌리기 undoes one action, 적용 sends what differs
 * from the server. A sheet is made from a play-through (연주 들으며 만들기), by clicking blocks, or from an area, and is kept in a file.
 * The selected blocks are drawn green in the world.
 */
final class SheetScreen extends VScreen {
    private static int scroll, anchor = -1, mode = VocalData.LEGATO, ms = 400;
    private static String asking = "";
    private static int fileIndex;

    /** Where the row of cells is on this screen (for the mouse) and how many fit. */
    private int rowX, rowY, perPage = 4;
    private static int cursor, melismaDepth = -1;
    private static boolean dragging;
    private static double dragX;
    private int edgeTicks;
    private StringWidget info, status;
    private EditBox cellText;
    private Button undoButton;

    SheetScreen(Screen parent) {
        super("가사 시트", parent);
    }

    private SongSheet sheet() {
        return SheetState.sheet;
    }

    @Override
    protected void init() {
        int w = 416, x0 = this.width / 2 - w / 2, y = 3;
        centered(y, "가사 시트");
        y += 12;
        info = text(x0, y, w, "");
        y += 12;
        SongSheet s = sheet();
        if (s == null || s.size() == 0) {
            buildSources(x0, y, w, true);
            return;
        }
        // the line of cells
        perPage = Math.max(4, (w - 64) / 44);
        rowX = x0 + 18;
        rowY = y;
        scroll = Math.max(0, Math.min(Math.max(0, s.size() - perPage), scroll));
        button(x0, y, 16, "◀", () -> scrollBy(-perPage));
        for (int k = 0; k < perPage && scroll + k < s.size(); k++) {
            int i = scroll + k;
            Cell c = s.get(i);
            String label = c.data() == null ? "·" : c.data().melisma() && c.data().syllable().isEmpty() ? "~" : c.data().syllable();
            if (label.length() > 4) label = label.substring(0, 3) + "…";
            Component text = Component.literal(label).withStyle(s.selected(i) ? ChatFormatting.GREEN : changed(s, c) ? ChatFormatting.AQUA : ChatFormatting.WHITE);
            Button b = button(x0 + 18 + k * 44, y, 43, "", () -> click(i));
            b.setMessage(text);
            b.setTooltip(Tooltip.create(Component.literal(describe(i, c))));
        }
        button(x0 + w - 16, y, 16, "▶", () -> scrollBy(perPage));
        y += 22;
        int total = s.size();
        slider(x0, y, w, "위치", 0, Math.max(1, total - 1), 1, Math.min(scroll, Math.max(1, total - 1)), v -> (int) v + 1 + " / " + total, v -> {
            scroll = (int) Math.round(v);
            asking = "";
            reopen();
        });
        y += 22;
        // text of the selected cell
        if (s.hasSelection() && s.from() == s.to()) {
            Cell c = s.get(s.from());
            text(x0, y + 6, 70, "이 칸의 글자");
            cellText = editBox(x0 + 72, y, 80, c.data() == null ? "" : c.data().syllable(), 8);
            button(x0 + 156, y, 60, "바꾸기", this::setCellText);
            button(x0 + 220, y, w - 220, c.data() == null ? "(이 칸에는 가사가 없어요)" : "목소리 " + VocalState.voiceName(c.data().voiceId()), () -> {
            }).active = false;
        } else {
            text(x0, y + 6, w, s.hasSelection() ? "선택한 칸 " + (s.to() - s.from() + 1) + "개 (" + (s.from() + 1) + "~" + (s.to() + 1) + "번째)" : "칸을 눌러 고르세요. Shift를 누르고 누르면 범위가 돼요.");
        }
        y += 22;
        int q = (w - 6) / 4;
        button(x0, y, q, "가사 채우기…", "고른 칸부터 가사를 붙여넣어 한 칸에 한 글자씩 넣어요", () -> Minecraft.getInstance().gui.setScreen(new SessionSetupScreen(this, SongSession.Kind.SHEET)));
        button(x0 + (q + 2), y, q, "가사 지우기", () -> ask("지울까요?", "CLEAR")).active = s.hasSelection();
        button(x0 + 2 * (q + 2), y, q, "목소리: " + VocalState.voiceName(VocalState.currentVoice), "지금 고른 목소리로 바꿔요. 목소리는 K 메뉴에서 골라요", () -> ask("지금 고른 목소리로 바꿀까요?", "VOICE"))
            .active = s.hasSelection() && VocalState.currentVoice > 0;
        button(x0 + 3 * (q + 2), y, q, "합치기", "다음 칸의 글자를 이 칸에 합쳐 한 음에 넣어요 (다음 칸은 모음 잇기가 돼요)", () -> {
            if (!s.mergeWithNext(s.from())) say("합칠 수 없어요 (두 칸 모두 글자가 있어야 해요).");
            reopen();
        }).active = s.hasSelection() && s.from() == s.to();
        y += 22;
        button(x0, y, q, "길이: " + BlockEditorScreen.MODE_NAMES[mode], () -> {
            mode = (mode + 1) % 3;
            reopen();
        });
        slider(x0 + (q + 2), y, q, "고정", 30, 8000, 10, ms, v -> Math.round(v) + "ms", v -> ms = (int) Math.round(v)).active = mode == VocalData.FIXED;
        button(x0 + 2 * (q + 2), y, q, "길이 바꾸기", () -> ask("이 길이로 바꿀까요?", "LENGTH")).active = s.hasSelection();
        button(x0 + 3 * (q + 2), y, q, "시트에서 빼기", "시트에서만 빼요. 블록의 가사는 그대로예요", () -> ask("시트에서 뺄까요?", "REMOVE")).active = s.hasSelection();
        y += 22;
        button(x0, y, q, "모음 잇기 켜기 (~)", "고른 칸의 글자를 지우고 앞 글자의 모음을 이어서 불러요", () -> ask("모음 잇기로 바꿀까요? (글자가 지워져요)", "MELISMA_ON")).active = s.hasSelection();
        button(x0 + (q + 2), y, q, "모음 잇기 끄기", () -> ask("모음 잇기에서 풀까요?", "MELISMA_OFF")).active = s.hasSelection();
        undoButton = button(x0 + 2 * (q + 2), y, q, "되돌리기", () -> {
            s.undo();
            reopen();
        });
        undoButton.active = s.canUndo();
        int changes = s.changes();
        Button apply = button(x0 + 3 * (q + 2), y, q, changes == 0 ? "적용 (바뀐 것 없음)" : "적용 (" + changes + "개)", () -> {
            int n = SheetState.apply();
            say(n + "개를 서버에 보냈어요. 서버가 거절한 것은 채팅에 나와요." + farNote());
            reopen();
        });
        apply.active = changes > 0 && VocalState.canEdit;
        y += 22;
        if (!asking.isEmpty()) {
            int n = s.to() - s.from() + 1;
            text(x0, y + 6, w - 160, "고른 칸 " + n + "개를 " + askText());
            button(x0 + w - 156, y, 76, "네", this::confirm);
            button(x0 + w - 78, y, 78, "아니요", () -> {
                asking = "";
                reopen();
            });
            y += 22;
        }
        buildSources(x0, y, w, false);
    }

    static final String HINT1 = "드래그: 범위 · ←→: 이동 · Shift+←→: 넓히기 · Ctrl+A: 전체 · Del: 지우기 · Ctrl+Z/Y: 되돌리기/다시";
    static final String HINT2 = "Enter: 가사 채우기 · Ctrl+Enter: 적용 · ~: 모음 잇기 · [ : 합치기 · ] : 늘이기 · Esc: 닫기";

    private static String farNote() {
        return SheetState.lastLeftFar == 0 ? "" : " 너무 멀리 있는 칸 " + SheetState.lastLeftFar + "개는 보내지 않았어요 (그 근처로 가서 다시 적용하세요).";
    }

    private String askLine = "";

    private String askText() {
        return askLine;
    }

    private void ask(String line, String kind) {
        askLine = line;
        asking = kind;
        reopen();
    }

    private void confirm() {
        SongSheet s = sheet();
        String kind = asking;
        asking = "";
        switch (kind) {
            case "CLEAR" -> s.clear();
            case "VOICE" -> s.voice(VocalState.currentVoice);
            case "LENGTH" -> s.length(mode, ms);
            case "REMOVE" -> s.removeSelected();
            case "MELISMA_ON" -> s.melisma(true, VocalState.currentVoice);
            case "MELISMA_OFF" -> s.melisma(false, VocalState.currentVoice);
            default -> {
            }
        }
        reopen();
    }

    /** The ways to get a sheet and the file buttons. */
    private void buildSources(int x0, int y, int w, boolean empty) {
        int q = (w - 6) / 4;
        button(x0, y, q, SheetState.listening ? "듣기 끝내기 (" + SheetState.heardCount() + "개)" : "연주 들으며 만들기", "곡을 틀면 들린 노트 블록이 들린 순서대로 시트가 돼요. 한 번 더 누르면 끝나요", () -> {
            if (SheetState.listening) {
                SheetState.stopListening("새 시트");
                SheetState.adding = false;
                scroll = 0;
                anchor = -1;
                say("시트를 만들었어요 (" + SheetState.sheet.size() + "칸).");
            } else {
                SheetState.startListening();
                SheetState.adding = false;
                say("곡을 틀어 주세요. 화면을 닫고 곡을 듣다가 K 키로 다시 열어 '듣기 끝내기'를 누르세요.");
                Minecraft.getInstance().gui.setScreen(null);
            }
        });
        button(x0 + (q + 2), y, q, SheetState.adding ? "블록 넣기 끝내기" : "블록을 눌러 넣기", "화면을 닫고 노트 블록을 우클릭하면 눌러서 넣은 순서대로 시트에 들어가요", () -> {
            SheetState.adding = !SheetState.adding;
            SheetState.listening = false;
            if (SheetState.adding) {
                if (SheetState.sheet == null) SheetState.sheet = new SongSheet("새 시트");
                say("노트 블록을 우클릭하면 시트에 차례로 들어가요. K 키로 다시 열어 '끝내기'를 누르세요.");
                Minecraft.getInstance().gui.setScreen(null);
            } else {
                reopen();
            }
        });
        button(x0 + 2 * (q + 2), y, q, "영역에서 불러오기", "두 번 클릭한 상자 안의 저장된 가사를 읽는 순서(서→동, 북→남)로 시트에 넣어요", () ->
            SessionController.pickArea(this, () -> {
                BlockPos a = SessionSetupScreen.cornerA, b = SessionSetupScreen.cornerB;
                SheetState.fromBox("영역 시트", a, b);
                return new SheetScreen(parent);
            }));
        button(x0 + 3 * (q + 2), y, q, "새 빈 시트", () -> {
            SheetState.sheet = new SongSheet("새 시트");
            reopen();
        });
        y += 22;
        List<String> files = SheetState.files();
        fileIndex = Math.max(0, Math.min(Math.max(0, files.size() - 1), fileIndex));
        button(x0, y, q, "저장", "config/notevocal-sheets 폴더에 파일로 저장해요", () -> {
            try {
                SheetState.save();
                say("'" + sheet().name() + "' 시트를 저장했어요.");
            } catch (IOException e) {
                say("저장하지 못했어요: " + e.getMessage());
            }
        }).active = sheet() != null && sheet().size() > 0;
        button(x0 + (q + 2), y, q, files.isEmpty() ? "저장된 시트 없음" : "파일: " + files.get(fileIndex), () -> {
            fileIndex = (fileIndex + 1) % Math.max(1, files.size());
            reopen();
        }).active = files.size() > 1;
        button(x0 + 2 * (q + 2), y, q, "불러오기", () -> {
            try {
                SheetState.load(files.get(fileIndex));
                scroll = 0;
                say("시트를 불러왔어요 (" + SheetState.sheet.size() + "칸).");
            } catch (IOException | RuntimeException e) {
                say("파일을 읽지 못했어요: " + e.getMessage());
            }
            reopen();
        }).active = !files.isEmpty();
        button(x0 + 3 * (q + 2), y, q, "닫기", this::onClose);
        y += 24;
        status = text(x0, y, w, "");
        if (!empty) {
            centered(y + 12, HINT1);
            centered(y + 24, HINT2);
        }
        refreshInfo(empty);
    }

    private void refreshInfo(boolean empty) {
        SongSheet s = sheet();
        String t;
        if (SheetState.listening) t = "곡을 듣는 중: 지금까지 " + SheetState.heardCount() + "개의 노트 블록";
        else if (SheetState.adding) t = "블록을 우클릭하면 시트에 넣어요";
        else if (s == null || s.size() == 0) t = "시트가 비어 있어요. 아래에서 만들어 주세요.";
        else t = "'" + s.name() + "' · " + s.size() + "칸 · 바뀐 것 " + s.changes() + "개 (하늘색 글자)";
        info.setMessage(Component.literal(t));
        if (status != null) status.setMessage(Component.literal(VocalState.lastResult.isBlank() ? "" : "서버: " + VocalState.lastResult));
    }

    private static boolean changed(SongSheet s, Cell c) {
        // a cell differs from the server when it is among the edits (cheap enough for a page of cells: edits() is cached by identity in practice)
        return changedSet(s).contains(c.pos());
    }

    private static SongSheet cachedFor;
    private static List<SongSheet.Cell> cachedCells;
    private static java.util.Set<Long> cachedSet = java.util.Set.of();

    private static java.util.Set<Long> changedSet(SongSheet s) {
        if (cachedFor != s || cachedCells != s.cells()) {
            java.util.Set<Long> set = new java.util.HashSet<>();
            for (SongSheet.Edit e : s.edits()) set.add(e.pos());
            cachedFor = s;
            cachedCells = s.cells();
            cachedSet = set;
        }
        return cachedSet;
    }

    private String describe(int i, Cell c) {
        BlockPos p = BlockPos.of(c.pos());
        String where = (i + 1) + "번째 · " + p.getX() + " " + p.getY() + " " + p.getZ();
        if (c.data() == null) return where + " · 가사 없음";
        VocalData d = c.data();
        return where + " · " + (d.melisma() && d.syllable().isEmpty() ? "~ (모음 잇기)" : d.syllable()) + (d.phon().isEmpty() ? "" : " /" + d.phon() + "/") + " · "
            + VocalState.voiceName(d.voiceId()) + " · " + BlockEditorScreen.MODE_NAMES[d.lengthMode()] + (d.lengthMode() == VocalData.FIXED ? " " + d.lengthMs() + "ms" : "");
    }

    private void click(int i) {
        SongSheet s = sheet();
        asking = "";
        if (Minecraft.getInstance().hasShiftDown() && anchor >= 0) s.select(anchor, i);
        else {
            anchor = i;
            s.select(i, i);
        }
        cursor = i;
        reopen();
    }

    /** The check client: where the middle of a cell of the page is. */
    double cellCenterX(int cell) {
        return rowX + (cell - scroll) * 44 + 21;
    }

    int scrollNow() {
        return scroll;
    }

    /** The check client: puts the focus in the cell text box; true when there is one. */
    boolean focusCellText() {
        if (cellText == null) return false;
        this.setFocused(cellText);
        cellText.setFocused(true);
        return true;
    }

    double rowCenterY() {
        return rowY + 10;
    }

    // ----- mouse: a press on a cell starts a range, dragging extends it (the row scrolls when the mouse is held past either end)

    /** The cell under (x, y) of the visible row, or -1. */
    private int cellAt(double x, double y) {
        SongSheet s = sheet();
        if (s == null || y < rowY || y > rowY + 20 || x < rowX) return -1;
        int k = (int) ((x - rowX) / 44);
        int i = scroll + k;
        return k < perPage && i < s.size() ? i : -1;
    }

    /** The cell the drag is over: clamped to the visible row, so the pointer may leave it above or below. */
    private int dragCell(double x) {
        SongSheet s = sheet();
        int k = (int) Math.floor((x - rowX) / 44);
        return Math.max(0, Math.min(s.size() - 1, scroll + Math.max(0, Math.min(perPage - 1, k))));
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        int i = event.button() == 0 ? cellAt(event.x(), event.y()) : -1;
        if (i < 0) return super.mouseClicked(event, doubleClick);
        SongSheet s = sheet();
        asking = "";
        if (event.hasShiftDown() && anchor >= 0) s.select(anchor, i);
        else {
            anchor = i;
            s.select(i, i);
        }
        cursor = i;
        dragging = true;
        dragX = event.x();
        reopen();
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (!dragging || event.button() != 0 || sheet() == null || sheet().size() == 0) return super.mouseDragged(event, dx, dy);
        dragX = event.x();
        extendTo(dragCell(dragX));
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        dragging = false;
        return super.mouseReleased(event);
    }

    private void extendTo(int i) {
        SongSheet s = sheet();
        if (anchor < 0) anchor = i;
        if (s.from() == Math.min(anchor, i) && s.to() == Math.max(anchor, i)) return;
        s.select(anchor, i);
        cursor = i;
        reopen();
    }

    // ----- keys (only while no text field has the focus)

    private boolean typing() {
        return getFocused() instanceof EditBox box && box.isFocused();
    }

    private void moveCursor(int to, boolean extend) {
        SongSheet s = sheet();
        to = Math.max(0, Math.min(s.size() - 1, to));
        if (extend && anchor >= 0) s.select(anchor, to);
        else {
            anchor = to;
            s.select(to, to);
        }
        cursor = to;
        if (to < scroll) scroll = to;
        else if (to >= scroll + perPage) scroll = to - perPage + 1;
        asking = "";
        reopen();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        SongSheet s = sheet();
        if (s == null || s.size() == 0 || typing()) return super.keyPressed(event);
        int key = event.key();
        boolean ctrl = event.hasControlDown(), shift = event.hasShiftDown();
        if (!s.hasSelection() && (key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT || key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN)) {
            moveCursor(scroll, false);
            return true;
        }
        if (key == InputConstants.KEY_LEFT) moveCursor(cursor - 1, shift);
        else if (key == InputConstants.KEY_RIGHT) moveCursor(cursor + 1, shift);
        else if (key == InputConstants.KEY_UP) moveCursor(cursor - perPage, shift);
        else if (key == InputConstants.KEY_DOWN) moveCursor(cursor + perPage, shift);
        else if (key == InputConstants.KEY_HOME) moveCursor(0, shift);
        else if (key == InputConstants.KEY_END) moveCursor(s.size() - 1, shift);
        else if (ctrl && key == InputConstants.KEY_A) {
            anchor = 0;
            cursor = s.size() - 1;
            s.select(0, s.size() - 1);
            reopen();
        } else if (key == InputConstants.KEY_DELETE) {
            if (s.hasSelection()) s.clear();
            reopen();
        } else if (ctrl && key == InputConstants.KEY_Z) {
            s.undo();
            reopen();
        } else if (ctrl && key == InputConstants.KEY_Y || ctrl && shift && key == InputConstants.KEY_Z) {
            s.redo();
            reopen();
        } else if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
            if (ctrl) {
                if (s.changes() > 0 && VocalState.canEdit) {
                    say(SheetState.apply() + "개를 서버에 보냈어요. 서버가 거절한 것은 채팅에 나와요." + farNote());
                    reopen();
                }
            } else {
                Minecraft.getInstance().gui.setScreen(new SessionSetupScreen(this, SongSession.Kind.SHEET));
            }
        } else {
            return super.keyPressed(event);
        }
        return true;
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        SongSheet s = sheet();
        if (s == null || s.size() == 0 || typing() || !s.hasSelection()) return super.charTyped(event);
        int c = event.codepoint();
        if (c == '~') {
            boolean allOn = true;
            for (int i = s.from(); i <= s.to(); i++) {
                VocalData d = s.get(i).data();
                if (d == null || !d.melisma()) allOn = false;
            }
            if (allOn && s.undoDepth() == melismaDepth && s.canUndo()) {
                s.undo(); // the letters of a 모음 잇기 cell are gone: turning it off right away is taking the step back
            } else {
                s.melisma(!allOn, VocalState.currentVoice);
                if (!allOn) melismaDepth = s.undoDepth();
                else say("지워진 글자는 되돌릴 수 없어요. 방금 한 일이 아니면 Ctrl+Z나 칸의 글자 바꾸기를 쓰세요.");
            }
        } else if (c == '[') {
            if (!s.mergeWithNext(s.from())) say("합칠 수 없어요 (두 칸 모두 글자가 있어야 해요).");
        } else if (c == ']') {
            // 늘이기: the next cell holds this cell's vowel
            if (cursor + 1 >= s.size()) return true;
            int a = anchor, cur = cursor, f = s.from(), t = s.to();
            s.select(cursor + 1, cursor + 1);
            s.melisma(true, VocalState.currentVoice);
            s.select(f, t);
            anchor = a;
            cursor = cur;
        } else {
            return super.charTyped(event);
        }
        reopen();
        return true;
    }

    private void setCellText() {
        SongSheet s = sheet();
        int i = s.from();
        String t = cellText.getValue().strip();
        VocalData old = s.get(i).data();
        if (t.isEmpty()) s.set(i, null);
        else if (old == null) s.set(i, new VocalData(t, Math.max(1, VocalState.currentVoice), mode, mode == VocalData.FIXED ? ms : 0, 0, 0, false));
        else s.set(i, new VocalData(t, old.voiceId(), old.lengthMode(), old.lengthMs(), old.bendIn(), old.bendOut(), false).withExt(old.ext()));
        if (s.get(i).data() != null && !s.get(i).data().valid()) {
            s.undo();
            say("글자는 8바이트(한글 2자)까지예요.");
        }
        reopen();
    }

    private void scrollBy(int d) {
        scroll += d;
        asking = "";
        reopen();
    }

    private void say(String t) {
        SessionController.say(Minecraft.getInstance(), t);
    }

    private void reopen() {
        rebuildWidgets();
    }

    @Override
    public void tick() {
        super.tick();
        SongSheet sh = sheet();
        if (dragging && sh != null && sh.size() > 0 && ++edgeTicks >= 3) {
            edgeTicks = 0;
            int d = dragX < rowX ? -1 : dragX > rowX + perPage * 44 ? 1 : 0;
            if (d != 0 && scroll + d >= 0 && scroll + d <= Math.max(0, sh.size() - perPage)) {
                scroll += d;
                SongSheet s2 = sh;
                if (anchor < 0) anchor = s2.from();
                s2.select(anchor, dragCell(dragX));
                cursor = dragCell(dragX);
                reopen();
            }
        }
        if ((SheetState.listening || SheetState.adding) && info != null) refreshInfo(false);
    }

    // check client: the sheet without the screen
    static SongSheet current() {
        return SheetState.sheet;
    }
}
