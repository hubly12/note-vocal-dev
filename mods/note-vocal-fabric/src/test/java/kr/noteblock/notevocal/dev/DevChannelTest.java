package kr.noteblock.notevocal.dev;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import kr.noteblock.notevocal.api.ModuleHost;
import kr.noteblock.notevocal.platform.ScopedHost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The dev channel without a game: a fake origin, real signatures with software keys, real module jars, and the module runner with the real class loader. */
class DevChannelTest {
    static final long T0 = 1_797_000_000_000L;
    @TempDir Path dir;
    TestRelease keys;
    Map<String, byte[]> origin = new HashMap<>();
    AtomicLong now = new AtomicLong(T0 + 60_000);
    Map<String, byte[]> files = new HashMap<>();   // the "config folder" the modules write to
    List<String> toasts = new ArrayList<>(), events = new ArrayList<>();
    ScopedHost active;
    String player = TestRelease.PLAYER;
    DevChannel channel;
    ModuleRunner runner;
    List<ScopedHost> hosts = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        keys = new TestRelease();
        build();
    }

    void build() {
        ModuleHost.Storage storage = new ModuleHost.Storage() {
            @Override
            public byte[] read(String name) {
                return files.get(name);
            }

            @Override
            public void write(String name, byte[] data) {
                files.put(name, data);
            }

            @Override
            public List<String> list(String folder) {
                return List.of();
            }
        };
        runner = new ModuleRunner(getClass().getClassLoader(), (v, p) -> {
            ScopedHost h = ScopedHost.create(v, p, storage);
            hosts.add(h);
            return h;
        }, h -> active = h, loader -> { }, now::get, () -> channel);
        channel = new DevChannel(dir, (name, max) -> {
            byte[] b = origin.get(name);
            if (b == null) throw new IOException("404 " + name);
            if (b.length > max) throw new IOException("too large");
            return b;
        }, keys.pins(), () -> new DevChannel.ClientInfo("26.3", "0.1.0", player), now::get, runner, toasts::add, events::add);
    }

    /** A restart of the game: new objects over the same state folder. */
    void restart() {
        build();
        channel.startup();
    }

    TestRelease.Spec spec(int seq, String version, byte[] jar) {
        TestRelease.Spec s = new TestRelease.Spec();
        s.seq = seq;
        s.version = version;
        s.jar = jar;
        s.issuedMs = T0;
        return s;
    }

    void publish(TestRelease.Spec s) throws Exception {
        Release.Files f = keys.release(s);
        origin.put("manifest.json", f.manifest());
        origin.put("manifest.json.sig", f.signature().getBytes(StandardCharsets.UTF_8));
        origin.put("manifest.proof.json", f.proof());
        origin.put("notevocal-module-" + s.version + ".jar", s.jar);
    }

    String log() {
        byte[] b = files.get("notevocal-test.log");
        return b == null ? "" : new String(b, StandardCharsets.UTF_8);
    }

    /** Consent, fetch, apply: the first module of a fresh install. */
    void install(int seq, String version, byte[] jar) throws Exception {
        channel.setConsent(true);
        channel.stopPolling();
        publish(spec(seq, version, jar));
        assertTrue(channel.poll());
        channel.tick();
    }

    @Test
    void aManifestWithASourceAndUnknownFieldsIsAcceptedAndTheFactsShowIt() throws Exception {
        byte[] jar = TestModules.module("0.5.0-dev.1", "ok");
        TestRelease.Spec s = spec(1, "0.5.0-dev.1", jar);
        s.source = "{\"repo\":\"https://github.com/hubly12/note-vocal-dev\",\"commit\":\"" + "ab".repeat(20) + "\"}";
        s.unknownFields = true;
        channel.setConsent(true);
        channel.stopPolling();
        publish(s);
        assertTrue(channel.poll());
        channel.tick();
        ModuleHost.DevFacts f = channel.facts();
        assertEquals("0.5.0-dev.1", f.version());
        assertEquals(1, f.seq());
        assertEquals(Release.sha256(jar), f.sha256());
        assertEquals("https://github.com/hubly12/note-vocal-dev", f.sourceRepo());
        assertEquals("ab".repeat(20), f.sourceCommit());
        assertEquals(List.of("manifest.json", "manifest.json.sig", "manifest.proof.json", "notevocal-module-0.5.0-dev.1.jar"), f.files());
        assertEquals(600, f.pollSeconds());
    }

    @Test
    void aMalformedSourceIsIgnoredNotRefused() throws Exception {
        for (String bad : new String[] {"{\"repo\":\"http://example.com/x/y\",\"commit\":\"" + "ab".repeat(20) + "\"}", "{\"repo\":\"https://github.com/a/b\",\"commit\":\"abc\"}",
            "{\"repo\":5}", "\"text\"", "[]"}) {
            TestRelease.Spec s = spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
            s.source = bad;
            Manifest m = Manifest.parse(keys.release(s).manifest());
            assertNull(m.module().source(), bad);
        }
    }

    @Test
    void theFactsOfAChannelWithoutASourceAreEmptyThere() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        assertEquals("", channel.facts().sourceRepo());
        assertEquals("", channel.facts().sourceCommit());
    }

    @Test
    void nothingIsFetchedBeforeConsent() throws Exception {
        publish(spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok")));
        origin.clear();
        assertFalse(channel.poll());
        assertNull(runner.running());
    }

    @Test
    void aFirstReleaseIsVerifiedStagedAndStarted() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertEquals("start 0.5.0-dev.1 state=\n", log());
        assertEquals(1, channel.state().lastSeq);
        assertSame(active, hosts.get(0));
        assertTrue(toasts.get(0).contains("0.5.0-dev.1"));
    }

    private static void assertSame(Object a, Object b) {
        org.junit.jupiter.api.Assertions.assertSame(a, b);
    }

    @Test
    void aNewVersionReplacesTheOldOneAndTakesOverItsState() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        ClassLoader first = runner.running().loader();
        publish(spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok")));
        assertTrue(channel.poll());
        channel.tick();
        assertEquals("0.5.0-dev.2", runner.running().slot().version);
        assertNotSame(first, runner.running().loader());
        assertEquals("start 0.5.0-dev.1 state=\nstop 0.5.0-dev.1\nstart 0.5.0-dev.2 state=from 0.5.0-dev.1\n", log());
        assertSame(hosts.get(1), active);
        assertTrue(channel.canRollback());
        assertEquals("0.5.0-dev.1", channel.state().previous.version);
        // the old module's host no longer gets events
        assertEquals(0, hosts.get(0).errors());
        // its loader is closed: nothing of the old version can load any more
        assertThrows(ClassNotFoundException.class, () -> first.loadClass("kr.noteblock.notevocal.client.Extra"));
    }

    @Test
    void theSameManifestAgainIsUpToDateNotAReplay() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        assertFalse(channel.poll());
        assertEquals("최신", channel.status());
    }

    @Test
    void anOlderSeqIsRefusedAndKeepsWhatRuns() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        byte[] v2 = TestModules.module("0.5.0-dev.2", "ok");
        publish(spec(2, "0.5.0-dev.2", v2));
        channel.poll();
        channel.tick();
        // someone serves the older (validly signed) release again
        byte[] v1 = TestModules.module("0.5.0-dev.1", "ok");
        publish(spec(1, "0.5.0-dev.1", v1));
        Refusal r = assertThrows(Refusal.class, channel::poll);
        assertEquals(Refusal.Stage.MANIFEST, r.stage());
        assertTrue(r.getMessage().contains("not newer"), r.getMessage());
        assertEquals("0.5.0-dev.2", runner.running().slot().version);
        // a different manifest with the same seq is no replay of the last one either
        TestRelease.Spec same = spec(2, "0.5.0-dev.2", v2);
        same.allow = List.of(TestRelease.PLAYER, "99999999-8888-4777-8666-555555555555");
        publish(same);
        assertEquals(Refusal.Stage.MANIFEST, assertThrows(Refusal.class, channel::poll).stage());
    }

    @Test
    void theSeqSurvivesARestart() throws Exception {
        install(3, "0.5.0-dev.3", TestModules.module("0.5.0-dev.3", "ok"));
        restart();
        assertEquals("0.5.0-dev.3", runner.running().slot().version);
        publish(spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok")));
        assertEquals(Refusal.Stage.MANIFEST, assertThrows(Refusal.class, channel::poll).stage());
    }

    @Test
    void anExpiredManifestIsRefusedAndAnExpiredStoredOneIsNotStarted() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        TestRelease.Spec s = spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok"));
        s.validDays = 1;
        publish(s);
        now.set(T0 + 2 * 86_400_000L);
        Refusal r = assertThrows(Refusal.class, channel::poll);
        assertEquals(Refusal.Stage.MANIFEST, r.stage());
        assertTrue(r.getMessage().contains("expired"), r.getMessage());
        // after the first manifest's 30 days nothing from it starts without a fresh look at the channel
        now.set(T0 + 31 * 86_400_000L);
        restart();
        assertNull(runner.running());
        assertTrue(channel.status().contains("만료"), channel.status());
    }

    @Test
    void anAccountOutsideTheAllowListGetsNothing() throws Exception {
        channel.setConsent(true);
        channel.stopPolling();
        publish(spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok")));
        player = "99999999-8888-4777-8666-555555555555";
        Refusal r = assertThrows(Refusal.class, channel::poll);
        assertEquals(Refusal.Stage.MANIFEST, r.stage());
        assertTrue(r.getMessage().contains("tester list"), r.getMessage());
        assertNull(runner.running());
        assertEquals(0, channel.state().lastSeq);
    }

    @Test
    void aHashedTesterListAdmitsTheListedPlayerAndNobodyElse() throws Exception {
        channel.setConsent(true);
        channel.stopPolling();
        TestRelease.Spec s = spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        s.form = TestRelease.Allow.HASHED;
        s.allow = List.of(TestRelease.PLAYER, "99999999-8888-4777-8666-555555555555");
        publish(s);
        String manifestText = new String(keys.release(s).manifest(), StandardCharsets.UTF_8);
        assertFalse(manifestText.contains(TestRelease.PLAYER), "the manifest must not name a tester");
        assertTrue(manifestText.contains("allow_hashed") && !manifestText.contains("\"allow\""));
        player = "11111111-2222-4333-8444-555555555555".toUpperCase(java.util.Locale.ROOT);
        channel.poll();
        channel.tick();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertEquals(2, Manifest.parse(keys.release(s).manifest()).testers());
    }

    @Test
    void aHashedListThatDoesNotMatchItsStatedSaltAdmitsNobody() throws Exception {
        channel.setConsent(true);
        channel.stopPolling();
        TestRelease.Spec s = spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        s.form = TestRelease.Allow.HASHED;
        s.hashSalt = "ffeeddccbbaa99887766554433221100";
        publish(s);
        Refusal r = assertThrows(Refusal.class, channel::poll);
        assertEquals(Refusal.Stage.MANIFEST, r.stage());
        assertTrue(r.getMessage().contains("tester list"), r.getMessage());
        assertNull(runner.running());
    }

    @Test
    void aHashedListOfAnotherPlayerOrWithBadShapesIsRefused() throws Exception {
        channel.setConsent(true);
        channel.stopPolling();
        TestRelease.Spec s = spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        s.form = TestRelease.Allow.HASHED;
        s.allow = List.of("99999999-8888-4777-8666-555555555555");
        publish(s);
        assertTrue(assertThrows(Refusal.class, channel::poll).getMessage().contains("tester list"));
        for (String badSalt : new String[] {"short", "00112233445566778899AABBCCDDEEFF"}) {
            TestRelease.Spec t = spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
            t.form = TestRelease.Allow.HASHED;
            t.salt = badSalt;
            publish(t);
            Refusal r = assertThrows(Refusal.class, channel::poll);
            assertEquals(Refusal.Stage.MANIFEST, r.stage());
            assertTrue(r.getMessage().contains("allow_hashed"), r.getMessage());
        }
    }

    @Test
    void aManifestWithBothFormsOrNeitherIsRefused() throws Exception {
        channel.setConsent(true);
        channel.stopPolling();
        for (TestRelease.Allow form : new TestRelease.Allow[] {TestRelease.Allow.BOTH, TestRelease.Allow.NEITHER}) {
            TestRelease.Spec s = spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
            s.form = form;
            publish(s);
            Refusal r = assertThrows(Refusal.class, channel::poll);
            assertEquals(Refusal.Stage.MANIFEST, r.stage());
            assertTrue(r.getMessage().contains("exactly one of allow and allow_hashed"), r.getMessage());
        }
        assertNull(runner.running());
    }

    @Test
    void aRevokingManifestMovesAwayFromTheRevokedModule() throws Exception {
        byte[] v1 = TestModules.module("0.5.0-dev.1", "ok"), v2 = TestModules.module("0.5.0-dev.2", "ok");
        install(1, "0.5.0-dev.1", v1);
        publish(spec(2, "0.5.0-dev.2", v2));
        channel.poll();
        channel.tick();
        assertEquals("0.5.0-dev.2", runner.running().slot().version);
        // seq 3 points back at v1 and revokes seq 2
        TestRelease.Spec back = spec(3, "0.5.0-dev.1", v1);
        back.revoked = List.of(2);
        publish(back);
        assertTrue(channel.poll());
        channel.tick();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertTrue(channel.state().revoked.contains(2));
        // and the revoked seq is never started again, not even at startup
        restart();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
    }

    @Test
    void revokedSeqsAreRememberedWhenAnotherModuleReplacesThem() throws Exception {
        byte[] v1 = TestModules.module("0.5.0-dev.1", "ok"), v2 = TestModules.module("0.5.0-dev.2", "ok");
        install(1, "0.5.0-dev.1", v1);
        publish(spec(2, "0.5.0-dev.2", v2));
        channel.poll();
        channel.tick();
        // seq 3 revokes 2 and also 1, and carries the module of seq 2 under the new seq: nothing clean is left to run except that module itself
        TestRelease.Spec s = spec(3, "0.5.0-dev.3", TestModules.module("0.5.0-dev.3", "ok"));
        s.revoked = List.of(1, 2);
        publish(s);
        assertTrue(channel.poll());
        channel.tick();
        assertEquals("0.5.0-dev.3", runner.running().slot().version);
        assertEquals(List.of(1, 2), channel.state().revoked.stream().sorted().toList());
    }

    @Test
    void aModuleThatDoesNotStartIsRolledBackToTheOneThatRan() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        byte[] bad = TestModules.module("0.5.0-dev.2", "failStart");
        publish(spec(2, "0.5.0-dev.2", bad));
        assertTrue(channel.poll());
        channel.tick();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertEquals("start 0.5.0-dev.1 state=\nstop 0.5.0-dev.1\nstart 0.5.0-dev.1 state=from 0.5.0-dev.1\n", log());
        assertTrue(channel.state().badSha.contains(Release.sha256(bad)));
        assertTrue(channel.status().contains("이전 버전"), channel.status());
        assertTrue(events.stream().anyMatch(e -> e.startsWith("rolled back to 0.5.0-dev.1")), events.toString());
        // the same module is not tried again, and the next seq is
        TestRelease.Spec again = spec(3, "0.5.0-dev.2", bad);
        publish(again);
        assertEquals(Refusal.Stage.MODULE, assertThrows(Refusal.class, channel::poll).stage());
    }

    @Test
    void aModuleThatKeepsFailingIsRolledBackAfterThreeErrors() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        publish(spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "errors")));
        channel.poll();
        channel.tick();
        assertEquals("0.5.0-dev.2", runner.running().slot().version);
        for (int i = 0; i < 3; i++) active.tick(null);
        channel.tick();
        assertEquals("0.5.0-dev.2", runner.running().slot().version, "three errors are tolerated");
        active.tick(null);
        channel.tick();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertFalse(channel.canRollback(), "the failed module is gone, not the previous one");
        assertTrue(log().endsWith("start 0.5.0-dev.1 state=from 0.5.0-dev.2\n"), log());
    }

    @Test
    void errorsAfterTheFirstMinuteDoNotRollBack() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        publish(spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "errors")));
        channel.poll();
        channel.tick();
        now.addAndGet(61_000);
        for (int i = 0; i < 10; i++) active.tick(null);
        channel.tick();
        assertEquals("0.5.0-dev.2", runner.running().slot().version);
    }

    @Test
    void theUserCanGoBackAndForward() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        publish(spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok")));
        channel.poll();
        channel.tick();
        channel.rollback();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertTrue(channel.canRollback());
        channel.rollback();
        assertEquals("0.5.0-dev.2", runner.running().slot().version);
    }

    @Test
    void withAutoApplyOffTheModuleWaitsForTheUser() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        channel.setAutoApply(false);
        publish(spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok")));
        assertTrue(channel.poll());
        channel.tick();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertTrue(channel.status().startsWith("새 버전"), channel.status());
        channel.apply();
        assertEquals("0.5.0-dev.2", runner.running().slot().version);
    }

    private long readyToasts() {
        return toasts.stream().filter(t -> t.contains("준비됨")).count();
    }

    @Test
    void aRefusalIsToastedOncePerDistinctReasonAndReadableInKorean() throws Exception {
        channel.setConsent(true);
        channel.stopPolling();
        TestRelease.Spec s = spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        s.allow = List.of("99999999-2222-4333-8444-555555555555");
        publish(s);
        channel.pollQuietly();
        assertEquals(1, toasts.size());
        assertTrue(toasts.getFirst().contains("테스터 명단에 내 계정이 없어요"), toasts.getFirst());
        assertEquals("테스터 명단에 내 계정이 없어요", channel.lastReason());
        assertEquals("테스터 명단에 내 계정이 없어요", channel.status());
        channel.pollQuietly();
        channel.pollQuietly();
        assertEquals(1, toasts.size(), "the same reason is not toasted again");
        // another reason is: the release now needs a newer loader
        TestRelease.Spec t = spec(2, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        t.loaderMin = "9.0.0";
        publish(t);
        channel.pollQuietly();
        assertEquals(2, toasts.size());
        assertTrue(toasts.getLast().contains("로더가 오래됐어요 (필요: 9.0.0)"), toasts.getLast());
        // a check that is accepted clears the reason
        publish(spec(3, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok")));
        channel.pollQuietly();
        assertEquals("", channel.lastReason());
    }

    private void waitForCheck() throws InterruptedException {
        long end = System.nanoTime() + 5_000_000_000L;
        while (channel.checking() && System.nanoTime() < end) Thread.sleep(5);
        assertFalse(channel.checking(), "the check finished");
    }

    @Test
    void anAcceptedReleaseThatDidNotStartIsNotUpToDateAndTheManualCheckRetriesIt() throws Exception {
        files.put("notevocal-flag", new byte[] {1}); // the module cannot start now (a busy device, another mod)
        channel.setConsent(true);
        channel.stopPolling();
        publish(spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "flag")));
        assertTrue(channel.poll());
        channel.tick();
        assertNull(runner.running());
        assertEquals(1, channel.state().badSha.size());
        assertTrue(channel.lastStartError().contains("device busy"), channel.lastStartError());
        // the same manifest again used to answer "최신" with nothing running
        assertFalse(channel.poll());
        assertTrue(channel.status().contains("모듈이 돌고 있지 않아요"), channel.status());
        assertFalse(channel.status().equals("최신"));
        // the cause is gone and the player presses 지금 확인: the stored release is verified again and the module starts, bad marks cleared
        files.remove("notevocal-flag");
        channel.checkNow();
        assertEquals("확인 중…", channel.status());
        waitForCheck();
        channel.tick();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertTrue(channel.state().badSha.isEmpty());
        assertEquals("", channel.lastStartError());
        assertEquals("0.5.0-dev.1", channel.state().current.version);
    }

    @Test
    void aManualCheckWithNothingRunningAlwaysAnswersAndStillFailingShowsWhy() throws Exception {
        files.put("notevocal-flag", new byte[] {1});
        channel.setConsent(true);
        channel.stopPolling();
        // nothing published at all: the check says so (and again on the second press, not silence)
        channel.checkNow();
        waitForCheck();
        assertTrue(channel.status().contains("확인 실패"), channel.status());
        channel.checkNow();
        waitForCheck();
        assertTrue(channel.status().contains("확인 실패"), channel.status());
        // a release that cannot start: pressing again keeps the reason on the screen
        publish(spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "flag")));
        channel.checkNow();
        waitForCheck();
        channel.tick();
        channel.checkNow();
        waitForCheck();
        channel.tick();
        assertNull(runner.running());
        assertTrue(channel.status().contains("시작되지 않았어요") && channel.status().contains("device busy"), channel.status());
        assertTrue(channel.lastStartError().contains("device busy"), channel.lastStartError());
    }

    @Test
    void aStagedModuleIsAnnouncedOncePerModule() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        // applied by itself: its own toast, no "ready" notice
        publish(spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok")));
        assertTrue(channel.poll());
        channel.tick();
        assertEquals(0, readyToasts());
        channel.setAutoApply(false);
        byte[] next = TestModules.module("0.5.0-dev.3", "ok");
        publish(spec(3, "0.5.0-dev.3", next));
        assertTrue(channel.poll());
        assertEquals(1, readyToasts());
        assertTrue(toasts.getLast().contains("0.5.0-dev.3") && toasts.getLast().contains("K 메뉴"), toasts.getLast());
        // the same module re-issued (a new seq: tester list only) while it waits, and polls that find nothing new: no second notice
        publish(spec(4, "0.5.0-dev.3", next));
        assertTrue(channel.poll());
        assertFalse(channel.poll());
        channel.tick();
        assertEquals(1, readyToasts());
        // the running module re-issued: silent as well
        channel.apply();
        long before = toasts.size();
        publish(spec(5, "0.5.0-dev.3", next));
        assertTrue(channel.poll());
        assertEquals(before, toasts.size());
    }

    @Test
    void aModuleThatNeedsARestartIsAnnouncedAsSuch() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        TestRelease.Spec s = spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok"));
        s.requiresRestart = true;
        publish(s);
        assertTrue(channel.poll());
        assertEquals(1, readyToasts());
        assertTrue(toasts.getLast().contains("다시 시작하면 적용돼요"), toasts.getLast());
    }

    @Test
    void aReleaseThatNeedsARestartStartsAtTheNextLaunch() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        TestRelease.Spec s = spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok"));
        s.requiresRestart = true;
        publish(s);
        assertTrue(channel.poll());
        channel.tick();
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        restart();
        assertEquals("0.5.0-dev.2", runner.running().slot().version);
    }

    @Test
    void aModuleThatUsesForbiddenApisIsReportedAndNeverLoaded() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        byte[] evil = TestModules.jar("0.5.0-dev.2", TestModules.ENTRY, Map.of(TestModules.ENTRY, """
            package kr.noteblock.notevocal.client;
            import kr.noteblock.notevocal.api.*;
            import java.util.*;
            public final class TestModule implements NoteVocalModule {
                public void start(ModuleHost host, Map<String, byte[]> state) {
                    try { java.nio.file.Files.readAllBytes(java.nio.file.Path.of("secret")); } catch (java.io.IOException e) { }
                }
                public Map<String, byte[]> stop() { return Map.of(); }
            }
            """));
        publish(spec(2, "0.5.0-dev.2", evil));
        Refusal r = assertThrows(Refusal.class, channel::poll);
        assertEquals(Refusal.Stage.SCAN, r.stage());
        assertTrue(r.getMessage().contains("java.nio.file"), r.getMessage());
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
        assertEquals(1, channel.state().lastSeq, "a refused release is not accepted");
    }

    @Test
    void aModuleWhoseBytesDifferFromTheManifestIsRefused() throws Exception {
        channel.setConsent(true);
        channel.stopPolling();
        publish(spec(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok")));
        origin.put("notevocal-module-0.5.0-dev.1.jar", TestModules.module("0.5.0-dev.1", "errors"));
        assertEquals(Refusal.Stage.MODULE, assertThrows(Refusal.class, channel::poll).stage());
    }

    @Test
    void aStoredModuleChangedOnDiskIsNotStarted() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        Path jar = DevState.jar(dir, channel.state().current.sha256);
        Files.write(jar, TestModules.module("0.5.0-dev.1", "errors"));
        restart();
        assertNull(runner.running());
    }

    @Test
    void aBadSignatureV3IsRefusedWhileV2KeepsRunning() throws Exception {
        install(1, "0.5.0-dev.1", TestModules.module("0.5.0-dev.1", "ok"));
        TestRelease.Spec s = spec(2, "0.5.0-dev.2", TestModules.module("0.5.0-dev.2", "ok"));
        s.signWith = keys.stream; // a key that is not pinned
        publish(s);
        assertEquals(Refusal.Stage.SIGNATURE, assertThrows(Refusal.class, channel::poll).stage());
        s.signWith = null;
        s.flags = 0x04; // right key, nobody touched it
        publish(s);
        assertEquals(Refusal.Stage.SIGNATURE, assertThrows(Refusal.class, channel::poll).stage());
        assertEquals("0.5.0-dev.1", runner.running().slot().version);
    }
}
