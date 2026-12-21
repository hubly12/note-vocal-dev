package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.core.ChordGrouper.Rule;
import kr.noteblock.notevocal.core.LyricCursor;
import kr.noteblock.notevocal.core.LyricText;
import kr.noteblock.notevocal.voice.VocalData;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Set-up of 직접 지정 and 녹음: the lyrics (typed or pasted whole from the web, up to {@link LyricText#MAX_CHARS} characters, line breaks are
 * word breaks), the preview of the notes they become, the voice and length every block gets, and for 녹음 the area and the chord rule.
 *
 * <p>The lyrics stay in this client's memory (the next opening of the screen shows them again) and are never sent anywhere: the server only
 * ever stores what each block sings, a syllable of at most 8 bytes and its pronunciation of at most 32.
 */
final class SessionSetupScreen extends VScreen {
    /** Values kept between openings. */
    static String lyrics = "";
    static boolean dropTags = true;
    static int mode = VocalData.LEGATO, ms = 400, bendIn, bendOut, radius = 24;
    static Rule rule = Rule.HIGHEST;
    static SongSession.AreaKind areaKind = SongSession.AreaKind.RADIUS;
    static net.minecraft.core.BlockPos cornerA, cornerB;

    private final SongSession.Kind kind;
    private Button voiceButton, modeButton, ruleButton, areaButton, start, tagsButton, langButton;
    private VSlider msSlider;
    private StringWidget count, status, previewTitle;
    private MultiLineEditBox box, preview;
    private List<LyricCursor.Syllable> notes = List.of();
    private boolean dirty = true, reverting;
    private String shownPreview = "";

    SessionSetupScreen(Screen parent, SongSession.Kind kind) {
        super(kind == SongSession.Kind.DIRECT ? "가사 직접 지정" : kind == SongSession.Kind.SHEET ? "시트에 가사 채우기" : "연주 녹음으로 지정", parent);
        this.kind = kind;
    }

    /** Opens the screen with these lyrics already in the box (the check client pastes this way). */
    static SessionSetupScreen withLyrics(Screen parent, SongSession.Kind kind, String text) {
        lyrics = text;
        return new SessionSetupScreen(parent, kind);
    }

    @Override
    protected void init() {
        int x0 = this.width / 2 - 208, w = 416, y = 3;
        boolean record = kind == SongSession.Kind.RECORD;
        // rows below the boxes: options, voice, length, bends, (area, chords), status line, buttons
        int rows = 22 + 22 + 22 + 22 + (record ? 44 : 0) + 12 + 22;
        int boxH = Math.max(34, Math.min(120, this.height - y - 12 - 12 - rows - 6));
        centered(y, this.title.getString() + " (붙여넣기 가능, 줄바꿈은 띄어쓰기로 읽어요)");
        y += 12;
        int half = (w - 6) / 2;
        text(x0, y + 1, half, "가사 (~ 길게 늘이기, - 끊기, = 한 음에 모으기)");
        previewTitle = text(x0 + half + 6, y + 1, half, "");
        y += 12;
        box = MultiLineEditBox.builder().setX(x0).setY(y).setPlaceholder(Component.literal("여기에 가사를 붙여넣거나 적어 주세요"))
            .build(this.font, half, boxH, Component.literal("가사"));
        box.setCharacterLimit(LyricText.MAX_CHARS);
        box.setValue(lyrics);
        box.setValueListener(v -> {
            lyrics = v;
            dirty = true;
        });
        this.addRenderableWidget(box);
        preview = MultiLineEditBox.builder().setX(x0 + half + 6).setY(y).build(this.font, half, boxH, Component.literal("미리보기"));
        preview.setCharacterLimit(MultiLineEditBox_NO_LIMIT);
        preview.setValueListener(v -> {
            // read only: whatever is typed in the preview is put back
            if (!reverting && !v.equals(shownPreview)) {
                reverting = true;
                preview.setValue(shownPreview);
                reverting = false;
            }
        });
        this.addRenderableWidget(preview);
        this.setInitialFocus(box);
        y += boxH + 2;
        tagsButton = button(x0, y, 150, "", "[Chorus] [Verse 1] (x2) ×2 와 ( ) 안의 말을 가사에서 빼요", () -> {
            dropTags = !dropTags;
            dirty = true;
            refreshOptions();
        });
        langButton = button(x0 + 154, y, 150, "", "알파벳 가사를 읽는 언어예요. 영어 가사는 사전의 발음대로 음절을 나눠요", () -> {
            VocalSettings.lyricLang = (VocalSettings.lyricLang + 1) % 3;
            VocalSettings.save();
            dirty = true;
            refreshOptions();
        });
        button(x0 + 308, y, 108, "클립보드 붙여넣기", "복사해 둔 글을 가사 칸에 통째로 넣어요 (Ctrl+V도 돼요)", this::pasteClipboard);
        y += 22;
        button(x0, y, 20, "<", () -> cycleVoice(-1));
        voiceButton = button(x0 + 22, y, w - 44, "", () -> Minecraft.getInstance().gui.setScreen(new VoiceEditorScreen(this, VocalState.currentVoice)));
        button(x0 + w - 20, y, 20, ">", () -> cycleVoice(1));
        y += 22;
        modeButton = button(x0, y, 150, "", () -> {
            mode = (mode + 1) % 3;
            refreshMode();
        });
        msSlider = slider(x0 + 154, y, w - 154, "고정 길이", 30, 8000, 10, ms, v -> Math.round(v) + " ms", v -> ms = (int) Math.round(v));
        y += 22;
        slider(x0, y, half, "들어가기", -12, 12, 0.25, bendIn / 4.0, v -> v + " 반음", v -> bendIn = (int) Math.round(v * 4));
        slider(x0 + half + 6, y, half, "끝나기", -12, 12, 0.25, bendOut / 4.0, v -> v + " 반음", v -> bendOut = (int) Math.round(v * 4));
        y += 22;
        if (record) {
            areaButton = button(x0, y, 150, "", () -> {
                areaKind = areaKind == SongSession.AreaKind.RADIUS ? SongSession.AreaKind.BOX : SongSession.AreaKind.RADIUS;
                rebuildWidgets();
            });
            if (areaKind == SongSession.AreaKind.RADIUS) {
                slider(x0 + 154, y, w - 154, "반경", 4, 48, 1, radius, v -> Math.round(v) + " 칸", v -> radius = (int) Math.round(v));
            } else {
                button(x0 + 154, y, w - 154, cornerA != null && cornerB != null ? "영역 다시 지정 (두 번 클릭)" : "영역 지정 (블록 두 번 우클릭)", () -> {
                    SessionController.pickArea(this);
                });
            }
            y += 22;
            ruleButton = button(x0, y, w, "", () -> {
                rule = Rule.values()[(rule.ordinal() + 1) % Rule.values().length];
                refreshRule();
            });
            y += 22;
        }
        count = text(x0, y + 1, w, "");
        status = text(x0, y + 1, 0, "");
        y += 12;
        start = button(x0, y, half, kind == SongSession.Kind.DIRECT ? "시작" : kind == SongSession.Kind.SHEET ? "채우기" : "녹음 시작", this::start);
        button(x0 + half + 6, y, half, "닫기", this::onClose);
        refreshVoice();
        refreshMode();
        refreshOptions();
        if (record) {
            refreshRule();
            areaButton.setMessage(Component.literal("영역: " + (areaKind == SongSession.AreaKind.RADIUS ? "내 주변 반경" : "두 번 클릭한 상자")));
        }
        dirty = true;
    }

    private static final int MultiLineEditBox_NO_LIMIT = Integer.MAX_VALUE;

    private void pasteClipboard() {
        String clip = Minecraft.getInstance().keyboardHandler.getClipboard();
        if (clip == null || clip.isBlank()) return;
        box.setValue(clip.length() > LyricText.MAX_CHARS ? clip.substring(0, LyricText.MAX_CHARS) : clip);
        this.setFocused(box);
    }

    void pasteButton() {
        pasteClipboard();
    }

    /** The lyric box, for the check client. */
    MultiLineEditBox lyricBox() {
        return box;
    }

    List<LyricCursor.Syllable> notes() {
        return notes;
    }

    String previewText() {
        return shownPreview;
    }

    @Override
    public void tick() {
        super.tick();
        if (dirty) {
            dirty = false;
            recompute();
        }
    }

    private void recompute() {
        notes = LyricSetup.split(lyrics, dropTags, VocalSettings.lyricLang);
        shownPreview = LyricSetup.preview(notes);
        reverting = true;
        preview.setValue(shownPreview);
        reverting = false;
        previewTitle.setMessage(Component.literal("미리보기: 음절 " + notes.size() + "개 · " + LyricSetup.lines(notes) + "줄 (· 로 나눈 만큼이 한 글자)"));
        refreshStart();
    }

    private void cycleVoice(int step) {
        VocalState.currentVoice = VocalState.nextVoice(VocalState.currentVoice, step);
        refreshVoice();
    }

    private void refreshOptions() {
        tagsButton.setMessage(Component.literal("[ ] ( ) 안 지우기: " + (dropTags ? "켜기" : "끄기")));
        langButton.setMessage(Component.literal("가사 언어: " + VocalSettings.LYRIC_LANG_NAMES[VocalSettings.lyricLang]));
    }

    private void refreshVoice() {
        voiceButton.setMessage(Component.literal(VocalState.currentVoice == 0 ? "목소리를 먼저 만들어 주세요 (눌러서 만들기)"
            : "목소리: " + VocalState.voiceName(VocalState.currentVoice) + " (눌러서 편집)"));
        refreshStart();
    }

    private void refreshMode() {
        modeButton.setMessage(Component.literal("길이: " + BlockEditorScreen.MODE_NAMES[mode]));
        msSlider.active = mode == VocalData.FIXED;
    }

    private void refreshRule() {
        ruleButton.setMessage(Component.literal("화음이 들리면: " + rule.label));
    }

    private void refreshStart() {
        if (start == null) return;
        boolean ok = !notes.isEmpty() && VocalState.currentVoice > 0;
        start.active = ok && VocalState.canEdit;
        String note = lyrics.length() >= LyricText.MAX_CHARS ? LyricText.MAX_CHARS + "자까지만 들어가요. " : "";
        count.setMessage(Component.literal(!VocalState.canEdit ? "이 서버에서는 노래 블록을 고칠 수 없어요."
            : VocalState.currentVoice == 0 ? "목소리가 있어야 해요."
            : notes.isEmpty() ? "가사를 적어 주세요."
            : note + "우클릭으로 " + notes.size() + "개를 차례로 넣어요. 중간에 " + VocalModule.keyHelp() + " 키를 쓸 수 있어요."));
    }

    /** Presses 시작 (the check client). */
    void begin() {
        start();
    }

    private void start() {
        VocalData template = new VocalData("", VocalState.currentVoice, mode, mode == VocalData.FIXED ? ms : 0, bendIn, bendOut, false);
        if (kind == SongSession.Kind.SHEET) {
            // the sheet takes the notes from its selection on (or its first cell); the screen goes back to the sheet
            int n = SheetState.sheet == null ? 0 : SheetState.sheet.fill(notes, template);
            SessionController.say(Minecraft.getInstance(), n + "칸에 가사를 채웠어요" + (notes.size() > n ? " (가사 " + (notes.size() - n) + "개는 칸이 모자라서 남았어요)" : "") + ".");
            Minecraft.getInstance().gui.setScreen(new SheetScreen(parent));
            return;
        }
        if (kind == SongSession.Kind.RECORD && areaKind == SongSession.AreaKind.BOX && (cornerA == null || cornerB == null)) {
            count.setMessage(Component.literal("영역을 먼저 지정해 주세요."));
            return;
        }
        SongSession s = SongSession.start(kind, notes, template);
        if (kind == SongSession.Kind.RECORD) {
            s.rule = rule;
            s.areaKind = areaKind;
            s.radius = radius;
            s.cornerA = cornerA;
            s.cornerB = cornerB;
            s.recording = true;
        }
        Minecraft.getInstance().gui.setScreen(null);
    }
}
