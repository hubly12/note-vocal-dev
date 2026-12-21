package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.client.VocalAudio;
import kr.noteblock.notevocal.core.Messages.EditOp;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceOverride;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.NoteBlock;

/** The editor of one note block's singing: syllable, voice, length, bends, melisma; 미리듣기, 저장, 지우기. */
final class BlockEditorScreen extends VScreen {
    static final String[] MODE_NAMES = {"이어서 (레가토)", "끊어서 (다음 음까지)", "고정 길이"};
    private static final int[][] PRESETS = {{80, 0}, {150, 1}, {250, 2}, {400, 3}, {800, 4}};
    private static final String[] PRESET_NAMES = {"아주 짧게", "짧게", "살짝 짧게", "보통", "길게"};

    private final long pos;
    private String syllable, originalSyllable, originalPhon;
    private int voice, mode, ms, bendIn, bendOut;
    private boolean melisma;
    private VoiceOverride ext = VoiceOverride.NONE;
    private Button extButton;
    private EditBox syllableBox;
    private Button voiceButton, modeButton, melismaButton;
    private VSlider msSlider;
    private StringWidget status;

    BlockEditorScreen(Screen parent, BlockPos at) {
        super("노래 블록 편집", parent);
        this.pos = at.asLong();
        VocalData d = VocalState.shown(pos);
        if (d == null) d = new VocalData("", VocalState.currentVoice, VocalData.LEGATO, 0, 0, 0, false);
        syllable = d.syllable();
        originalSyllable = d.syllable();
        originalPhon = d.phon();
        voice = d.voiceId() > 0 ? d.voiceId() : VocalState.currentVoice;
        mode = d.lengthMode();
        ms = d.lengthMs() > 0 ? d.lengthMs() : 400;
        bendIn = d.bendIn();
        bendOut = d.bendOut();
        melisma = d.melisma();
        ext = d.ext();
    }

    @Override
    protected void init() {
        int x0 = this.width / 2 - 150, y = Math.max(8, this.height / 2 - 127);
        BlockPos p = BlockPos.of(pos);
        centered(y, "노래 블록 (" + p.getX() + ", " + p.getY() + ", " + p.getZ() + ")");
        y += 16;
        text(x0, y + 6, 40, "글자");
        syllableBox = editBox(x0 + 34, y, 60, syllable, 8);
        syllableBox.setResponder(s -> syllable = s);
        button(x0 + 100, y, 20, "<", () -> cycleVoice(-1));
        voiceButton = button(x0 + 122, y, 130, "", () -> {
            Minecraft.getInstance().gui.setScreen(new VoiceEditorScreen(this, voice));
        });
        button(x0 + 254, y, 20, ">", () -> cycleVoice(1));
        refreshVoice();
        y += 24;
        modeButton = button(x0, y, 150, "", () -> {
            mode = (mode + 1) % 3;
            refreshMode();
        });
        melismaButton = button(x0 + 154, y, 146, "", "앞 글자의 모음을 새로 시작하지 않고 이 블록의 음으로 이어서 불러요 (아~ 를 여러 음에 걸쳐 부를 때). 글자는 필요 없어요", () -> {
            melisma = !melisma;
            refreshMelisma();
        });
        y += 24;
        msSlider = slider(x0, y, 300, "고정 길이", 30, 8000, 10, ms, v -> Math.round(v) + " ms", v -> ms = (int) Math.round(v));
        y += 24;
        for (int i = 0; i < PRESETS.length; i++) {
            int[] pr = PRESETS[i];
            button(x0 + (i % 3) * 102, y + (i / 3) * 22, 98, PRESET_NAMES[pr[1]] + " " + pr[0], () -> {
                mode = VocalData.FIXED;
                ms = pr[0];
                msSlider.set(ms);
                refreshMode();
            });
        }
        button(x0 + 204, y + 22, 98, "직접 조절", () -> {
            mode = VocalData.FIXED;
            refreshMode();
        });
        y += 48;
        slider(x0, y, 148, "들어가기", -12, 12, 0.25, bendIn / 4.0, v -> fmt(v), v -> bendIn = (int) Math.round(v * 4));
        slider(x0 + 152, y, 148, "끝나기", -12, 12, 0.25, bendOut / 4.0, v -> fmt(v), v -> bendOut = (int) Math.round(v * 4));
        y += 26;
        extButton = button(x0, y, 300, "", "이 블록만 떨림 속도·깊이, 남성/여성/어린이, 숨소리, 울림, 음량, 음높이 이동을 목소리와 다르게 정해요", () -> {
            VoiceParams base = VocalState.paramsOf(voice);
            Minecraft.getInstance().gui.setScreen(new VoiceOverrideScreen(this, ext, base, e -> {
                ext = e;
                refreshExt();
            }));
        });
        refreshExt();
        y += 24;
        status = text(x0, y, 300, "");
        y += 14;
        button(x0, y, 72, "미리듣기", "지금 설정을 이 블록의 음높이로 내 컴퓨터에서만 들어요", this::preview);
        Button save = button(x0 + 76, y, 72, "저장", this::save);
        Button clear = button(x0 + 152, y, 72, "지우기", this::clear);
        button(x0 + 228, y, 72, "닫기", this::onClose);
        if (!VocalState.canEdit) {
            save.active = false;
            clear.active = false;
            status.setMessage(Component.literal("이 서버에서는 노래 블록을 고칠 수 없어요."));
        }
        refreshMode();
        refreshMelisma();
        refreshPitch();
    }

    private float blockMidi() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            var state = mc.level.getBlockState(BlockPos.of(pos));
            if (state.hasProperty(NoteBlock.NOTE)) return 54 + state.getValue(NoteBlock.NOTE);
        }
        return 66;
    }

    /** The status line: the pitch of this block and, when 음역 자동 맞추기 moves it, the pitch it is sung at. */
    private void refreshPitch() {
        VoiceParams p = VocalState.paramsOf(voice);
        if (p == null || !status.getMessage().getString().isEmpty() && !status.getMessage().getString().startsWith("음높이")) return;
        float midi = blockMidi() + p.transpose(), folded = VocalSettings.autoFold ? kr.noteblock.notevocal.voice.PitchFolder.foldFirst(midi, p) : midi;
        String sung = "음높이 " + Math.round(midi) + (folded != midi ? " → " + Math.round(folded) + " (음역에 맞춰 옥타브 이동)" : "");
        status.setMessage(Component.literal(sung + " · " + qualityNote(midi, p)));
    }

    /** Which engine the note will use under the 음질 setting. */
    static String qualityNote(float midi, VoiceParams p) {
        if (VocalSettings.stepDown) return "컴퓨터가 느려서 가벼움으로 불러요";
        return switch (VocalSettings.quality) {
            case LIGHT -> "가벼움으로 불러요";
            case HIGH -> "고품질로 불러요";
            case AUTO -> kr.noteblock.notevocal.voice.QualityPicker.isHigh(midi, p) ? "고음이라 고품질로 불러요" : "가벼움으로 불러요";
        };
    }

    private static String fmt(double semitones) {
        return (semitones > 0 ? "+" : "") + (Math.round(semitones * 100) / 100.0) + " 반음";
    }

    private void cycleVoice(int step) {
        voice = VocalState.nextVoice(voice, step);
        VocalState.currentVoice = voice;
        refreshVoice();
        refreshPitch();
    }

    private void refreshVoice() {
        voiceButton.setMessage(Component.literal(voice == 0 ? "목소리 만들기…" : VocalState.voiceName(voice) + " (편집)"));
    }

    private void refreshMode() {
        modeButton.setMessage(Component.literal("길이: " + MODE_NAMES[mode]));
        msSlider.active = mode == VocalData.FIXED;
    }

    private void refreshExt() {
        int n = Integer.bitCount(ext.mask());
        extButton.setMessage(Component.literal(n == 0 ? "이 블록만의 목소리 세부 설정 (떨림 등): 목소리를 따라가요" : "이 블록만의 목소리 세부 설정 (떨림 등): " + n + "개 지정"));
    }

    private void refreshMelisma() {
        melismaButton.setMessage(Component.literal("앞 글자 모음 잇기 (~): " + (melisma ? "켜기" : "끄기")));
    }

    private VocalData build() {
        String s = syllable.strip();
        VocalData d = new VocalData(s, voice, mode, mode == VocalData.FIXED ? ms : 0, bendIn, bendOut, melisma);
        // the pronunciation the lyric splitter wrote belongs to the spelling it was written for
        if (s.equals(originalSyllable)) d = d.withPhon(originalPhon);
        d = d.withExt(ext);
        if (!d.valid()) {
            String why;
            if (voice <= 0) why = "목소리를 먼저 만들어 주세요.";
            else if (s.getBytes(StandardCharsets.UTF_8).length > 8) why = "글자는 8바이트(한글 2자)까지예요.";
            else why = "글자를 적거나 '앞 글자 모음 잇기'를 켜 주세요.";
            status.setMessage(Component.literal(why));
            return null;
        }
        return d;
    }

    private void preview() {
        VocalData d = build();
        VoiceParams params = VocalState.paramsOf(voice);
        if (d == null || params == null) return;
        if (!VocalAudio.available()) {
            status.setMessage(Component.literal("노래 엔진이 없어서 들을 수 없어요."));
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        float midi = 66;
        if (mc.level != null) {
            var state = mc.level.getBlockState(BlockPos.of(pos));
            if (state.hasProperty(NoteBlock.NOTE)) midi = 54 + state.getValue(NoteBlock.NOTE);
        }
        VocalAudio.previewData(ext.apply(params), d, midi);
    }

    private void save() {
        VocalData d = build();
        if (d == null) return;
        BlockPos p = BlockPos.of(pos);
        VocalNet.sendEdits(List.of(new EditOp(p.getX(), p.getY(), p.getZ(), d.normalized())));
        VocalState.pending.remove(pos);
        VocalState.currentVoice = voice;
        onClose();
    }

    private void clear() {
        BlockPos p = BlockPos.of(pos);
        VocalNet.sendEdits(List.of(new EditOp(p.getX(), p.getY(), p.getZ(), null)));
        VocalState.pending.remove(pos);
        onClose();
    }
}
