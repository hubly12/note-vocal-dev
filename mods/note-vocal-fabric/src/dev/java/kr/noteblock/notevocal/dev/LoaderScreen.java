package kr.noteblock.notevocal.dev;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The loader's own small screen for when no module runs (a first install, or every release refused): the K key and Mod Menu's button open it, because the
 * module's menu does not exist then. Status and the last reason, "지금 확인", "적용" when a module is staged, the verify page address, close.
 */
final class LoaderScreen extends Screen {
    private final Screen parent;
    private final DevChannel channel;
    private final String verifyUrl;
    private StringWidget status, reason, when, hint, notice, natives;
    private int noticeTicks;
    private Button apply, consent;

    LoaderScreen(Screen parent, DevChannel channel, String verifyUrl) {
        super(Component.literal("노래 블록 개발 채널"));
        this.parent = parent;
        this.channel = channel;
        this.verifyUrl = verifyUrl;
    }

    @Override
    protected void init() {
        var font = Minecraft.getInstance().font;
        int w = 240, x = this.width / 2 - w / 2, y = Math.max(8, this.height / 2 - 100);
        addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal("노래 블록 개발 채널"), font));
        y += 18;
        status = addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal(""), font));
        y += 14;
        reason = addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal(""), font));
        y += 14;
        when = addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal(""), font));
        y += 14;
        natives = addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal(""), font));
        y += 14;
        hint = addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal(""), font));
        y += 14;
        notice = addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal(""), font));
        y += 20;
        addRenderableWidget(Button.builder(Component.literal("지금 확인"), b -> {
            if (channel.consent()) {
                channel.checkNow();
                say("확인하고 있어요…");
            } else {
                say("먼저 동의가 필요해요: 동의 화면을 열어요");
                askConsent();
            }
        }).bounds(x, y, w / 2 - 2, 20).build());
        apply = addRenderableWidget(Button.builder(Component.literal("적용"), b -> {
            channel.apply();
            say("적용했어요");
        }).bounds(x + w / 2 + 2, y, w / 2 - 2, 20).build());
        y += 24;
        consent = addRenderableWidget(Button.builder(Component.literal("동의하고 시작 (먼저 안내를 읽어요)"), b -> askConsent()).bounds(x, y, w, 20).build());
        y += 24;
        addRenderableWidget(Button.builder(Component.literal("공개 정보 주소 복사 (검증 페이지)"), b -> {
            Minecraft.getInstance().keyboardHandler.setClipboard(verifyUrl);
            say("복사했어요: " + verifyUrl);
        }).bounds(x, y, w, 20).build());
        y += 24;
        addRenderableWidget(Button.builder(Component.literal("닫기"), b -> onClose()).bounds(x, y, w, 20).build());
        refresh();
    }

    private void refresh() {
        status.setMessage(Component.literal(channel.statusLine()));
        var nat = channel.nativeFacts();
        natives.setMessage(Component.literal("소리 엔진: " + (nat.sha256().isEmpty() ? "내장" : "받은 서명 엔진 " + nat.version() + " (" + nat.sha256().substring(0, 8) + ")")
            + " · 네이티브 업데이트: " + (nat.choice() == 1 ? "받음" : nat.choice() == 2 ? "안 받음" : "아직 안 물어봤어요")));
        String r = channel.lastReason(), e = channel.lastStartError();
        reason.setMessage(Component.literal(!r.isEmpty() ? "이유: " + r : !e.isEmpty() ? "시작 실패: " + e : "받은 릴리스: " + channel.state().lastSeq));
        long ago = channel.secondsSinceCheck();
        when.setMessage(Component.literal(channel.checking() ? "확인 중…" : ago < 0 ? "아직 확인하지 않았어요" : "마지막 확인: " + ago + "초 전"));
        apply.active = channel.state().staged != null;
        hint.setMessage(Component.literal(!channel.consent() ? "먼저 '동의하고 시작'을 눌러 주세요. 그 전에는 아무것도 받지 않아요."
            : channel.state().staged == null ? "적용: 받아 둔 새 모듈이 없어서 지금은 누를 수 없어요" : "적용: 대기 중인 새 모듈을 지금 시작해요."));
        if (noticeTicks > 0 && --noticeTicks == 0) notice.setMessage(Component.literal(""));
        consent.active = !channel.consent();
        consent.setMessage(Component.literal(channel.consent() ? "동의했어요" : "동의하고 시작 (먼저 안내를 읽어요)"));
    }

    /** A line under the buttons that says what the last press did (for three seconds). */
    private void say(String text) {
        notice.setMessage(Component.literal(text));
        noticeTicks = 60;
    }

    private void askConsent() {
        Minecraft.getInstance().gui.setScreen(new ConsentScreen(this, channel, Origin.pins(), DevEntry.uuid()));
    }

    @Override
    public void tick() {
        refresh();
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().gui.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
