package kr.noteblock.notevocal.dev;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns a refusal into the sentence the player reads (the loader's rules are in English in {@link Manifest}; the player's screen is Korean). */
final class Reasons {
    private static final Pattern LOADER = Pattern.compile("loader (\\S+) is older than (\\S+)");
    private static final Pattern MC = Pattern.compile("Minecraft (\\S+) is not supported");

    private Reasons() {
    }

    static String korean(Refusal r) {
        String m = r.getMessage() == null ? "" : r.getMessage();
        if (m.contains("not on the tester list")) return "테스터 명단에 내 계정이 없어요";
        Matcher l = LOADER.matcher(m);
        if (l.find()) return "로더가 오래됐어요 (필요: " + l.group(2) + ")";
        Matcher v = MC.matcher(m);
        if (v.find()) return "이 릴리스는 마인크래프트 " + v.group(1) + " 에서는 쓸 수 없어요";
        if (m.contains("needs a newer loader")) return "새 로더가 필요해요 (네이티브 엔진 형식이 새로워요)";
        if (m.contains("native file")) return "받은 네이티브 엔진이 서명된 목록과 달라서 쓰지 않았어요";
        if (m.contains("expired")) return "릴리스가 만료됐어요";
        if (m.contains("not newer")) return "새 릴리스가 아직 없어요";
        if (m.contains("revoked")) return "회수된 릴리스예요";
        if (r.stage() == Refusal.Stage.START) {
            Throwable c = r.getCause();
            return "모듈이 시작되지 않았어요 (" + (c == null ? m : c.getClass().getSimpleName() + ": " + c.getMessage()) + ")";
        }
        return "거절됨 (" + r.stage().name().toLowerCase(java.util.Locale.ROOT) + "): " + m;
    }
}
