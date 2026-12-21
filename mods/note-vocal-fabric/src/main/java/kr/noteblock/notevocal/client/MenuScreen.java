package kr.noteblock.notevocal.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** The main screen of the mod: everything starts here (key K, {@code /보컬}). */
public final class MenuScreen extends VScreen {
    /** The dev channel's panel (set by the module on start), null in the release jar. */
    static kr.noteblock.notevocal.api.ModuleHost.DevPanel devPanel;
    private StringWidget pendingText;
    private Button apply;

    public MenuScreen() {
        super("노래 블록", null);
    }

    /** The note block the crosshair is on, or null. */
    static BlockPos lookedAt() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
            && SongSession.isNoteBlock(mc, hit.getBlockPos())) return hit.getBlockPos();
        return null;
    }

    @Override
    protected void init() {
        int w = 260, x = this.width / 2 - w / 2, y = Math.max(4, this.height / 2 - 130);
        centered(y, "노래 블록");
        y += 14;
        String info = !VocalState.helloed ? "이 서버에는 노래 블록 기능이 없어요." : VocalState.canEdit
            ? "목소리 " + VocalState.voices.size() + "개 · 고칠 수 있어요" : "목소리 " + VocalState.voices.size() + "개 · 이 서버에서는 듣기만 해요";
        if (VocalState.helloed && VocalState.protocol < 2) info += " · 발음 정보 못 보냄(서버가 오래됨)";
        centered(y, info);
        y += 16;
        BlockPos looked = lookedAt();
        if (!VocalState.helloed) button(x, y, w, "서버에 다시 연결 시도 (노래 블록 기능 확인)", "서버에 인사를 다시 보내요. 서버를 옮긴 뒤에 이 서버에 기능이 있는데도 없다고 나오면 눌러 보세요", () -> {
            VocalModule.retryHello();
            rebuildWidgets();
        });
        if (!VocalState.helloed) y += 24;
        Button edit = button(x, y, w, looked == null ? "보고 있는 노트 블록 편집 (노트 블록을 보고 열어 주세요)" : "보고 있는 노트 블록 편집", () ->
            Minecraft.getInstance().gui.setScreen(new BlockEditorScreen(this, looked)));
        edit.active = looked != null && VocalState.helloed;
        y += 24;
        Button direct = button(x, y, w, "가사 직접 지정 (블록을 우클릭해서 차례로)", () ->
            Minecraft.getInstance().gui.setScreen(new SessionSetupScreen(this, SongSession.Kind.DIRECT)));
        direct.active = VocalState.helloed;
        y += 24;
        Button record = button(x, y, w, "연주 녹음으로 지정 (곡을 틀면 들린 블록에)", () ->
            Minecraft.getInstance().gui.setScreen(new SessionSetupScreen(this, SongSession.Kind.RECORD)));
        record.active = VocalState.helloed;
        y += 24;
        button(x, y, w, "가사 시트 (곡을 한 줄로 보고 고치기)", () -> Minecraft.getInstance().gui.setScreen(new SheetScreen(this)))
            .active = VocalState.helloed;
        y += 24;
        button(x, y, w, "선택 영역 목소리 설정 (월드에딧 영역의 노래 블록 한꺼번에)", "월드에딧으로 고른 영역 안의 노래 블록의 떨림 속도·깊이 같은 목소리 설정을 한 번에 바꿔요", () ->
            Minecraft.getInstance().gui.setScreen(new VoiceOverrideScreen(this))).active = VocalState.helloed;
        y += 24;
        button(x, y, 126, "소리 기록 (10초)", "문제 신고용으로 10초 동안 나온 소리를 기록해요", () -> pendingText.setMessage(Component.literal(VocalAudio.recordDebug())));
        button(x + 134, y, 126, "목소리 만들기 / 편집", () -> Minecraft.getInstance().gui.setScreen(new VoiceEditorScreen(this, VocalState.currentVoice)))
            .active = VocalState.helloed;
        y += 30;
        pendingText = text(x, y, w, "");
        y += 12;
        apply = button(x, y, 126, "", this::apply);
        button(x + 134, y, 126, "대기 모두 취소", () -> {
            VocalState.pending.clear();
            rebuildWidgets();
        }).active = !VocalState.pending.isEmpty();
        y += 24;
        SongSession s = SongSession.current();
        button(x, y, 126, s == null ? "진행 중인 작업 없음" : "진행 중인 작업 끝내기", () -> {
            SessionController.reset();
            rebuildWidgets();
        }).active = s != null || SessionController.picking();
        button(x + 134, y, 126, "설정", () -> Minecraft.getInstance().gui.setScreen(new SettingsScreen(this)));
        y += 24;
        var dev = devPanel;
        if (dev == null) {
            button(x, y, w, "닫기", this::onClose);
        } else {
            button(x, y, 126, "닫기", this::onClose);
            button(x + 134, y, 126, "공개 정보", "개발 채널이 무엇에 연결하고 무엇을 보내는지, 지금 어떤 모듈이 도는지", () ->
                Minecraft.getInstance().gui.setScreen(new PublicInfoScreen(this, dev)));
            var nat = PublicInfo.nativeFacts(dev);
            if (nat != null) {
                y += 26;
                button(x, y, w, nat.choice() == 1 ? "네이티브 엔진 업데이트: 받는 중 (누르면 끔)" : "네이티브 엔진 업데이트: " + (nat.choice() == 2 ? "받지 않음" : "아직 안 정함") + " (누르면 켬)", () -> {
                    dev.setNatives(nat.choice() != 1);
                    rebuildWidgets();
                });
            }
            y += nat != null ? 24 : 28;
            centered(y, dev.statusLine());
            y += 14;
            button(x, y, 84, dev.autoApply() ? "자동 적용: 켜짐" : "자동 적용: 꺼짐", () -> {
                dev.setAutoApply(!dev.autoApply());
                rebuildWidgets();
            });
            button(x + 88, y, 84, "이전 버전으로", () -> {
                dev.rollback();
                rebuildWidgets();
            }).active = dev.canRollback();
            button(x + 176, y, 84, "지금 확인", () -> {
                dev.checkNow();
                rebuildWidgets();
            });
        }
        refresh();
    }

    private void refresh() {
        int n = VocalState.pending.size();
        pendingText.setMessage(Component.literal(n == 0 ? "대기 중인 변경 없음" : "대기 중인 변경 " + n + "개 (하늘색 글자). 적용해야 서버에 저장돼요."));
        apply.setMessage(Component.literal(n == 0 ? "적용" : "적용 (" + n + "개)"));
        apply.active = n > 0 && VocalState.canEdit;
    }

    static String farNote() {
        return VocalNet.lastLeftFar == 0 ? "" : " 너무 멀리 있는 블록 " + VocalNet.lastLeftFar + "개는 보내지 않고 대기에 남겼어요. 그 근처로 가서 다시 적용하세요.";
    }

    private void apply() {
        int n = VocalNet.applyPending();
        SessionController.say(Minecraft.getInstance(), n + "개를 서버에 보냈어요." + farNote());
        rebuildWidgets();
    }
}
