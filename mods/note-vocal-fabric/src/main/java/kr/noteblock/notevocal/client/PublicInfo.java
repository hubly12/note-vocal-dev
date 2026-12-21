package kr.noteblock.notevocal.client;

import java.util.ArrayList;
import java.util.List;
import kr.noteblock.notevocal.api.ModuleHost;
import kr.noteblock.notevocal.api.ModuleHost.DevFacts;
import kr.noteblock.notevocal.api.ModuleHost.DevPanel;

/**
 * The text of the "공개 정보" screen: what the dev channel connects to, what it sends, which files it writes, what a module cannot do and which module
 * runs. The facts (addresses, file names, period, hashes, source) come from the loader through {@link DevPanel#facts()}; the sentences around them
 * describe the loader's code and are checked against it by tests ({@code PublicInfoTest}).
 */
public final class PublicInfo {
    private PublicInfo() {
    }

    /** The loader's facts, or null from a loader older than 0.2.1 (it has no {@code facts()}: the call fails with a LinkageError). */
    public static DevFacts facts(DevPanel panel) {
        try {
            return panel.facts();
        } catch (LinkageError old) {
            return null;
        }
    }

    /** The pages: a title and its lines (the screen wraps long ones). */
    public record Page(String title, List<String> lines) {
    }

    /** The native engine facts, or null from a loader older than 0.3.0. */
    public static ModuleHost.NativeFacts nativeFacts(DevPanel panel) {
        try {
            return panel.nativeFacts();
        } catch (LinkageError old) {
            return null;
        }
    }

    public static List<Page> pages(DevFacts f, String statusLine) {
        return pages(f, statusLine, null);
    }

    public static List<Page> pages(DevFacts f, String statusLine, ModuleHost.NativeFacts nat) {
        List<Page> pages = new ArrayList<>();
        if (f == null) {
            pages.add(new Page("로더가 알려 주지 않아요", List.of(
                "이 개발 채널 로더는 연결 주소, 파일, 모듈 해시, 소스를 모듈에 알려 주지 않는 오래된 버전이에요. 로더 0.2.1 이상으로 바꾸면 이 화면이 전부 채워져요.",
                "지금 상태: " + statusLine)));
            return pages;
        }
        pages.add(new Page("어디에 연결하나요", List.of(
            "개발 채널 로더는 아래 주소에서만 파일을 받아요. 다른 곳으로 넘기는 응답(리다이렉트)은 따라가지 않고, https만 써요.",
            "주소: " + f.origin(),
            "받는 파일: " + String.join(", ", f.files()),
            "게임을 켜 둔 동안 " + minutes(f.pollSeconds()) + "마다, 그리고 '지금 확인'을 누를 때 확인해요. 새 릴리스가 없으면 manifest.json 하나만 받아요.",
            "새 릴리스가 있을 때만 서명, 투명성 증명, 모듈 파일을 더 받아요. 받은 파일은 서명과 SHA-256을 확인한 뒤에만 써요.",
            "이 주소 말고 로더가 따로 연결하는 곳은 없어요. (게임 자체의 연결과 접속한 서버는 별개예요.)")));
        pages.add(new Page("무엇을 보내나요", List.of(
            "받을 때 보내는 건 일반 HTTPS GET 요청이에요. 본문이 없고, 쿠키·토큰·계정 이름·UUID를 담지 않아요.",
            "직접 붙이는 헤더는 User-Agent: " + f.userAgent() + " 하나예요. 그 밖에는 Java 기본 HTTP 클라이언트가 붙이는 표준 헤더(Host 등)만 가요.",
            "테스터 명단은 manifest 안에 UUID가 아니라 솔트를 섞은 해시로만 들어 있어요(로더 0.2.2부터). 내 계정이 명단에 있는지는 내 컴퓨터에서 해시해 비교하고, UUID를 보내지 않아요.",
            "게임 서버와는 모드 전용 통로 notevocal:* 로만 이야기해요. 보내는 것: hello(프로토콜 번호, 모드 버전), query(조회할 영역 좌표), edit(고친 노트 블록의 좌표와 가사 정보: 음절, 발음, 길이 방식, 벤드, 이어 부르기), voice_edit(목소리 번호, 이름, 음색 값), voice_delete(목소리 번호).",
            "받는 것: hello, voices, sing, blocks, result, cleared. 서버가 보내 준 가사와 목소리 정보예요.")));
        pages.add(new Page("접속 기록은 누가 보나요", List.of(
            "noteblock.kr 앞단의 Cloudflare는 모든 접속의 IP 주소·시각·받은 파일을 처리해요. 우리는 Cloudflare 대시보드의 집계 통계만 볼 수 있고, 요청별 IP 목록은 받지 않아요.",
            "우리 사이트 서버는 요청별 접속 기록(액세스 로그)을 남기지 않아요. 개발 채널 파일을 받을 때 IP나 시각을 저장하지 않아요.",
            "모드와는 관계없지만, 사이트는 두 곳에서만 접속 IP를 메모리 안에서 해시로 잠깐 써요: 예전 주소(yax0.cc)에서 넘어올 때 로그인을 1분짜리 일회용 링크로 넘기는 곳(그 링크가 같은 브라우저에서만 쓰이게 IP와 브라우저 정보의 해시로 묶어요), 그리고 인증 코드 시도 횟수 제한(1분). 어디에도 저장하지 않아요.")));
        pages.add(new Page("어떤 파일을 쓰나요", List.of(
            "게임 폴더/" + f.stateFolder() + "/ : state.json(동의, 지금·이전·대기 모듈, 적용 기록), modules/ (받은 모듈 jar), releases/<번호>/ (받은 manifest, 서명, 증명).",
            "게임 폴더/.cache/note-vocal/ : 소리 엔진 라이브러리(해시 이름 폴더)와 audio/ (한 번 부른 노트의 캐시).",
            "config/notevocal.json : 설정. config/notevocal-sheets/ : 가사 시트. config/notevocal-debug-<시각>.wav/.txt : '소리 기록'을 눌렀을 때만.",
            "모듈은 config 폴더에서 notevocal로 시작하는 이름만 읽고 쓸 수 있어요. 그 밖의 파일은 못 건드려요.")));
        pages.add(new Page("모듈이 못 하는 일", List.of(
            "로더는 모듈을 불러오기 전에 모든 클래스의 바이트코드를 검사해요. 아래 중 하나라도 있으면 모듈은 시작되지 않아요.",
            "파일: java.io.File, java.nio.file, 채널을 쓸 수 없어요.",
            "네트워크: java.net, javax 전부 못 써요.",
            "프로세스 실행, 리플렉션, 클래스 로더, 네이티브 호출, 직접 스레드 만들기, 타이머와 스레드 풀 못 써요.",
            "로더 내부, Fabric, Mixin, LWJGL, 로그인 정보(authlib, User), 서버 내부, 스크린샷 클래스는 못 써요.",
            "할 수 있는 건 로더가 주는 ModuleHost(게임 이벤트, 키, 전용 통로, config의 notevocal 파일, 소리 엔진)와 화면에 쓰는 Minecraft 클래스 일부예요.",
            "예외: 소리를 만드는 네이티브 엔진(로더 안, 비공개)은 이 검사 대상이 아니에요. 로더 릴리스에 들어 있고 모듈로는 바뀌지 않아요.")));
        List<String> running = new ArrayList<>();
        if (f.version().isEmpty()) {
            running.add("지금 돌고 있는 모듈이 없어요.");
        } else {
            running.add("모듈 " + f.version() + " · 릴리스 번호(seq) " + f.seq());
            running.add("SHA-256: " + f.sha256());
            running.add(f.sourceRepo().isEmpty() ? "소스 정보 없음 (이 릴리스의 manifest에 소스 항목이 없어요)" : "소스: " + f.sourceRepo() + " 의 커밋 " + f.sourceCommit());
        }
        if (nat != null) {
            running.add("소리 엔진(네이티브): " + (nat.version().isEmpty() ? "로더 안에 든 내장 엔진" : "받은 서명 엔진 " + nat.version() + " · SHA-256 " + nat.sha256()));
            running.add("네이티브 엔진 업데이트: " + (nat.choice() == 1 ? "받아요" : nat.choice() == 2 ? "받지 않아요(내장 엔진 사용)" : "아직 안 물어봤어요")
                + ". 네이티브는 모듈처럼 검사되지 않고 게임과 같은 권한으로 돌지만, 모듈처럼 YubiKey로 서명되고 공개 감사 기록에 올라요. 소스는 공개하지 않아요.");
        }
        running.add("브라우저에서 검증하기: " + f.verifyUrl());
        running.add("위 SHA-256을 그 페이지의 값과 비교하면, 지금 돌고 있는 모듈이 서명된 공개 기록과 같은 파일인지 직접 확인할 수 있어요.");
        pages.add(new Page("지금 돌고 있는 모듈", running));
        return pages;
    }

    private static String minutes(long seconds) {
        return seconds % 60 == 0 ? (seconds / 60) + "분" : seconds + "초";
    }

    /** Wraps {@code text} to {@code maxWidth} pixels with {@code width}: at a space when there is one in the line, else anywhere (Korean). */
    static List<String> wrap(String text, int maxWidth, java.util.function.ToIntFunction<String> width) {
        List<String> out = new ArrayList<>();
        String rest = text;
        while (!rest.isEmpty()) {
            if (width.applyAsInt(rest) <= maxWidth) {
                out.add(rest);
                break;
            }
            int cut = rest.length();
            while (cut > 1 && width.applyAsInt(rest.substring(0, cut)) > maxWidth) cut--;
            int space = rest.lastIndexOf(' ', cut);
            if (space > cut / 3) cut = space;
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut).stripLeading();
        }
        return out;
    }
}
