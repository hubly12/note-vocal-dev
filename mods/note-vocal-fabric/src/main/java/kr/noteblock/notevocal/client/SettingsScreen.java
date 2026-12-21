package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.client.VocalAudio;
import kr.noteblock.notevocal.voice.Quality;
import kr.noteblock.notevocal.engine.VocalEngine;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** The mod's settings (also Mod Menu's button and {@code /보컬 설정}), in two columns: the sound on the left, how it is computed on the right. */
public final class SettingsScreen extends VScreen {
    private Button mute, voices, quality, category, labels, fold, mode, clear;
    private StringWidget cacheSize;

    public SettingsScreen(Screen parent) {
        super("노래 블록 설정", parent);
        page = 0;
    }

    /** One setting's widget: made at (x, y) with width w. */
    private interface Item {
        void add(int x, int y, int w);
    }

    private static int page;

    /** The settings, in the order they are laid out: two columns when the screen is wide, pages when it is short (GUI scale 3). */
    private List<Item> items() {
        List<Item> l = new ArrayList<>();
        l.add((x, y, w) -> mute = button(x, y, w, "", "노래하는 블록에서는 노트 블록 악기 소리를 내 컴퓨터에서 꺼요", () -> {
            VocalSettings.muteInstrument = !VocalSettings.muteInstrument;
            changed(false);
        }));
        l.add((x, y, w) -> voices = button(x, y, w, "", "동시에 부를 수 있는 목소리 수 (많을수록 CPU를 더 써요)", () -> {
            VocalSettings.voices = VocalSettings.voices % 4 + 1;
            changed(true);
        }));
        l.add((x, y, w) -> quality = button(x, y, w, "", "자동: 높은 음만 고품질로 불러요 · 가벼움은 CPU를 절반만 써요", () -> {
            Quality[] all = Quality.values();
            VocalSettings.quality = all[(VocalSettings.quality.ordinal() + 1) % all.length];
            VocalSettings.stepDown = false;
            changed(true);
        }));
        l.add((x, y, w) -> fold = button(x, y, w, "", "너무 높거나 낮은 음을 목소리가 편하게 부르는 음역으로 옥타브를 옮겨서 불러요", () -> {
            VocalSettings.autoFold = !VocalSettings.autoFold;
            VocalEngine e = VocalAudio.currentEngine();
            if (e != null) e.setAutoFold(VocalSettings.autoFold);
            changed(false);
        }));
        l.add((x, y, w) -> category = button(x, y, w, "", "마인크래프트 소리 설정의 이 항목 볼륨을 따라가요", () -> {
            VocalSettings.category = (VocalSettings.category + 1) % VocalSettings.CATEGORIES.length;
            changed(false);
        }));
        l.add((x, y, w) -> slider(x, y, w, "노래 볼륨", 0, 1, 0.01, VocalSettings.volume, v -> Math.round(v * 100) + "%", v -> {
            VocalSettings.volume = (float) v;
            VocalSettings.save();
        }));
        l.add((x, y, w) -> tip(slider(x, y, w, "소리 버퍼", 10, 120, 5, VocalSettings.bufferMs, v -> Math.round(v) + " ms", v -> {
            VocalSettings.bufferMs = (int) Math.round(v);
            VocalSettings.save();
            VocalAudio.restart();
        }), "소리 장치에 미리 쌓아 두는 소리의 길이예요. 적을수록 빠르지만 끊길 수 있어요"));
        l.add((x, y, w) -> {
            Button[] self = new Button[1];
            self[0] = button(x, y, w, "소리 장치 다시 열기", "윈도우의 기본 소리 장치를 바꿨거나 소리가 이상해졌을 때 눌러 보세요", () -> {
                self[0].setMessage(Component.literal(VocalAudio.reopenDevice() ? "소리 장치를 다시 열었어요" : "다시 열지 못했어요 (로그를 봐 주세요)"));
            });
        });
        l.add((x, y, w) -> labels = button(x, y, w, "", () -> {
            VocalSettings.labelsAlways = !VocalSettings.labelsAlways;
            changed(false);
        }));
        l.add((x, y, w) -> mode = button(x, y, w, "", "캐시: 한 번 부른 노트를 저장해 두었다가 다시 들려줘요. 실시간: 매번 새로 계산해요", () -> {
            VocalSettings.cacheOn = !VocalSettings.cacheOn;
            changed(false);
            VocalAudio.applyCache();
            refresh();
        }));
        l.add((x, y, w) -> slider(x, y, w, "캐시 최대 용량", 64, 2048, 64, VocalSettings.cacheMb, v -> Math.round(v) + " MB", v -> {
            VocalSettings.cacheMb = (int) Math.round(v);
            VocalSettings.save();
            VocalAudio.applyCache();
        }));
        l.add((x, y, w) -> cacheSize = text(x, y + 6, w, ""));
        l.add((x, y, w) -> clear = button(x, y, w, "캐시 비우기", "저장해 둔 노트를 모두 지워요. 다시 부르면 처음처럼 새로 계산하고 다시 저장해요", () -> {
            VocalAudio.clearCache();
            cacheSize.setMessage(Component.literal("캐시를 비웠어요."));
        }));
        l.add((x, y, w) -> tip(slider(x, y, w, "빠른 시작", 0, 100, 5, VocalSettings.leadSkipMs, v -> v == 0 ? "끄기" : Math.round(v) + " ms", v -> {
            VocalSettings.leadSkipMs = (int) Math.round(v);
            VocalSettings.save();
            VocalAudio.applyCache();
        }), "캐시로 들려줄 때 노트의 앞부분을 이만큼 건너뛰어서 모음이 박자에 가깝게 들려요. 0이면 건너뛰지 않아요"));
        return l;
    }

    private static <T extends net.minecraft.client.gui.components.AbstractWidget> T tip(T widget, String text) {
        widget.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(text)));
        return widget;
    }

    @Override
    protected void init() {
        VocalSettings.load();
        boolean tall = this.height >= 230;
        int top = tall ? 32 : 18;
        centered(4, "노래 블록 설정" + (VocalAudio.available() ? "" : " · 엔진을 불러오지 못했어요: " + VocalAudio.failure()));
        if (tall) centered(16, VocalAudio.available() ? "노래 엔진: 불러옴" : "");
        int columns = this.width >= 430 ? 2 : 1;
        int w = Math.min(206, (this.width - 12 - (columns - 1) * 8) / columns);
        int rows = Math.max(3, (this.height - top - 28) / 22);
        List<Item> items = items();
        int perPage = rows * columns, pages = (items.size() + perPage - 1) / perPage;
        page = Math.max(0, Math.min(pages - 1, page));
        int left = this.width / 2 - (columns * w + (columns - 1) * 8) / 2;
        for (int i = page * perPage; i < Math.min(items.size(), (page + 1) * perPage); i++) {
            int k = i - page * perPage;
            items.get(i).add(left + (k / rows) * (w + 8), top + (k % rows) * 22, w);
        }
        int by = this.height - 24;
        if (pages > 1) {
            button(this.width / 2 - 154, by, 100, "◀ 이전 쪽", () -> {
                page--;
                rebuildWidgets();
            }).active = page > 0;
            button(this.width / 2 + 54, by, 100, "다음 쪽 ▶ " + (page + 1) + "/" + pages, () -> {
                page++;
                rebuildWidgets();
            }).active = page < pages - 1;
            button(this.width / 2 - 50, by, 100, "완료", this::onClose);
        } else {
            button(this.width / 2 - 100, by, 200, "완료", this::onClose);
        }
        refresh();
    }

    private void changed(boolean restartAudio) {
        VocalSettings.save();
        if (restartAudio) VocalAudio.restart();
        refresh();
    }

    private void refresh() {
        if (mute != null) mute.setMessage(Component.literal("노래하는 블록의 악기 소리 끄기: " + (VocalSettings.muteInstrument ? "켜기" : "끄기")));
        if (voices != null) voices.setMessage(Component.literal("동시에 부르는 목소리: " + VocalSettings.voices + "개"));
        if (quality != null) quality.setMessage(Component.literal("음질: " + (VocalSettings.stepDown ? "가벼움 (잠시 낮춤)" : VocalSettings.quality.label)));
        if (fold != null) fold.setMessage(Component.literal("음역 자동 맞추기: " + (VocalSettings.autoFold ? "켜기" : "끄기")));
        if (category != null) category.setMessage(Component.literal("볼륨이 따르는 소리: " + VocalSettings.CATEGORY_NAMES[VocalSettings.category]));
        if (labels != null) labels.setMessage(Component.literal("글자 항상 보기: " + (VocalSettings.labelsAlways ? "켜기" : "끄기")));
        if (mode != null) mode.setMessage(Component.literal("연산 방식: " + (VocalSettings.cacheOn ? "캐시 사용" : "실시간 계산")));
        if (clear != null) clear.active = VocalSettings.cacheOn;
        if (cacheSize != null) cacheSize.setMessage(Component.literal(VocalSettings.cacheOn ? "지금 캐시: " + size(VocalAudio.cacheBytes()) : "캐시를 쓰지 않아요."));
    }

    static String size(long bytes) {
        return bytes < 1024 * 1024 ? Math.max(0, bytes / 1024) + " KB" : String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }
}
