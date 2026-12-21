package kr.noteblock.notevocal.dev;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The second question of the dev channel, asked the first time a release carries a native sound engine: native code is not checked like modules and runs with
 * the game's full rights, so it needs its own yes. No is the default (Escape): modules go on running on the engine inside the loader.
 */
final class NativeConsentScreen extends Screen {
    private final Screen parent;
    private final DevChannel channel;
    private final List<String> lines = List.of(
        "이번 발행에는 새 소리 엔진(네이티브 파일)이 들어 있어요. 노래를 만드는 엔진만 따로 바꾸는 파일이에요.",
        "모듈은 게임 안에서 파일·인터넷·프로그램 실행을 막는 검사를 받고 돌지만, 네이티브는 그 검사를 받지 않아요.",
        "게임과 같은 권한으로 돌아서, 컴퓨터에서 할 수 있는 일이 모두 닿아요. 소스는 공개하지 않아요.",
        "그래도 만든 사람의 보안 키(YubiKey)로 서명되고, 파일의 크기와 SHA-256이 서명된 발행 정보에 적혀 있고, 공개 감사 기록에 남아요.",
        "받은 파일이 그 값과 다르거나 새 엔진이 시험을 통과하지 못하면 쓰지 않고 로더 안의 내장 엔진으로 돌아가요.",
        "받지 않아도 돼요. 그러면 모듈은 그대로 받고, 소리 엔진만 로더 안의 것을 써요. K 메뉴에서 언제든 바꿀 수 있어요.");

    NativeConsentScreen(Screen parent, DevChannel channel) {
        super(Component.literal("네이티브 엔진 업데이트"));
        this.parent = parent;
        this.channel = channel;
    }

    @Override
    protected void init() {
        var font = Minecraft.getInstance().font;
        int y = Math.max(8, this.height / 2 - 70);
        addRenderableWidget(new StringWidget(0, y, this.width, 10, Component.literal("네이티브 엔진 업데이트도 받을까요?"), font));
        y += 18;
        for (String line : lines) {
            addRenderableWidget(new StringWidget(this.width / 2 - font.width(line) / 2, y, font.width(line), 10, Component.literal(line), font));
            y += 13;
        }
        y += 10;
        int w = 220, x = this.width / 2 - w / 2;
        addRenderableWidget(Button.builder(Component.literal("받지 않기 (내장 엔진 사용)"), b -> {
            channel.setNativesChoice(2);
            onClose();
        }).bounds(x, y, w, 20).build());
        addRenderableWidget(Button.builder(Component.literal("네이티브 엔진 업데이트도 받기"), b -> {
            channel.setNativesChoice(1);
            onClose();
        }).bounds(x, y + 24, w, 20).build());
    }

    @Override
    public void onClose() {
        // closing without an answer is a no for now: the question comes back with the next release that carries a native
        Minecraft.getInstance().gui.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
