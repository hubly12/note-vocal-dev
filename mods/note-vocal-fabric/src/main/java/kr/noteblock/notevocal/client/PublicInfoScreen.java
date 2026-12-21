package kr.noteblock.notevocal.client;

import java.util.ArrayList;
import java.util.List;
import kr.noteblock.notevocal.api.ModuleHost.DevFacts;
import kr.noteblock.notevocal.api.ModuleHost.DevPanel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/** "공개 정보": what the dev channel connects to, sends and writes, what a module cannot do, and which module runs (see {@link PublicInfo}). */
final class PublicInfoScreen extends VScreen {
    private final DevPanel panel;
    private int page;

    PublicInfoScreen(Screen parent, DevPanel panel) {
        this(parent, panel, 0);
    }

    PublicInfoScreen(Screen parent, DevPanel panel, int page) {
        super("노래 블록: 공개 정보", parent);
        this.panel = panel;
        this.page = page;
    }

    @Override
    protected void init() {
        DevFacts facts = PublicInfo.facts(panel);
        List<PublicInfo.Page> pages = PublicInfo.pages(facts, panel.statusLine(), PublicInfo.nativeFacts(panel));
        page = Math.max(0, Math.min(pages.size() - 1, page));
        var font = Minecraft.getInstance().font;
        int w = Math.min(this.width - 20, 380), x = this.width / 2 - w / 2, y = 8;
        centered(y, "공개 정보 · " + (page + 1) + " / " + pages.size() + " · " + pages.get(page).title());
        y += 16;
        List<String> lines = new ArrayList<>();
        for (String l : pages.get(page).lines()) {
            lines.addAll(PublicInfo.wrap("· " + l, w, s -> font.width(s)));
        }
        int max = Math.max(4, (this.height - y - 34) / 10);
        for (int i = 0; i < Math.min(lines.size(), max); i++) {
            text(x, y, w, lines.get(i));
            y += 10;
        }
        int by = this.height - 26;
        button(x, by, 60, "이전", () -> {
            page--;
            rebuildWidgets();
        }).active = page > 0;
        button(x + 64, by, 60, "다음", () -> {
            page++;
            rebuildWidgets();
        }).active = page < pages.size() - 1;
        String copy = facts == null ? "" : page == pages.size() - 1 ? facts.verifyUrl() : facts.origin();
        button(x + 128, by, w - 192, page == pages.size() - 1 ? "검증 주소 복사" : "주소 복사", () -> Minecraft.getInstance().keyboardHandler.setClipboard(copy)).active = facts != null;
        button(x + w - 60, by, 60, "닫기", this::onClose);
    }
}
