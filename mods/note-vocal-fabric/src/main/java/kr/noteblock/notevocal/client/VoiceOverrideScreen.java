package kr.noteblock.notevocal.client;

import java.util.function.Consumer;
import kr.noteblock.notevocal.voice.VoiceOverride;
import kr.noteblock.notevocal.voice.VoiceParams;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.network.chat.Component;

/**
 * The voice settings of one note block, or of every vocal block in the WorldEdit selection: nine fields (the voice's timbre, vibrato, volume and
 * transposition), each either "기본" (follows the voice) or "지정" with its own value. Block mode returns the settings to the block editor; region mode
 * sends them to the server for the blocks in the player's WorldEdit selection and can take the last one back.
 */
final class VoiceOverrideScreen extends VScreen {
    private final VoiceParams base;
    private final Consumer<VoiceOverride> onDone;
    private final boolean region;
    private final Float[] value = new Float[VoiceOverride.FIELDS];
    private final Button[] toggles = new Button[VoiceOverride.FIELDS];
    private final VSlider[] sliders = new VSlider[VoiceOverride.FIELDS];
    private StringWidget status;

    /** Block mode: {@code onDone} gets the settings when 확인 is pressed. */
    VoiceOverrideScreen(net.minecraft.client.gui.screens.Screen parent, VoiceOverride current, VoiceParams base, Consumer<VoiceOverride> onDone) {
        super("노트 블록 목소리 세부 설정", parent);
        this.base = base == null ? VoiceParams.DEFAULT : base;
        this.onDone = onDone;
        this.region = false;
        for (int i = 0; i < VoiceOverride.FIELDS; i++) value[i] = current.get(i);
    }

    /** Region mode: the voice fields start on 기본 (nothing is changed unless 지정 is chosen). */
    VoiceOverrideScreen(net.minecraft.client.gui.screens.Screen parent) {
        super("선택 영역 목소리 설정", parent);
        this.base = VoiceParams.DEFAULT;
        this.onDone = null;
        this.region = true;
    }

    /** Scripted checks (CheckRun): the same effect as choosing 지정 on a field and moving its slider. */
    void checkSet(int bit, float v) {
        value[bit] = v;
        sliders[bit].set(v);
        refresh(bit);
    }

    /** Scripted checks: presses 영역에 적용, 설정 모두 지우기 or 되돌리기. */
    void checkPress(String what) {
        switch (what) {
            case "apply" -> sendRegion(false);
            case "clear" -> sendRegion(true);
            case "undo" -> VocalNet.sendRegionUndo();
            default -> { }
        }
    }

    private VoiceOverride current() {
        return VoiceOverride.of(value);
    }

    @Override
    protected void init() {
        int x0 = this.width / 2 - 170, y = Math.max(6, this.height / 2 - 100);
        centered(y, region ? "월드에딧으로 고른 영역 안의 모든 노래 블록" : "이 노트 블록만의 목소리 설정");
        y += 12;
        centered(y, region ? "'지정'으로 바꾼 항목만 적용되고 '기본'인 항목은 건드리지 않아요" : "'기본'은 목소리 설정을 따라가요. 바꾸려면 '지정'을 눌러요");
        y += 16;
        for (int i = 0; i < VoiceOverride.FIELDS; i++) {
            int col = i / 5, row = i % 5, bx = x0 + col * 174, by = y + row * 24, bit = i;
            toggles[i] = button(bx, by, 40, "", "이 항목을 이 블록 값으로 정할지, 목소리를 따라갈지 바꿔요", () -> toggle(bit));
            boolean transpose = bit == VoiceOverride.FIELDS - 1;
            double max = VoiceOverride.MAX[bit];
            double step = transpose ? 1 : max <= 2 ? 0.05 : max <= 10 ? 0.1 : 1;
            double shown = value[bit] != null ? value[bit] : VoiceOverride.of(base, bit);
            sliders[i] = slider(bx + 42, by, 128, VoiceOverride.NAMES[bit], transpose ? -max : 0, max, step, shown,
                v -> transpose ? (v > 0 ? "+" : "") + Math.round(v) + " 반음" : String.valueOf(Math.round(v * 100) / 100.0), v -> value[bit] = (float) v);
            refresh(i);
        }
        y += 5 * 24 + 4;
        status = text(x0, y, 340, region ? "월드에딧 선택(//wand)과 노트블록 도우미 권한이 필요해요." : "");
        y += 14;
        if (region) {
            Button apply = button(x0, y, 112, "영역에 적용", "고른 영역 안의 노래 블록(가사가 있는 노트블록)에 '지정'한 항목을 넣어요", () -> sendRegion(false));
            Button clear = button(x0 + 114, y, 112, "설정 모두 지우기", "고른 영역 안의 노래 블록이 가진 블록별 설정을 지우고 목소리를 따라가게 해요", () -> sendRegion(true));
            Button undo = button(x0 + 228, y, 112, "되돌리기", "방금 한 영역 설정을 한 번 되돌려요", VocalNet::sendRegionUndo);
            boolean ok = VocalState.canEdit && VocalState.protocol >= 3;
            apply.active = clear.active = undo.active = ok;
            if (!ok) status.setMessage(Component.literal(VocalState.protocol < 3 ? "이 서버는 아직 블록별 목소리 설정을 몰라요 (NoteBlockTools 2.26 이상)." : "이 서버에서는 노래 블록을 고칠 수 없어요."));
            y += 24;
            button(x0, y, 340, "닫기", this::onClose);
        } else {
            if (VocalState.protocol < 3) status.setMessage(Component.literal("이 서버는 아직 블록별 목소리 설정을 몰라요 (NoteBlockTools 2.26 이상). 저장해도 서버에 가지 않아요."));
            button(x0, y, 112, "모두 기본으로", () -> {
                java.util.Arrays.fill(value, null);
                for (int i = 0; i < VoiceOverride.FIELDS; i++) refresh(i);
            });
            button(x0 + 114, y, 112, "확인", () -> {
                onDone.accept(current());
                onClose();
            });
            button(x0 + 228, y, 112, "취소", this::onClose);
        }
    }

    private void toggle(int bit) {
        value[bit] = value[bit] == null ? Float.valueOf((float) sliders[bit].actual()) : null;
        refresh(bit);
    }

    private void refresh(int bit) {
        boolean own = value[bit] != null;
        toggles[bit].setMessage(Component.literal(own ? "지정" : "기본"));
        sliders[bit].active = own;
    }

    private void sendRegion(boolean clear) {
        VoiceOverride ext = clear ? VoiceOverride.NONE : current();
        if (!clear && ext.isEmpty()) {
            status.setMessage(Component.literal("적용할 항목이 없어요. 바꿀 항목을 '지정'으로 바꿔 주세요."));
            return;
        }
        VocalNet.sendRegionBySelection(clear, ext);
        status.setMessage(Component.literal("서버에 보냈어요. 결과는 채팅에 나와요."));
    }
}
