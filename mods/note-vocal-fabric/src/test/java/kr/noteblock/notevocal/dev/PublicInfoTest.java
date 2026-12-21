package kr.noteblock.notevocal.dev;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import kr.noteblock.notevocal.api.ModuleHost;
import kr.noteblock.notevocal.client.PublicInfo;
import org.junit.jupiter.api.Test;

/** What the "공개 정보" screen says is what the loader does. */
class PublicInfoTest {
    @Test
    void aLoaderWithoutFactsGivesAnHonestNoticeInsteadOfMadeUpAddresses() {
        ModuleHost.DevPanel old = new ModuleHost.DevPanel() {
            public ModuleHost.NativeFacts nativeFacts() {
                throw new NoSuchMethodError("nativeFacts");
            }

            public void setNatives(boolean on) {
            }

            public ModuleHost.DevFacts facts() {
                throw new NoSuchMethodError("facts");
            }

            public String statusLine() {
                return "개발 채널 · 모듈 0.6.0-dev.2";
            }

            public boolean autoApply() {
                return false;
            }

            public void setAutoApply(boolean on) {
            }

            public boolean canRollback() {
                return false;
            }

            public void rollback() {
            }

            public void checkNow() {
            }
        };
        assertEquals(null, PublicInfo.facts(old));
        assertEquals(1, PublicInfo.pages(null, old.statusLine()).size());
        assertTrue(PublicInfo.pages(null, old.statusLine()).get(0).lines().get(1).contains("0.6.0-dev.2"));
    }

    @Test
    void theLoaderFactsHaveTheLoadersOwnConstants() {
        assertEquals("https://noteblock.kr/dev/notevocal/", Origin.BASE);
        assertEquals(600, Origin.pollMillis() / 1000);
        assertEquals("notevocal-dev", Origin.stateDir(java.nio.file.Path.of("game")).getFileName().toString());
    }

    @Test
    void aFetchSendsOnlyAGetWithoutBodyAndTheStatedUserAgent() throws Exception {
        Map<String, List<String>> seen = new ConcurrentHashMap<>();
        StringBuilder method = new StringBuilder();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            ex.getRequestHeaders().forEach((k, v) -> seen.put(k.toLowerCase(java.util.Locale.ROOT), v));
            method.append(ex.getRequestMethod()).append(' ').append(ex.getRequestURI());
            byte[] body = "{}".getBytes();
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            HttpFetcher f = new HttpFetcher("http://127.0.0.1:" + server.getAddress().getPort() + "/dev/", true);
            assertEquals(2, f.get("manifest.json", 100).length);
        } finally {
            server.stop(0);
        }
        assertEquals("GET /dev/manifest.json", method.toString());
        assertEquals(List.of(HttpFetcher.USER_AGENT), seen.get("user-agent"));
        // what the screen says: the User-Agent and "standard headers of the JDK client (Host ...)": nothing that identifies the player
        assertTrue(java.util.Set.of("host", "user-agent", "connection", "content-length", "upgrade", "http2-settings", "accept-encoding").containsAll(new TreeMap<>(seen).keySet()),
            "unexpected request headers: " + new TreeMap<>(seen).keySet());
    }

    @Test
    void thePagesNameTheLoaderFactsAndSayWhenThereIsNoSource() {
        ModuleHost.DevFacts f = new ModuleHost.DevFacts("https://noteblock.kr/dev/notevocal/", List.of("manifest.json"), 600, "notevocal-dev-loader", "notevocal-dev",
            "https://noteblock.kr/dev/notevocal/verify.html", "0.6.0-dev.2", 5, "ab".repeat(32), "", "");
        String all = PublicInfo.pages(f, "x").stream().flatMap(p -> p.lines().stream()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(all.contains("https://noteblock.kr/dev/notevocal/"));
        assertTrue(all.contains("10분"));
        assertTrue(all.contains("ab".repeat(32)));
        assertTrue(all.contains("소스 정보 없음"));
        assertTrue(all.contains("verify.html"));
        ModuleHost.DevFacts g = new ModuleHost.DevFacts(f.origin(), f.files(), 600, f.userAgent(), f.stateFolder(), f.verifyUrl(), "0.6.0-dev.2", 5, f.sha256(),
            "https://github.com/hubly12/note-vocal-dev", "cd".repeat(20));
        String withSource = PublicInfo.pages(g, "x").stream().flatMap(p -> p.lines().stream()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(withSource.contains("https://github.com/hubly12/note-vocal-dev") && withSource.contains("cd".repeat(20)));
    }
}
