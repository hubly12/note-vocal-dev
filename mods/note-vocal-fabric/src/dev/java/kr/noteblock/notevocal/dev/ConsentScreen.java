package kr.noteblock.notevocal.dev;

import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** The first-run question of the dev channel: nothing is downloaded before the player agrees. */
final class ConsentScreen extends Screen {
    private final Screen parent;
    private final DevChannel channel;
    private final List<String> lines;

    ConsentScreen(Screen parent, DevChannel channel, Pins pins, String uuid) {
        super(Component.literal("노래 블록 개발 채널"));
        this.parent = parent;
        this.channel = channel;
        StringBuilder keys = new StringBuilder();
        for (Pins.Signer s : pins.signers()) {
            if (keys.length() > 0) keys.append(", ");
            keys.append(fingerprint(s.blob()));
        }
        this.lines = List.of(
            "이 모드는 '개발 채널'용이에요. 만든 사람이 보내는 새 노래 블록 코드를 게임을 끄지 않고 바로 받아서 써요.",
            "코드는 https://noteblock.kr 에서만 받아요. 만든 사람의 보안 키(YubiKey)로 서명되고, 공개 기록(감사 로그)에 남은 것만 쓰고,",
            "테스트 명단에 있는 계정(" + (uuid == null ? "?" : uuid) + ")만 받아요. 받은 코드는 다른 모드처럼 게임 안에서 돌아가요.",
            "믿는 서명 키: " + (keys.length() == 0 ? "아직 없음 (그동안은 아무것도 받지 않아요)" : keys),
            "일반 배포용 NoteVocal을 쓰려면 이 모드를 빼고 note-vocal-fabric 을 넣어 주세요.");
    }

    /** The screen this one returns to (for the tests). */
    String parentName() {
        return parent == null ? "none" : parent.getClass().getSimpleName();
    }

    static String fingerprint(byte[] blob) {
        try {
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob)).substring(0, 16) + "…";
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected void init() {
        int y = Math.max(8, this.height / 2 - 60);
        addRenderableWidget(new StringWidget(0, y, this.width, 10, Component.literal("노래 블록 개발 채널"), Minecraft.getInstance().font));
        y += 18;
        for (String line : lines) {
            addRenderableWidget(new StringWidget(this.width / 2 - Minecraft.getInstance().font.width(line) / 2, y, Minecraft.getInstance().font.width(line), 10,
                Component.literal(line), Minecraft.getInstance().font));
            y += 14;
        }
        y += 10;
        int w = 200, x = this.width / 2 - w / 2;
        Button yes = Button.builder(Component.literal("동의하고 켜기"), b -> {
            channel.setConsent(true);
            onClose();
        }).bounds(x, y, w, 20).build();
        addRenderableWidget(yes);
        addRenderableWidget(Button.builder(Component.literal("지금은 안 할래요 (다음에 다시 물어봐요)"), b -> onClose()).bounds(x, y + 24, w, 20).build());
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
