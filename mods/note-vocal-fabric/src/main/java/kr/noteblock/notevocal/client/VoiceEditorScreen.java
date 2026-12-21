package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.client.VocalAudio;
import kr.noteblock.notevocal.core.VoiceInfo;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Creates and edits voices: a list on the left, the CHIMERA-style sliders on the right, 미리듣기 with the local engine. */
final class VoiceEditorScreen extends VScreen {
    private static final int ROWS = 7;
    private int id;
    private String name = "새 목소리";
    private float male, female = 1, child, vibratoCents = 25, vibratoHz = 5, breathy = 0.1f, ring, volume = 1;
    private int transpose;
    private int page, seenVersion = -1;
    private String previewText = "";
    private boolean selectNewest;
    private StringWidget status;
    private Button save, delete;

    VoiceEditorScreen(Screen parent, int selectId) {
        super("목소리 편집", parent);
        if (selectId > 0) load(selectId);
    }

    private void load(int voiceId) {
        VoiceInfo v = VocalState.voices.get(voiceId);
        if (v == null) return;
        id = v.id();
        name = v.name();
        VoiceParams p = v.params();
        male = p.male();
        female = p.female();
        child = p.child();
        vibratoCents = p.vibratoCents();
        vibratoHz = p.vibratoHz();
        breathy = p.breathy();
        ring = p.ring();
        volume = p.volume();
        transpose = p.transpose();
    }

    private VoiceParams params() {
        return new VoiceParams(male, female, child, vibratoCents, vibratoHz, breathy, ring, volume, transpose).clamped();
    }

    private boolean mine() {
        Minecraft mc = Minecraft.getInstance();
        VoiceInfo v = VocalState.voices.get(id);
        return id == 0 || (v != null && mc.player != null && VocalState.mine(v, mc.player.getUUID()));
    }

    @Override
    protected void init() {
        seenVersion = VocalState.voiceVersion;
        int x0 = this.width / 2 - 205, y0 = Math.max(4, this.height / 2 - 116);
        centered(y0, "목소리 편집");
        int y = y0 + 16;
        text(x0, y, 110, "목소리 (" + VocalState.voices.size() + "/" + VocalState.maxVoices + ")");
        y += 12;
        List<VoiceInfo> list = VocalState.voiceList();
        int pages = Math.max(1, (list.size() + ROWS - 1) / ROWS);
        page = Math.max(0, Math.min(page, pages - 1));
        for (int i = 0; i < ROWS; i++) {
            int index = page * ROWS + i;
            if (index >= list.size()) break;
            VoiceInfo v = list.get(index);
            Button b = button(x0, y + i * 22, 110, (v.id() == id ? "> " : "") + v.name(), () -> {
                load(v.id());
                VocalState.currentVoice = v.id();
                rebuildWidgets();
            });
            b.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                Minecraft.getInstance().player != null && VocalState.mine(v, Minecraft.getInstance().player.getUUID()) ? "내 목소리" : "다른 사람의 목소리 (쓰기만 할 수 있어요)")));
        }
        y += ROWS * 22;
        button(x0, y, 54, "이전", () -> {
            page--;
            rebuildWidgets();
        }).active = page > 0;
        button(x0 + 56, y, 54, "다음", () -> {
            page++;
            rebuildWidgets();
        }).active = page < pages - 1;
        // editor column
        int x1 = x0 + 118, w = 140;
        y = y0 + 16;
        text(x1, y + 6, 40, "이름");
        EditBox nameBox = editBox(x1 + 32, y, 2 * w + 4 - 32, name, 24);
        nameBox.setResponder(s -> name = s);
        y += 24;
        slider(x1, y, w, "남성", 0, 1, 0.01, male, v -> pct(v), v -> male = (float) v);
        slider(x1 + w + 4, y, w, "여성", 0, 1, 0.01, female, v -> pct(v), v -> female = (float) v);
        y += 22;
        slider(x1, y, w, "아이", 0, 1, 0.01, child, v -> pct(v), v -> child = (float) v);
        slider(x1 + w + 4, y, w, "크기", 0, 2, 0.01, volume, v -> pct(v / 2), v -> volume = (float) v);
        y += 22;
        slider(x1, y, w, "떨림 깊이", 0, 100, 1, vibratoCents, v -> Math.round(v) + " 센트", v -> vibratoCents = (float) v);
        slider(x1 + w + 4, y, w, "떨림 속도", 0, 10, 0.1, vibratoHz, v -> (Math.round(v * 10) / 10.0) + " Hz", v -> vibratoHz = (float) v);
        y += 22;
        slider(x1, y, w, "숨소리", 0, 1, 0.01, breathy, v -> pct(v), v -> breathy = (float) v);
        slider(x1 + w + 4, y, w, "울림", 0, 1, 0.01, ring, v -> pct(v), v -> ring = (float) v);
        y += 22;
        slider(x1, y, 2 * w + 4, "높낮이 옮기기", -24, 24, 1, transpose, v -> (v > 0 ? "+" : "") + Math.round(v) + " 반음", v -> transpose = (int) Math.round(v));
        y += 26;
        text(x1, y + 6, 70, "미리듣기");
        EditBox preview = editBox(x1 + 56, y, 2 * w + 4 - 56, previewText, 8);
        preview.setResponder(s -> previewText = s);
        preview.setHint(Component.literal("비우면 '" + VocalAudio.PHRASE + "'"));
        y += 24;
        button(x1, y, 68, "미리듣기", this::preview);
        save = button(x1 + 72, y, 66, "저장", this::save);
        button(x1 + 140, y, 70, "새로 만들기", "지금 값을 복사한 새 목소리를 만들어요", () -> {
            id = 0;
            name = name + " 2";
            rebuildWidgets();
        });
        delete = button(x1 + 214, y, 70, "삭제", this::delete);
        y += 24;
        status = text(x1, y, 2 * w + 4, "");
        button(x1 + 214, y + 12, 70, "닫기", this::onClose);
        refreshButtons();
    }

    private static String pct(double v) {
        return Math.round(v * 100) + "%";
    }

    private void refreshButtons() {
        boolean can = VocalState.canEdit && mine();
        save.active = can && (id != 0 || VocalState.voices.size() < VocalState.maxVoices);
        delete.active = can && id != 0;
        String note = !VocalState.canEdit ? "이 서버에서는 목소리를 만들 수 없어요."
            : id == 0 && VocalState.voices.size() >= VocalState.maxVoices ? "목소리는 " + VocalState.maxVoices + "개까지 가질 수 있어요."
            : !mine() ? "다른 사람의 목소리는 고칠 수 없어요. '새로 만들기'로 복사해서 써 보세요." : "";
        status.setMessage(Component.literal(note));
    }

    private void preview() {
        if (!VocalAudio.available()) {
            status.setMessage(Component.literal("노래 엔진이 없어서 들을 수 없어요."));
            return;
        }
        VocalAudio.preview(params(), previewText.strip());
    }

    private void save() {
        if (name.isBlank()) {
            status.setMessage(Component.literal("이름을 적어 주세요."));
            return;
        }
        selectNewest = id == 0;
        VocalNet.saveVoice(id, name.strip(), params());
        status.setMessage(Component.literal("보냈어요."));
    }

    private void delete() {
        if (id == 0) return;
        VocalNet.deleteVoice(id);
        id = 0;
        name = "새 목소리";
        rebuildWidgets();
    }

    @Override
    public void tick() {
        if (seenVersion != VocalState.voiceVersion) {
            if (selectNewest) {
                Minecraft mc = Minecraft.getInstance();
                for (VoiceInfo v : VocalState.voices.values())
                    if (v.name().equals(name.strip()) && mc.player != null && VocalState.mine(v, mc.player.getUUID())) {
                        load(v.id());
                        VocalState.currentVoice = v.id();
                    }
                selectNewest = false;
            }
            rebuildWidgets();
        }
    }
}
