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
    private StringWidget status, reason;
    private Button apply;

    LoaderScreen(Screen parent, DevChannel channel, String verifyUrl) {
        super(Component.literal("노래 블록 개발 채널"));
        this.parent = parent;
        this.channel = channel;
        this.verifyUrl = verifyUrl;
    }

    @Override
    protected void init() {
        var font = Minecraft.getInstance().font;
        int w = 240, x = this.width / 2 - w / 2, y = Math.max(8, this.height / 2 - 70);
        addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal("노래 블록 개발 채널"), font));
        y += 18;
        status = addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal(""), font));
        y += 14;
        reason = addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal(""), font));
        y += 14;
        addRenderableWidget(new StringWidget(x, y, w, 10, Component.literal("모듈이 돌고 있지 않아서 이 간단한 화면이 열려요."), font));
        y += 22;
        addRenderableWidget(Button.builder(Component.literal("지금 확인"), b -> channel.checkNow()).bounds(x, y, w / 2 - 2, 20).build());
        apply = addRenderableWidget(Button.builder(Component.literal("적용"), b -> channel.apply()).bounds(x + w / 2 + 2, y, w / 2 - 2, 20).build());
        y += 24;
        addRenderableWidget(Button.builder(Component.literal("공개 정보 주소 복사 (검증 페이지)"), b -> Minecraft.getInstance().keyboardHandler.setClipboard(verifyUrl))
            .bounds(x, y, w, 20).build());
        y += 24;
        addRenderableWidget(Button.builder(Component.literal("닫기"), b -> onClose()).bounds(x, y, w, 20).build());
        refresh();
    }

    private void refresh() {
        status.setMessage(Component.literal(channel.statusLine()));
        String r = channel.lastReason();
        reason.setMessage(Component.literal(r.isEmpty() ? "받은 릴리스: " + channel.state().lastSeq : "이유: " + r));
        apply.active = channel.state().staged != null;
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
