package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.client.VocalAudio;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;

/** Shown once, the first time the mod is active on a server: how the notes are computed. Changeable later in the settings. */
final class FirstRunScreen extends VScreen {
    private int mb = Math.max(64, VocalSettings.cacheMb);
    private boolean chosen;

    FirstRunScreen(Screen parent) {
        super("노래 블록: 처음 설정", parent);
    }

    @Override
    protected void init() {
        int w = 300, x = this.width / 2 - w / 2, y = Math.max(6, this.height / 2 - 110);
        centered(y, "노래 블록: 처음 설정");
        y += 16;
        centered(y, "노래를 어떻게 만들지 골라 주세요. 나중에 설정에서 바꿀 수 있어요.");
        y += 22;
        button(x, y, w, "캐시 사용 (추천)", () -> choose(true));
        y += 22;
        text(x, y + 2, w, "한 번 부른 노트를 저장해 두었다가 다시 들려줘요.");
        y += 11;
        text(x, y + 2, w, "두 번째부터는 계산이 없어서 컴퓨터가 덜 힘들고,");
        y += 11;
        text(x, y + 2, w, "모음이 박자에 더 가깝게 나와요. 저장 공간을 써요.");
        y += 18;
        slider(x, y, w, "캐시 최대 용량", 64, 2048, 64, mb, v -> Math.round(v) + " MB", v -> mb = (int) Math.round(v));
        y += 11;
        text(x, y + 14, w, "오래 안 쓴 것부터 지워서 이 용량을 넘지 않아요.");
        y += 36;
        button(x, y, w, "실시간 계산", () -> choose(false));
        y += 22;
        text(x, y + 2, w, "저장하지 않고 매번 새로 계산해요. 저장 공간은 안 써요.");
        y += 11;
        text(x, y + 2, w, "대신 노래가 많을 때 컴퓨터가 더 힘들 수 있어요.");
    }

    private void choose(boolean cache) {
        chosen = true;
        VocalSettings.cacheOn = cache;
        VocalSettings.cacheMb = mb;
        VocalSettings.firstRunDone = true;
        VocalSettings.save();
        VocalAudio.applyCache();
        Minecraft.getInstance().gui.setScreen(parent);
    }

    /** Esc counts as the recommended choice, so the screen is not shown again. */
    @Override
    public void onClose() {
        if (!chosen) choose(true);
    }
}
