package kr.noteblock.notevocal.dev;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import kr.noteblock.notevocal.api.ModuleHost;
import kr.noteblock.notevocal.audio.NativeLoader;
import kr.noteblock.notevocal.platform.NativeControl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The dev channel: fetches and verifies releases, keeps the last good module and the one before it, applies a new one at a safe point on the
 * client thread and rolls back when it will not start or keeps failing. All verification is {@link Release}; this class decides what to do with the
 * result and what to remember ({@link DevState}).
 */
public final class DevChannel implements ModuleHost.DevPanel {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    private static final int MAX_MANIFEST = 64 << 10, MAX_SIG = 16 << 10, MAX_PROOF = 256 << 10;

    /** Downloads one file of the channel by its plain name (the origin is fixed by the loader). */
    public interface Fetcher {
        byte[] get(String name, int maxBytes) throws IOException;

        /** The origin the files come from, for what the menu tells the player. */
        default String origin() {
            return "";
        }
    }

    /** The channel's files besides the module jar, in the order they are fetched. */
    static final List<String> CHANNEL_FILES = List.of("manifest.json", "manifest.json.sig", "manifest.proof.json");

    /** What this client is, for the manifest rules. */
    public record ClientInfo(String mc, String loader, String uuid) {
    }

    private final Path dir;
    private final Fetcher fetcher;
    private final Pins pins;
    private final Supplier<ClientInfo> info;
    private final LongSupplier clock;
    private final ModuleRunner runner;
    private final Consumer<String> toast, events;
    private final Object lock = new Object();
    private DevState state;
    private volatile String status = "";
    private volatile boolean applyRequested;
    private volatile long lastCheckMs;
    private ScheduledExecutorService poller;

    public DevChannel(Path dir, Fetcher fetcher, Pins pins, Supplier<ClientInfo> info, LongSupplier clock, ModuleRunner runner,
                      Consumer<String> toast, Consumer<String> events) {
        this.dir = dir;
        this.fetcher = fetcher;
        this.pins = pins;
        this.info = info;
        this.clock = clock;
        this.runner = runner;
        this.toast = toast;
        this.events = events;
        this.state = DevState.load(dir);
    }

    public DevState state() {
        synchronized (lock) {
            return state;
        }
    }

    // ----- start up

    /** Client thread, at game start: runs the staged module, else the current one, after checking its stored release again. */
    public void startup() {
        synchronized (lock) {
            if (!state.consent) {
                status = "동의 전";
                return;
            }
            startNativeAtLaunch();
            DevState.Slot staged = state.staged, current = state.current;
            if (staged != null && tryStart(staged, true, Map.of())) {
                state.previous = current;
                state.current = staged;
                state.staged = null;
                save();
                return;
            }
            if (staged != null) state.staged = null;
            if (current != null && tryStart(current, true, Map.of())) return;
            if (current != null) status = "저장된 모듈을 쓸 수 없어요: " + status;
            else if (status.isEmpty()) status = "받은 모듈이 아직 없어요";
            save();
        }
    }

    /** The stored native comes back at launch, checked against its hash again; if it is gone, changed or does not load the engine inside the loader stays. */
    private void startNativeAtLaunch() {
        DevState.Slot n = state.currentNative;
        if (n == null) return;
        if (n.sha256.equals(state.nativeTrial)) {
            // the last game ended inside this native's first minute without closing properly: do not load it again
            state.badNative.add(n.sha256);
            state.currentNative = null;
            state.nativeTrial = "";
            status = "전에 받은 소리 엔진이 게임을 멈추게 한 것 같아서 쓰지 않아요";
            event("native dropped: the last game ended during its trial " + n.sha256);
            save();
            return;
        }
        state.nativeTrial = n.sha256;
        trialSinceMs = clock.getAsLong();
        save();
        NativeControl control = nativeControl;
        String err = control == null ? "no native control" : state.nativesChoice != 1 ? "native updates are off" : null;
        if (err == null) {
            try {
                byte[] bytes = Files.readAllBytes(nativeFile(dir, n.sha256));
                err = Release.sha256(bytes).equals(n.sha256) ? control.swapTo(nativeFile(dir, n.sha256)) : "the stored native changed on disk";
            } catch (IOException e) {
                err = "the stored native cannot be read: " + e.getMessage();
            }
        }
        if (err != null) {
            if (state.nativesChoice == 1) state.badNative.add(n.sha256);
            state.currentNative = null;
            event("native not started: " + err);
        } else {
            event("native started " + n.version + " " + n.sha256);
        }
    }

    /** Starts {@code slot}; {@code full} re-checks the stored manifest, signature, proof and module bytes first (the manifest must not be expired). */
    private boolean tryStart(DevState.Slot slot, boolean full, Map<String, byte[]> snapshot) {
        try {
            byte[] jar = Files.readAllBytes(DevState.jar(dir, slot.sha256));
            if (!Release.sha256(jar).equals(slot.sha256)) throw new Refusal(Refusal.Stage.MODULE, "the stored module changed on disk");
            if (full) {
                Release.Files f = new Release.Files(Files.readAllBytes(DevState.release(dir, slot.seq, "manifest.json")),
                    Release.text(Files.readAllBytes(DevState.release(dir, slot.seq, "manifest.json.sig"))),
                    Files.readAllBytes(DevState.release(dir, slot.seq, "manifest.proof.json")));
                ClientInfo c = info.get();
                // the stored release was accepted once: its own seq is fine, an older revoked state is not
                Manifest m = Release.verify(f, pins, new Manifest.Client(clock.getAsLong(), slot.seq - 1, c.mc(), c.loader(), c.uuid()));
                if (state.revoked.contains(slot.seq)) throw new Refusal(Refusal.Stage.MANIFEST, "seq " + slot.seq + " was revoked");
                Release.checkModule(m, jar);
            }
            runner.start(slot, jar, snapshot);
            status = "최신";
            lastStartError = "";
            event("started " + slot.version + " seq " + slot.seq);
            return true;
        } catch (Refusal | IOException e) {
            status = e instanceof Refusal r ? Reasons.korean(r) : e.getMessage();
            lastStartError = status.length() > 90 ? status.substring(0, 90) + "…" : status;
            LOG.warn("NoteVocal dev: module {} not started: {}", slot.version, e.getMessage());
            event("not started " + slot.version + ": " + e.getMessage());
            return false;
        }
    }

    // ----- fetching and staging

    /** Sets whether the first-run consent was given (the polling starts after it). */
    public void setConsent(boolean on) {
        synchronized (lock) {
            state.consent = on;
            save();
        }
        if (on) startPolling(0);
    }

    public boolean consent() {
        synchronized (lock) {
            return state.consent;
        }
    }

    /** Polls now and then every {@code periodMs}. Needs consent. */
    public synchronized void startPolling(long periodMs) {
        if (poller != null || !consent()) return;
        long period = periodMs > 0 ? periodMs : pollPeriod;
        poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "notevocal-dev-poll");
            t.setDaemon(true);
            return t;
        });
        poller.scheduleWithFixedDelay(this::pollQuietly, 0, period, TimeUnit.MILLISECONDS);
    }

    private long pollPeriod = 600_000;
    private volatile String lastReason = "", toastedReason = "";

    /** The last refusal as the player reads it, or empty (cleared when a check succeeds). */
    public String lastReason() {
        return lastReason;
    }


    public void setPollPeriod(long ms) {
        pollPeriod = ms;
    }

    public void stopPolling() {
        ScheduledExecutorService p;
        synchronized (this) {
            p = poller;
            poller = null;
        }
        if (p != null) p.shutdownNow();
    }

    /** {@link #poll} for the scheduler: a refusal is shown, never thrown. */
    void pollQuietly() {
        try {
            poll();
        } catch (Refusal r) {
            String why = Reasons.korean(r);
            status = why;
            lastReason = why;
            LOG.warn("NoteVocal dev: release refused ({}): {}", r.stage(), r.getMessage());
            event("refused " + r.stage().name().toLowerCase(java.util.Locale.ROOT) + ": " + r.getMessage());
            // once per distinct reason: the player sees why nothing loads, and a poll every ten minutes does not nag
            if (!why.equals(toastedReason)) {
                toastedReason = why;
                toast.accept("노래 블록 개발 채널: " + why);
            }
        } catch (IOException | RuntimeException e) {
            status = "확인 실패: " + e.getMessage();
            LOG.warn("NoteVocal dev: check failed", e);
            event("check failed: " + e);
        }
    }

    /**
     * Fetches the channel, verifies the release and stages its module (to be applied at the next safe point). Returns true when something new
     * was staged. Any refusal keeps what runs now.
     */
    public boolean poll() throws Refusal, IOException {
        if (!consent()) return false;
        lastCheckMs = clock.getAsLong();
        lastReason = "";
        byte[] manifest = fetcher.get(CHANNEL_FILES.get(0), MAX_MANIFEST);
        String sha = Release.sha256(manifest);
        int lastSeq;
        synchronized (lock) {
            if (sha.equals(state.lastManifestSha) && !reprocess) {
                // "up to date" only when something runs or waits: a release that was accepted but did not start is not up to date
                if (runner.running() == null && state.staged == null) status = "받은 릴리스는 있는데 모듈이 돌고 있지 않아요" + (lastStartError.isEmpty() ? "" : " (" + lastStartError + ")");
                else if (!status.startsWith("새 버전")) status = "최신";
                return false;
            }
            lastSeq = reprocess ? state.lastSeq - 1 : state.lastSeq; // the same release read again (the native choice changed)
            reprocess = false;
        }
        byte[] sig = fetcher.get(CHANNEL_FILES.get(1), MAX_SIG), proof = fetcher.get(CHANNEL_FILES.get(2), MAX_PROOF);
        ClientInfo c = info.get();
        Manifest m = Release.verify(new Release.Files(manifest, Release.text(sig), proof), pins, new Manifest.Client(clock.getAsLong(), lastSeq, c.mc(), c.loader(), c.uuid()));
        synchronized (lock) {
            if (state.badSha.contains(m.module().sha256())) throw new Refusal(Refusal.Stage.MODULE, "this module failed before and is not tried again");
        }
        Path file = DevState.jar(dir, m.module().sha256());
        byte[] jar;
        if (Files.exists(file) && Files.size(file) == m.module().size()) {
            jar = Files.readAllBytes(file);
        } else {
            if (m.module().size() > ModuleJar.MAX_BYTES) throw new Refusal(Refusal.Stage.MODULE, "the module is larger than the loader accepts");
            jar = fetcher.get(m.module().url(), (int) m.module().size());
        }
        Release.checkModule(m, jar);
        ModuleJar module = ModuleJar.read(jar);
        module.scan();
        if (!module.version().equals(m.module().version())) throw new Refusal(Refusal.Stage.MODULE, "the module's own version " + module.version() + " differs from the manifest's");
        Files.createDirectories(file.getParent());
        if (!Files.exists(file)) Files.write(file, jar);
        Path rel = DevState.release(dir, m.seq(), "manifest.json").getParent();
        Files.createDirectories(rel);
        DevState.Slot nativeSlot = fetchNative(m);
        Files.write(rel.resolve("manifest.json"), manifest);
        Files.write(rel.resolve("manifest.json.sig"), sig);
        Files.write(rel.resolve("manifest.proof.json"), proof);
        String notice = null;
        synchronized (lock) {
            state.lastSeq = m.seq();
            state.lastManifestSha = sha;
            for (int r : m.revoked()) if (!state.revoked.contains(r)) state.revoked.add(r);
            state.last = new DevState.Slot(m.seq(), m.module().version(), m.module().sha256());
            if (nativeSlot != null) state.stagedNative = nativeSlot;
            DevState.Slot cur = state.current;
            if (cur != null && cur.sha256.equals(m.module().sha256())) {
                cur.seq = m.seq(); // the same module re-issued (a revoke of older seqs, a new expiry): nothing to switch
                state.staged = null;
                status = "최신";
            } else {
                state.staged = new DevState.Slot(m.seq(), m.module().version(), m.module().sha256());
                stagedNeedsRestart = m.module().requiresRestart();
                status = "새 버전 " + m.module().version() + " 준비됨" + (stagedNeedsRestart ? " (다시 시작해야 적용돼요)" : "");
                // Tell the player once per module when nothing will apply it by itself (an applied module toasts on its own)
                if (!m.module().sha256().equals(noticedSha) && (stagedNeedsRestart || !state.autoApply)) {
                    noticedSha = m.module().sha256();
                    notice = "새 버전 " + m.module().version() + " 준비됨 · " + (stagedNeedsRestart ? "다시 시작하면 적용돼요" : "K 메뉴에서 적용");
                }
            }
            save();
        }
        if (notice != null) toast.accept(notice);
        event("staged " + m.module().version() + " seq " + m.seq());
        return true;
    }

    // ----- the signed native engine

    private volatile NativeControl nativeControl;
    private volatile boolean nativesAsk, reprocess, revertRequested;
    /** Taking native updates looks at the channel at once (the tests turn this off to stay deterministic). */
    volatile boolean checkOnChoice = true;

    /** Lets the channel swap the native engine (null: no native updates). */
    public void setNativeControl(NativeControl control) {
        this.nativeControl = control;
    }

    static Path nativeFile(Path dir, String sha) {
        return dir.resolve("natives").resolve(sha + "." + NativeLoader.libraryExtension());
    }

    /**
     * The release carries a native for this platform and the player takes native updates: fetches it, checks size and SHA-256 against the signed manifest and stores
     * it under its hash. Returns the slot to stage, or null (no native, already in use, failed before, or not wanted: when the player has not been asked it is
     * remembered so the consent screen opens).
     */
    private DevState.Slot fetchNative(Manifest m) throws Refusal, IOException {
        if (m.natives() == null || nativeControl == null) return null;
        String key = NativeLoader.platformKey();
        Manifest.NativeFile nf = key == null ? null : m.natives().files().get(key);
        if (nf == null) return null;
        int choice;
        synchronized (lock) {
            choice = state.nativesChoice;
            if (choice == 0) nativesAsk = true;
            if (choice != 1 || state.badNative.contains(nf.sha256()) || state.currentNative != null && state.currentNative.sha256.equals(nf.sha256())) return null;
        }
        Path file = nativeFile(dir, nf.sha256());
        byte[] bytes = Files.exists(file) && Files.size(file) == nf.size() ? Files.readAllBytes(file) : fetcher.get(nf.url(), (int) nf.size());
        if (bytes.length != nf.size() || !Release.sha256(bytes).equals(nf.sha256())) throw new Refusal(Refusal.Stage.MODULE, "the native file does not match the signed manifest");
        Files.createDirectories(file.getParent());
        if (!Files.exists(file) || Files.size(file) != bytes.length) Files.write(file, bytes);
        return new DevState.Slot(m.seq(), m.natives().version(), nf.sha256());
    }

    /** True while a release with a native is waiting for the player's yes or no. */
    public boolean nativesAskPending() {
        synchronized (lock) {
            return nativesAsk && state.nativesChoice == 0;
        }
    }

    /** The answer to the native consent question; yes reads the release again to get the native, no goes back to the engine inside the loader. */
    public void setNativesChoice(int choice) {
        synchronized (lock) {
            state.nativesChoice = choice;
            nativesAsk = false;
            if (choice == 1) reprocess = true;
            else {
                state.stagedNative = null;
                if (state.currentNative != null) revertRequested = true;
            }
            save();
        }
        if (choice == 1 && consent() && checkOnChoice) checkNow();
    }

    @Override
    public void setNatives(boolean on) {
        setNativesChoice(on ? 1 : 2);
    }

    @Override
    public ModuleHost.NativeFacts nativeFacts() {
        synchronized (lock) {
            DevState.Slot n = state.currentNative;
            return new ModuleHost.NativeFacts(n == null ? "" : n.version, n == null ? "" : n.sha256, state.nativesChoice);
        }
    }

    /** Client thread: swaps the staged native in. The module is stopped first (its voices fade out and go back to the pool) and started again after the swap. */
    private void applyNative() {
        synchronized (lock) {
            DevState.Slot target = state.stagedNative;
            NativeControl control = nativeControl;
            if (target == null || control == null) return;
            state.stagedNative = null;
            Map<String, byte[]> snapshot = runner.stop();
            String err;
            state.nativeTrial = target.sha256;
            trialSinceMs = clock.getAsLong();
            save();
            try {
                byte[] bytes = Files.readAllBytes(nativeFile(dir, target.sha256));
                err = Release.sha256(bytes).equals(target.sha256) ? control.swapTo(nativeFile(dir, target.sha256)) : "the stored native changed on disk";
            } catch (IOException e) {
                err = "the stored native cannot be read: " + e.getMessage();
            }
            if (err != null) state.nativeTrial = "";
            if (err == null) {
                state.currentNative = target;
                toast.accept("노래 엔진 " + target.version + " 적용됨");
                event("native applied " + target.version + " " + target.sha256);
            } else {
                state.badNative.add(target.sha256);
                status = "새 소리 엔진을 쓸 수 없어서 전의 엔진을 써요: " + err;
                toast.accept("새 소리 엔진을 쓸 수 없어서 전의 엔진을 써요");
                event("native refused " + target.sha256 + ": " + err);
            }
            restartAfterNative(snapshot);
            if (err != null) status = "새 소리 엔진을 쓸 수 없어서 전의 엔진을 써요: " + err;
            save();
        }
    }

    /** The player declined native updates: back to the engine inside the loader. */
    private void revertNative() {
        synchronized (lock) {
            NativeControl control = nativeControl;
            if (control == null || state.currentNative == null) return;
            Map<String, byte[]> snapshot = runner.stop();
            control.useBuiltIn();
            event("native reverted to the built-in one from " + state.currentNative.sha256);
            state.currentNative = null;
            restartAfterNative(snapshot);
            save();
        }
    }

    private void restartAfterNative(Map<String, byte[]> snapshot) {
        DevState.Slot cur = state.current;
        if (cur == null || tryStart(cur, false, snapshot)) return;
        // the module does not start on the new engine: the old engine is the safer one
        NativeControl control = nativeControl;
        if (control != null && state.currentNative != null) {
            state.badNative.add(state.currentNative.sha256);
            control.useBuiltIn();
            event("native dropped, the module did not start on it: " + state.currentNative.sha256);
            state.currentNative = null;
            tryStart(cur, false, snapshot);
        }
    }

    private long trialSinceMs;

    /** The game is closing in order: the native in trial did not crash. */
    public void stopping() {
        synchronized (lock) {
            if (!state.nativeTrial.isEmpty()) {
                state.nativeTrial = "";
                save();
            }
        }
    }

    private boolean stagedNeedsRestart;
    /** The staged module the player was told about (this session). */
    private String noticedSha = "";

    // ----- applying (client thread)

    /** Called every client tick: handles failures, revocations and a staged module when it may be applied. */
    public void tick() {
        if (runner.failing()) {
            failedRunning("it threw more than " + ModuleRunner.MAX_ERRORS + " errors within a minute");
            return;
        }
        if (!state.nativeTrial.isEmpty() && trialSinceMs > 0 && clock.getAsLong() - trialSinceMs > 60_000 && runner.running() != null) {
            synchronized (lock) {
                state.nativeTrial = "";
                save();
            }
        }
        if (revertRequested) {
            revertRequested = false;
            revertNative();
        }
        if (retryRequested) {
            retryRequested = false;
            if (runner.running() == null) retryStored();
        }
        DevState.Slot staged;
        boolean want;
        synchronized (lock) {
            staged = state.staged;
            want = staged != null && !stagedNeedsRestart && (state.autoApply || applyRequested);
            if (state.current != null && state.revoked.contains(state.current.seq) && !want) {
                revokedRunning();
                return;
            }
        }
        if (want) apply();
        else {
            boolean nativeReady;
            synchronized (lock) {
                nativeReady = state.stagedNative != null && state.staged == null && state.nativesChoice == 1;
            }
            if (nativeReady) applyNative();
        }
    }

    /** Switches to the staged module. A failed start falls back to the one that was running. */
    public void apply() {
        synchronized (lock) {
            DevState.Slot target = state.staged, old = state.current;
            if (target == null) return;
            applyRequested = false;
            Map<String, byte[]> snapshot = runner.stop();
            state.staged = null;
            if (tryStart(target, false, snapshot)) {
                state.previous = old;
                state.current = target;
                prune();
                save();
                toast.accept("노래 블록 모듈 " + target.version + " 적용됨");
                event("applied " + target.version + " seq " + target.seq);
                return;
            }
            state.badSha.add(target.sha256);
            String why = status;
            if (old != null && tryStart(old, false, snapshot)) {
                status = "새 모듈이 시작되지 않아 이전 버전으로 돌아갔어요: " + why;
                toast.accept("새 모듈이 시작되지 않아 이전 버전으로 돌아갔어요");
                event("rolled back to " + old.version + " after start failure of " + target.version);
            } else {
                state.current = null;
                event("no module running after failed start of " + target.version);
            }
            save();
        }
    }

    /** The running module is failing: back to the previous one, and never this one again. */
    private void failedRunning(String why) {
        synchronized (lock) {
            DevState.Slot bad = state.current, prev = state.previous;
            Map<String, byte[]> snapshot = runner.stop();
            if (bad != null) state.badSha.add(bad.sha256);
            if (prev != null && tryStart(prev, false, snapshot)) {
                state.current = prev;
                state.previous = null;
                status = "모듈 " + (bad == null ? "" : bad.version) + " 이(가) 계속 오류를 내서 이전 버전으로 돌아갔어요";
                toast.accept(status);
                event("rolled back to " + prev.version + ": " + why);
            } else {
                state.current = null;
                status = "모듈이 계속 오류를 내서 멈췄어요";
                event("stopped failing module: " + why);
            }
            save();
        }
    }

    /** The module that runs was revoked by a newer manifest: leave it for the previous one when that one is clean, else stop. */
    private void revokedRunning() {
        DevState.Slot bad = state.current, prev = state.previous;
        Map<String, byte[]> snapshot = runner.stop();
        if (bad != null) state.badSha.add(bad.sha256);
        if (prev != null && !state.revoked.contains(prev.seq) && tryStart(prev, false, snapshot)) {
            state.current = prev;
            state.previous = null;
            status = "모듈 " + (bad == null ? "" : bad.version) + " 이(가) 회수돼서 이전 버전으로 돌아갔어요";
        } else {
            state.current = null;
            state.previous = null;
            status = "모듈이 회수돼서 멈췄어요";
        }
        toast.accept(status);
        event("revoked: " + status);
        save();
    }

    private void prune() {
        List<String> keep = new ArrayList<>();
        for (DevState.Slot s : new DevState.Slot[] {state.current, state.previous, state.staged}) if (s != null) keep.add(s.sha256);
        try (var files = Files.list(dir.resolve("modules"))) {
            for (Path p : files.toList()) {
                String n = p.getFileName().toString();
                if (n.endsWith(".jar") && !keep.contains(n.substring(0, n.length() - 4))) Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // old module jars stay until the next time
        }
    }

    private void save() {
        try {
            state.save(dir);
        } catch (IOException e) {
            LOG.warn("NoteVocal dev: state could not be saved", e);
        }
    }

    private void event(String line) {
        events.accept(line);
    }

    // ----- the panel in the module's menu

    private int factsSeq;
    private Manifest.Module factsModule;

    @Override
    public ModuleHost.DevFacts facts() {
        synchronized (lock) {
            ModuleRunner.Running r = runner.running();
            List<String> files = new ArrayList<>(CHANNEL_FILES);
            String origin = fetcher.origin();
            if (r == null) {
                return new ModuleHost.DevFacts(origin, files, pollPeriod / 1000, HttpFetcher.USER_AGENT, dir.getFileName().toString(), origin + "verify.html", "", 0, "", "", "");
            }
            if (factsModule == null || factsSeq != r.slot().seq) {
                factsModule = null;
                factsSeq = r.slot().seq;
                try {
                    factsModule = Manifest.parse(Files.readAllBytes(DevState.release(dir, r.slot().seq, "manifest.json"))).module();
                } catch (Refusal | IOException e) {
                    factsModule = null;
                }
            }
            Manifest.Source s = factsModule == null ? null : factsModule.source();
            if (factsModule != null) files.add(factsModule.url());
            return new ModuleHost.DevFacts(origin, files, pollPeriod / 1000, HttpFetcher.USER_AGENT, dir.getFileName().toString(), origin + "verify.html",
                r.slot().version, r.slot().seq, r.slot().sha256, s == null ? "" : s.repo(), s == null ? "" : s.commit());
        }
    }

    /** The running module's slot, or null. */
    public DevState.Slot runningModule() {
        ModuleRunner.Running r = runner.running();
        return r == null ? null : r.slot();
    }

    @Override
    public String statusLine() {
        synchronized (lock) {
            ModuleRunner.Running r = runner.running();
            String module = r == null ? "모듈 없음" : "모듈 " + r.slot().version + " · seq " + r.slot().seq + " · " + r.slot().sha256.substring(0, 8);
            return "개발 채널 · " + module + (status.isEmpty() ? "" : " · " + status);
        }
    }

    @Override
    public boolean autoApply() {
        synchronized (lock) {
            return state.autoApply;
        }
    }

    @Override
    public void setAutoApply(boolean on) {
        synchronized (lock) {
            state.autoApply = on;
            save();
        }
    }

    @Override
    public boolean canRollback() {
        synchronized (lock) {
            return state.previous != null;
        }
    }

    /** Switches between the running module and the previous one (a second press goes forward again). */
    @Override
    public void rollback() {
        synchronized (lock) {
            DevState.Slot prev = state.previous, cur = state.current;
            if (prev == null) return;
            Map<String, byte[]> snapshot = runner.stop();
            if (tryStart(prev, false, snapshot)) {
                state.current = prev;
                state.previous = cur;
                status = "이전 버전 " + prev.version + "(으)로 돌아갔어요";
                event("manual rollback to " + prev.version);
            } else if (cur != null && tryStart(cur, false, snapshot)) {
                status = "이전 버전이 시작되지 않아 그대로 뒀어요";
            }
            save();
        }
    }

    /** "지금 확인": checks the channel, and applies what is waiting even with 자동 적용 off. */
    @Override
    public void checkNow() {
        applyRequested = true;
        if (!consent()) {
            status = "동의 전";
            return;
        }
        if (!checking.compareAndSet(false, true)) return; // one check at a time; the screen already says "확인 중…"
        status = "확인 중…";
        synchronized (this) {
            if (manual == null) {
                manual = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "notevocal-dev-check");
                    t.setDaemon(true);
                    return t;
                });
            }
            manual.execute(() -> {
                try {
                    pollQuietly();
                    // nothing runs: the client thread also starts the stored module again (tick)
                    if (runner.running() == null) retryRequested = true;
                } finally {
                    checking.set(false);
                }
            });
        }
    }

    private final java.util.concurrent.atomic.AtomicBoolean checking = new java.util.concurrent.atomic.AtomicBoolean();
    private java.util.concurrent.ExecutorService manual;
    private volatile boolean retryRequested;
    private volatile String lastStartError = "";

    /** A check by the player is under way (the screens show "확인 중…"). */
    public boolean checking() {
        return checking.get();
    }

    /** Why the last start of a module failed, short, or empty. */
    public String lastStartError() {
        return lastStartError;
    }

    /** Seconds since the last check began, or -1 when there was none. */
    public long secondsSinceCheck() {
        return lastCheckMs == 0 ? -1 : Math.max(0, (clock.getAsLong() - lastCheckMs) / 1000);
    }

    /**
     * The player pressed 지금 확인 and nothing runs: gives every module another chance (a start can fail for a reason that is gone: the audio device, another mod),
     * checks the stored release again from the signature on and starts the staged, else the current, else the last accepted module. Client thread.
     */
    private void retryStored() {
        synchronized (lock) {
            state.badSha.clear();
            DevState.Slot slot = state.staged != null ? state.staged : state.current != null ? state.current : state.last;
            if (slot == null) {
                status = "받은 모듈이 아직 없어요";
                return;
            }
            boolean wasStaged = slot == state.staged;
            if (tryStart(slot, true, Map.of())) {
                if (wasStaged) state.previous = state.current;
                state.current = slot;
                state.staged = null;
                prune();
                save();
                toast.accept("노래 블록 모듈 " + slot.version + " 시작됨");
                event("restarted " + slot.version + " seq " + slot.seq);
                return;
            }
            status = lastStartError;
            event("retry failed " + slot.version + ": " + lastStartError);
            save();
        }
    }

    /** The game server asked us to look now (no URL, no code; at most once a minute). */
    public void hint() {
        if (clock.getAsLong() - lastCheckMs < 60_000) return;
        ScheduledExecutorService p;
        synchronized (this) {
            p = poller;
        }
        if (p != null) p.execute(this::pollQuietly);
    }

    public String status() {
        return status;
    }
}
