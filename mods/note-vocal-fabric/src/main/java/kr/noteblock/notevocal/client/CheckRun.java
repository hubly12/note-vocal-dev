package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.client.VocalAudio;
import kr.noteblock.notevocal.engine.VocalEngine;
import kr.noteblock.notevocal.core.ChordGrouper.Hit;
import kr.noteblock.notevocal.core.ChordGrouper.Rule;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.core.VoiceInfo;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;

/**
 * The development check (runVocalCheck, not in the release jar). {@code -Pvcheck=screens} opens every screen over the title
 * screen with made-up voices and screenshots it. {@code -Pvcheck=script} reads commands from {@code <out>/cmd.txt} (one per
 * line, appended by tools/e2e.py while the client is joined to a test server) and answers in {@code <out>/log.txt}:
 *
 * <pre>
 * wait-hello | voice NAME | direct x,y,z;x,y,z|LYRICS | record LYRICS|RULE|RADIUS | record-wait | apply | wait-result
 * shot NAME | screen menu|voices|settings|block X Y Z | latency | cmd SERVER-COMMAND | sleep MS | quit
 * </pre>
 *
 * Every finished command appends {@code done <n> <command>}.
 */
public final class CheckRun {
    private static final File OUT = new File(System.getProperty("notevocal.check.out", "run/check-out"));
    private static Path log, cmd;
    private static int consumed, waitTicks, shotWait;
    private static String waiting;
    private static final List<Double> latencies = new ArrayList<>();
    private static boolean latencyHooked;
    private static final List<String> qualities = new ArrayList<>();
    private static int screenStep;
    private static boolean titleSeen;

    private CheckRun() {
    }

    public static void init() throws IOException {
        String mode = System.getProperty("notevocal.check", "");
        if (mode.isBlank() || mode.equals("off")) return;
        Files.createDirectories(OUT.toPath());
        File old = new File(OUT, "screenshots");
        File[] olds = old.listFiles((d, n) -> n.endsWith(".png"));
        if (olds != null) for (File f : olds) f.delete();
        log = OUT.toPath().resolve("log.txt");
        cmd = OUT.toPath().resolve("cmd.txt");
        Files.writeString(log, "", StandardCharsets.UTF_8);
        if (!Files.exists(cmd)) Files.writeString(cmd, "", StandardCharsets.UTF_8);
        say("check " + mode + " started, out " + OUT);
        ClientTickEvents.END_CLIENT_TICK.register(mode.equals("screens") ? CheckRun::screens : CheckRun::script);
    }

    /** A key event on either Minecraft: 26.3's record has three components, 26.4's a fourth (repeat). */
    private static net.minecraft.client.input.KeyEvent keyEvent(int key, int mods) {
        try {
            var c = net.minecraft.client.input.KeyEvent.class.getConstructors()[0];
            Object[] a = c.getParameterCount() == 3 ? new Object[] {key, 0, mods} : new Object[] {key, 0, mods, false};
            return (net.minecraft.client.input.KeyEvent) c.newInstance(a);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String selection() {
        var sh = SheetState.sheet;
        return sh == null ? "no sheet" : "selection " + (sh.hasSelection() ? sh.from() + "-" + sh.to() : "none") + " cells " + sh.size() + " changes " + sh.changes() + " undo " + sh.canUndo() + " redo " + sh.canRedo();
    }

    private static void say(String line) {
        try {
            Files.writeString(log, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(OUT, name + ".png", mc.gameRenderer.mainRenderTarget(), 1, message -> {
        });
        say("shot " + name);
    }

    // ----- screens

    private static void fakeServer(Minecraft mc) {
        VocalState.helloed = true;
        VocalState.canEdit = true;
        if (VocalState.voices.isEmpty()) {
            UUID me = mc.getUser().getProfileId();
            VocalState.setVoices(List.of(
                new VoiceInfo(1, "소프라노", me, new VoiceParams(0, 1, 0.2f, 30, 5.5f, 0.3f, 0.2f, 1, 0)),
                new VoiceInfo(2, "베이스", me, new VoiceParams(1, 0, 0, 20, 5, 0.1f, 0.5f, 1, -12)),
                new VoiceInfo(3, "친구 목소리", UUID.randomUUID(), VoiceParams.DEFAULT)));
            VocalState.currentVoice = 1;
        }
    }

    private static void screens(Minecraft mc) {
        if (!titleSeen) {
            if (!(mc.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen)) return;
            titleSeen = true;
            shotWait = 40;
            return;
        }
        if (mc.gui.screen() == null && mc.level != null) return;
        if (shotWait > 0) {
            shotWait--;
            return;
        }
        fakeServer(mc);
        Screen[] open = new Screen[1];
        String name;
        switch (screenStep) {
            case 0 -> {
                open[0] = new MenuScreen();
                name = "menu";
            }
            case 1 -> {
                open[0] = new BlockEditorScreen(null, new BlockPos(3, 64, 5));
                name = "block-editor";
            }
            case 2 -> {
                open[0] = new VoiceEditorScreen(null, 1);
                name = "voice-editor";
            }
            case 3 -> {
                SessionSetupScreen.lyrics = "학교 종이 땡땡땡 어서 모이자";
                open[0] = new SessionSetupScreen(null, SongSession.Kind.DIRECT);
                name = "direct-setup";
            }
            case 4 -> {
                open[0] = new SessionSetupScreen(null, SongSession.Kind.RECORD);
                name = "record-setup";
            }
            case 5 -> {
                SongSession s = SongSession.start(SongSession.Kind.RECORD, "학교 종이 땡땡땡",
                    new VocalData("", 1, VocalData.LEGATO, 0, 0, 0, false));
                s.asking.add(List.of(new Hit<Long>(7, BlockPos.asLong(10, 64, 10), 5f), new Hit<Long>(7, BlockPos.asLong(10, 65, 10), -3f)));
                open[0] = new ChordPickScreen(s);
                name = "chord-pick";
            }
            case 6 -> {
                SongSession.end();
                open[0] = new SettingsScreen(null);
                name = "settings";
            }
            case 7 -> {
                open[0] = new PublicInfoScreen(null, STUB_PANEL, 1);
                name = "public-info";
            }
            case 8 -> {
                open[0] = new PublicInfoScreen(null, STUB_PANEL, 2);
                name = "public-info-2";
            }
            default -> {
                say("screens done");
                mc.stop();
                return;
            }
        }
        if (mc.gui.screen() instanceof VScreen && screenStep >= 0 && waiting != null && waiting.equals(name)) {
            shot(mc, name);
            waiting = null;
            screenStep++;
            shotWait = 10;
            return;
        }
        mc.gui.setScreen(open[0]);
        waiting = name;
        shotWait = 12;
        // the screenshot is taken on the next pass, once the screen has drawn
    }

    // ----- script

    private static int goneTicks;
    private static boolean joined;

    private static void script(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            // the test server is gone: the run is over
            if (joined && ++goneTicks > 100) {
                say("left the server, quit");
                mc.stop();
            }
            return;
        }
        joined = true;
        goneTicks = 0;
        if (!latencyHooked) {
            VocalEngine e = VocalAudio.currentEngine();
            if (e != null) {
                e.onLatency(ms -> {
                    synchronized (latencies) {
                        latencies.add(ms);
                    }
                });
                e.onQuality((midi, os) -> {
                    synchronized (qualities) {
                        qualities.add(String.format(Locale.ROOT, "%.0f:os%d", midi, os));
                    }
                });
                latencyHooked = true;
            }
        }
        if (pendingShot != null) {
            if (--pendingShotTicks <= 0) {
                shot(mc, pendingShot);
                pendingShot = null;
                shotWait = 3;
            }
            return;
        }
        if (shotWait > 0) {
            shotWait--;
            return;
        }
        try {
            if (waiting != null) {
                if (!stillWaiting(mc)) finish();
                else return;
            }
            List<String> lines = Files.readAllLines(cmd, StandardCharsets.UTF_8);
            if (consumed >= lines.size()) return;
            String line = lines.get(consumed).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                consumed++;
                return;
            }
            run(mc, line);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String current;

    private static void finish() {
        say("done " + consumed + " " + current);
        consumed++;
        waiting = null;
    }

    private static boolean stillWaiting(Minecraft mc) {
        waitTicks++;
        switch (waiting) {
            case "hello" -> {
                if (VocalState.helloed && !VocalState.voices.isEmpty() || VocalState.helloed && waitTicks > 100) return false;
            }
            case "voices" -> {
                if (VocalState.voiceVersion != voicesSeen) return false;
            }
            case "result" -> {
                if (!VocalState.lastResult.isEmpty() && VocalState.lastResultTick >= resultSince) return false;
                if (waitTicks > 200) return false;
            }
            case "record" -> {
                SongSession s = SongSession.current();
                if (s == null) return false;
                if (mc.gui.screen() instanceof ChordPickScreen) {
                    if (!chordShot) {
                        chordShot = true;
                        shotLater(mc, "chord-pick", false);
                    } else if (pendingShot == null && !s.asking.isEmpty()) {
                        // answered with the first (highest) block after the screenshot
                        s.answer(s.asking.peek().getFirst().key());
                        mc.gui.setScreen(null);
                    }
                }
                if (waitTicks > 20 * 90) {
                    say("record timed out");
                    return false;
                }
            }
            case "shot" -> {
                if (pendingShot == null) return false;
            }
            case "sleep" -> {
                if (waitTicks >= sleepTicks) return false;
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** A dev panel with made-up facts, to look at the dev-only screens. */
    private static final kr.noteblock.notevocal.api.ModuleHost.DevPanel STUB_PANEL = new kr.noteblock.notevocal.api.ModuleHost.DevPanel() {
        public kr.noteblock.notevocal.api.ModuleHost.NativeFacts nativeFacts() {
            return new kr.noteblock.notevocal.api.ModuleHost.NativeFacts("0.1.1", "89abcdef".repeat(8), 1);
        }

        public void setNatives(boolean on) {
        }

        public kr.noteblock.notevocal.api.ModuleHost.DevFacts facts() {
            return new kr.noteblock.notevocal.api.ModuleHost.DevFacts("https://noteblock.kr/dev/notevocal/",
                java.util.List.of("manifest.json", "manifest.json.sig", "manifest.proof.json", "notevocal-module-0.6.0-dev.2.jar"), 600, "notevocal-dev-loader",
                "notevocal-dev", "https://noteblock.kr/dev/notevocal/verify.html", "0.6.0-dev.2", 5, "0123456789abcdef".repeat(4),
                "https://github.com/hubly12/note-vocal-dev", "fedcba9876543210fedcba9876543210fedcba98");
        }

        public String statusLine() {
            return "개발 채널 · 모듈 0.6.0-dev.2 · seq 5 · 01234567 · 최신";
        }

        public boolean autoApply() {
            return true;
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

    private static int voicesSeen, resultSince, sleepTicks, pendingShotTicks;
    private static boolean chordShot, chordAnswered;
    private static String pendingShot;

    /** Empties the chat so it does not cover the picture (the development client only; found by name because 26.3 and 26.4 keep it in different classes). */
    private static void clearChat(Minecraft mc) {
        for (Object holder : new Object[] {mc.gui, mc.gui.hud}) {
            try {
                Object chat = holder.getClass().getMethod("getChat").invoke(holder);
                chat.getClass().getMethod("clearMessages", boolean.class).invoke(chat, true);
                return;
            } catch (ReflectiveOperationException | RuntimeException e) {
                // try the other holder
            }
        }
    }

    /** A screenshot a few frames from now, so the screen or the world has drawn; in the world the HUD and chat are hidden. */
    private static void shotLater(Minecraft mc, String name, boolean hideHud) {
        pendingShot = name;
        pendingShotTicks = 6;
        if (hideHud && mc.gui.screen() == null) clearChat(mc);
    }

    private static void run(Minecraft mc, String line) {
        current = line;
        waitTicks = 0;
        String[] w = line.split(" ", 2);
        String rest = w.length > 1 ? w[1] : "";
        switch (w[0]) {
            case "hello-state" -> {
                say("hello-state helloed=" + VocalState.helloed + " protocol=" + VocalState.protocol + " tick=" + VocalHooks.tick);
                finishNow();
            }
            case "wait-hello" -> waiting = "hello";
            case "voice" -> {
                voicesSeen = VocalState.voiceVersion;
                VocalNet.saveVoice(0, rest, VoiceParams.DEFAULT);
                waiting = "voices";
            }
            case "direct" -> {
                String[] p = rest.split("\\|", 2);
                VocalState.currentVoice = VocalState.voices.keySet().stream().reduce((a, b) -> b).orElse(0);
                SongSession.start(SongSession.Kind.DIRECT, p[1], new VocalData("", VocalState.currentVoice, VocalData.LEGATO, 0, 0, 0, false));
                for (String c : p[0].split(";")) {
                    String[] xyz = c.split(",");
                    SessionController.use(new BlockPos(Integer.parseInt(xyz[0].trim()), Integer.parseInt(xyz[1].trim()), Integer.parseInt(xyz[2].trim())));
                }
                say("direct pending " + VocalState.pending.size());
                SongSession.end();
                finishNow();
            }
            case "session-start" -> {
                // session-start <lyrics>: a 직접 지정 run that the following `use` commands feed (the player walks between them)
                VocalState.currentVoice = VocalState.voices.keySet().stream().reduce((a, b) -> b).orElse(0);
                SongSession.start(SongSession.Kind.DIRECT, rest.replace("\\n", "\n"), new VocalData("", VocalState.currentVoice, VocalData.LEGATO, 0, 0, 0, false));
                finishNow();
            }
            case "session-end" -> {
                SongSession.end();
                finishNow();
            }
            case "pending-count" -> {
                say("pending-count " + VocalState.pending.size() + " blocks " + VocalState.blocks.size() + " queued " + VocalNet.queuedBatches() + " leftFar " + VocalNet.lastLeftFar);
                finishNow();
            }
            case "clip" -> {
                mc.keyboardHandler.setClipboard(rest.replace("\\n", "\n"));
                finishNow();
            }
            case "clipfile" -> {
                try {
                    mc.keyboardHandler.setClipboard(java.nio.file.Files.readString(java.nio.file.Path.of(rest.trim()), java.nio.charset.StandardCharsets.UTF_8));
                } catch (java.io.IOException e) {
                    say("clipfile failed " + e);
                }
                finishNow();
            }
            case "lyrics-screen" -> {
                VocalState.currentVoice = VocalState.voices.keySet().stream().reduce((x, y) -> y).orElse(0);
                SessionSetupScreen.lyrics = "";
                mc.gui.setScreen(new SessionSetupScreen(null, rest.equals("record") ? SongSession.Kind.RECORD : SongSession.Kind.DIRECT));
                shotWait = 10;
                finishNow();
            }
            case "paste" -> {
                // the "클립보드 붙여넣기" button: reads the clipboard through the game's own clipboard API
                if (mc.gui.screen() instanceof SessionSetupScreen s) s.pasteButton();
                shotWait = 15;
                finishNow();
            }
            case "lyric-opts" -> {
                // lyric-opts <tags on|off> <lang 0..2>
                String[] o = rest.split(" ");
                SessionSetupScreen.dropTags = o[0].equals("on");
                if (o.length > 1) VocalSettings.lyricLang = Integer.parseInt(o[1]);
                if (mc.gui.screen() instanceof SessionSetupScreen) mc.gui.setScreen(mc.gui.screen() instanceof SessionSetupScreen ? new SessionSetupScreen(null, SongSession.Kind.DIRECT) : null);
                shotWait = 10;
                finishNow();
            }
            case "lyric-dump" -> {
                if (mc.gui.screen() instanceof SessionSetupScreen s)
                    say("lyric-dump " + s.notes().size() + " notes | " + s.previewText().replace("\n", " / "));
                else say("lyric-dump no screen");
                finishNow();
            }
            case "lyric-start" -> {
                if (mc.gui.screen() instanceof SessionSetupScreen s) s.begin();
                else say("lyric-start no screen");
                finishNow();
            }
            case "use", "attack" -> {
                String[] xyz = rest.split(",");
                BlockPos at = new BlockPos(Integer.parseInt(xyz[0].trim()), Integer.parseInt(xyz[1].trim()), Integer.parseInt(xyz[2].trim()));
                if (w[0].equals("use")) SessionController.use(at);
                else SessionController.attack(at);
                finishNow();
            }
            case "merge" -> {
                SessionController.mergeKey();
                finishNow();
            }
            case "hold" -> {
                SessionController.holdKey();
                finishNow();
            }
            case "status-line" -> {
                SongSession s = SongSession.current();
                say("status-line " + (s == null ? "no session" : s.status().getString()));
                finishNow();
            }
            case "pending-dump" -> {
                StringBuilder sb = new StringBuilder("pending-dump");
                VocalState.pending.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).forEach(e -> {
                    BlockPos q = BlockPos.of(e.getKey());
                    kr.noteblock.notevocal.voice.VocalData d = e.getValue();
                    sb.append(' ').append(q.getX()).append(',').append(q.getZ()).append('=').append(d == null ? "x" : d.label() + (d.phon().isEmpty() ? "" : "{" + d.phon() + "}"));
                });
                say(sb.toString());
                finishNow();
            }
            case "record" -> {
                String[] p = rest.split("\\|");
                VocalState.currentVoice = VocalState.voices.keySet().stream().reduce((a, b) -> b).orElse(0);
                SongSession s = SongSession.start(SongSession.Kind.RECORD, p[0], new VocalData("", VocalState.currentVoice, VocalData.LEGATO, 0, 0, 0, false));
                s.rule = Rule.valueOf(p.length > 1 ? p[1] : "HIGHEST");
                s.radius = p.length > 2 ? Integer.parseInt(p[2]) : 24;
                s.recording = true;
                chordShot = false;
                finishNow();
            }
            case "record-wait" -> waiting = "record";
            case "apply" -> {
                resultSince = (int) mc.level.getGameTime();
                VocalState.lastResult = "";
                int n = VocalNet.applyPending();
                say("applied " + n);
                waiting = "result";
            }
            case "block-ext" -> { // block-ext x,y,z male=..,vh=..: the block's own settings through the real edit path
                String[] a = rest.split(" ");
                String[] c = a[0].split(",");
                long pos = BlockPos.asLong(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2]));
                VocalData d = VocalState.blocks.get(pos);
                if (d == null) say("block-ext no lyric at " + a[0]);
                else {
                    VocalNet.sendEdits(List.of(new kr.noteblock.notevocal.core.Messages.EditOp(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos),
                        d.withExt(parseExt(a.length > 1 ? a[1] : "")))));
                    say("block-ext sent");
                }
                VocalState.lastResult = "";
                resultSince = 0;
                waiting = "result";
            }
            case "ext-dump" -> {
                String[] c = rest.split(",");
                VocalData d = VocalState.blocks.get(BlockPos.asLong(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2])));
                say("ext-dump " + (d == null ? "none" : d.ext().mask() + " " + d.ext()));
                finishNow();
            }
            case "last-sing" -> {
                say("last-sing " + VocalState.lastSingParams);
                finishNow();
            }
            case "chat-command" -> {
                if (mc.player != null) mc.player.connection.sendCommand(rest);
                finishNow();
            }
            case "override-set" -> { // override-set <bit> <value> on the open override screen
                String[] a = rest.split(" ");
                if (mc.gui.screen() instanceof VoiceOverrideScreen s) s.checkSet(Integer.parseInt(a[0]), Float.parseFloat(a[1]));
                else say("override-set no screen");
                finishNow();
            }
            case "override-press" -> {
                if (mc.gui.screen() instanceof VoiceOverrideScreen s) s.checkPress(rest);
                else say("override-press no screen");
                VocalState.lastResult = "";
                resultSince = 0;
                waiting = "result";
            }
            case "wait-result" -> {
                resultSince = 0;
                waiting = "result";
            }
            case "shot" -> {
                shotLater(mc, rest, true);
                waiting = "shot";
            }
            case "screen" -> {
                String[] a = rest.split(" ");
                switch (a[0]) {
                    case "menu" -> mc.gui.setScreen(new MenuScreen());
                    case "voices" -> mc.gui.setScreen(new VoiceEditorScreen(null, VocalState.currentVoice));
                    case "settings" -> mc.gui.setScreen(new SettingsScreen(null));
                    case "sheet" -> mc.gui.setScreen(new SheetScreen(null));
                    case "firstrun" -> mc.gui.setScreen(new FirstRunScreen(null));
                    case "info" -> mc.gui.setScreen(new PublicInfoScreen(null, STUB_PANEL, a.length > 1 ? Integer.parseInt(a[1]) : 0));
                    case "menu-dev" -> {
                        MenuScreen.devPanel = STUB_PANEL;
                        mc.gui.setScreen(new MenuScreen());
                    }
                    case "region" -> mc.gui.setScreen(new VoiceOverrideScreen(null));
                    case "override" -> mc.gui.setScreen(new VoiceOverrideScreen(null, kr.noteblock.notevocal.voice.VoiceOverride.NONE, VocalState.paramsOf(VocalState.currentVoice), e -> { }));
                    case "block" -> mc.gui.setScreen(new BlockEditorScreen(null,
                        new BlockPos(Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]))));
                    case "none" -> mc.gui.setScreen(null);
                    default -> say("unknown screen " + a[0]);
                }
                shotWait = 15;
                finishNow();
            }
            case "latency" -> {
                List<Double> l;
                synchronized (latencies) {
                    l = new ArrayList<>(latencies);
                }
                l.sort(Double::compare);
                say(String.format(Locale.ROOT, "latency n=%d median=%.1f p95=%.1f max=%.1f ms (request to the block that carries it)",
                    l.size(), l.isEmpty() ? 0 : l.get(l.size() / 2), l.isEmpty() ? 0 : l.get((int) (l.size() * 0.95)),
                    l.isEmpty() ? 0 : l.getLast()));
                finishNow();
            }
            case "engine-log" -> {
                synchronized (qualities) {
                    say("engine choices " + String.join(" ", qualities));
                    qualities.clear();
                }
                finishNow();
            }
            case "known" -> {
                // known x1,y1,z1,x2,y2,z2: how many vocal blocks the mod has cached inside the box
                String[] a = rest.split(",");
                int[] b = new int[6];
                for (int i = 0; i < 6; i++) b[i] = Integer.parseInt(a[i].trim());
                int n = 0;
                for (long key : VocalState.blocks.keySet()) {
                    int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
                    if (x >= Math.min(b[0], b[3]) && x <= Math.max(b[0], b[3]) && y >= Math.min(b[1], b[4]) && y <= Math.max(b[1], b[4])
                        && z >= Math.min(b[2], b[5]) && z <= Math.max(b[2], b[5])) n++;
                }
                say("known " + n + " in " + rest);
                finishNow();
            }
            case "labelstats" -> {
                var cam = mc.gameRenderer.mainCamera();
                say(String.format(Locale.ROOT, "labelstats wanted=%b helloed=%b known=%d inRange=%d within28=%d drawn=%d yellow=%d nearest=%.1f %s player=%.1f %.1f %.1f camera=%.1f %.1f %.1f sings=%d screen=%s cameraEntity=%s gamemode=%s",
                    LabelRenderer.wanted(mc), VocalState.helloed, LabelRenderer.lastKnown, LabelRenderer.lastInRange, LabelRenderer.lastWithin28, LabelRenderer.lastDrawn, LabelRenderer.lastSinging,
                    LabelRenderer.lastNearest, LabelRenderer.lastView, mc.player.getX(), mc.player.getY(), mc.player.getZ(),
                    cam.position().x, cam.position().y, cam.position().z, VocalHooks.singCount, mc.gui.screen(), mc.getCameraEntity() == null ? "none" : mc.getCameraEntity().getType().toShortString(),
                    mc.gameMode == null ? "?" : mc.gameMode.getPlayerMode()));
                finishNow();
            }
            case "sheet-box" -> {
                String[] c = rest.split(",");
                SheetState.fromBox("box", new BlockPos(Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim())),
                    new BlockPos(Integer.parseInt(c[3].trim()), Integer.parseInt(c[4].trim()), Integer.parseInt(c[5].trim())));
                say("sheet size " + SheetState.sheet.size());
                finishNow();
            }
            case "sheet-add" -> {
                SheetState.sheet = new kr.noteblock.notevocal.core.SongSheet("check");
                for (String t : rest.split(";")) {
                    String[] c = t.split(",");
                    SheetState.add(BlockPos.asLong(Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim())));
                }
                say("sheet size " + SheetState.sheet.size());
                finishNow();
            }
            case "sheet-listen" -> {
                SheetState.startListening();
                finishNow();
            }
            case "sheet-stop" -> {
                SheetState.stopListening("heard");
                say("sheet size " + SheetState.sheet.size());
                finishNow();
            }
            case "sheet-select" -> {
                String[] c = rest.split(" ");
                SheetState.sheet.select(Integer.parseInt(c[0]), Integer.parseInt(c[1]));
                finishNow();
            }
            case "sheet-act" -> {
                var sh = SheetState.sheet;
                String[] c = rest.split(" ");
                int voice = Math.max(1, VocalState.voices.keySet().stream().reduce((x, y) -> y).orElse(1));
                switch (c[0]) {
                    case "CLEAR" -> sh.clear();
                    case "VOICE" -> sh.voice(voice);
                    case "LENGTH" -> sh.length(Integer.parseInt(c[1]), Integer.parseInt(c[2]));
                    case "MELISMA_ON" -> sh.melisma(true, voice);
                    case "MELISMA_OFF" -> sh.melisma(false, voice);
                    case "MERGE" -> sh.mergeWithNext(sh.from());
                    case "REMOVE" -> sh.removeSelected();
                    default -> say("unknown sheet action " + c[0]);
                }
                finishNow();
            }
            case "sheet-fill" -> {
                // sheet-fill <text> : the text is cleaned and split like the lyric screen does, and goes into the sheet from its selection
                VocalState.currentVoice = VocalState.voices.keySet().stream().reduce((x, y) -> y).orElse(0);
                var notes = LyricSetup.split(rest.replace("\\n", "\n"), true, VocalSettings.lyricLang);
                int n = SheetState.sheet.fill(notes, new kr.noteblock.notevocal.voice.VocalData("", VocalState.currentVoice, kr.noteblock.notevocal.voice.VocalData.LEGATO, 0, 0, 0, false));
                say("sheet filled " + n + " of " + notes.size());
                finishNow();
            }
            case "sheet-key" -> {
                // sheet-key <glfw-style name> [ctrl] [shift]: the key goes to the open sheet screen like a real press
                String[] c = rest.split(" ");
                int mods = (rest.contains("ctrl") ? 64 : 0) | (rest.contains("shift") ? 1 : 0);
                int code = switch (c[0]) {
                    case "left" -> com.mojang.blaze3d.platform.InputConstants.KEY_LEFT;
                    case "right" -> com.mojang.blaze3d.platform.InputConstants.KEY_RIGHT;
                    case "up" -> com.mojang.blaze3d.platform.InputConstants.KEY_UP;
                    case "down" -> com.mojang.blaze3d.platform.InputConstants.KEY_DOWN;
                    case "delete" -> com.mojang.blaze3d.platform.InputConstants.KEY_DELETE;
                    case "enter" -> com.mojang.blaze3d.platform.InputConstants.KEY_RETURN;
                    case "a" -> com.mojang.blaze3d.platform.InputConstants.KEY_A;
                    case "z" -> com.mojang.blaze3d.platform.InputConstants.KEY_Z;
                    case "y" -> com.mojang.blaze3d.platform.InputConstants.KEY_Y;
                    case "esc" -> com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE;
                    default -> -1;
                };
                boolean handled = mc.gui.screen() != null && mc.gui.screen().keyPressed(keyEvent(code, mods));
                say("sheet-key " + c[0] + " handled " + handled + " " + selection());
                finishNow();
            }
            case "sheet-char" -> {
                boolean handled = mc.gui.screen() != null && mc.gui.screen().charTyped(new net.minecraft.client.input.CharacterEvent(rest.trim().codePointAt(0)));
                say("sheet-char " + rest.trim() + " handled " + handled + " " + selection());
                finishNow();
            }
            case "sheet-press", "sheet-move", "sheet-release", "sheet-drag" -> {
                // sheet-press <cell> [shift] | sheet-move <cell, may be off the page> | sheet-release | sheet-drag <a> <b> [shift]: the mouse on the open sheet screen
                String[] c = rest.split(" ");
                if (mc.gui.screen() instanceof SheetScreen sc) {
                    int mods = rest.contains("shift") ? 1 : 0;
                    var info = new net.minecraft.client.input.MouseButtonInfo(0, mods);
                    double y = sc.rowCenterY();
                    switch (w[0]) {
                        case "sheet-press" -> sc.mouseClicked(new net.minecraft.client.input.MouseButtonEvent(sc.cellCenterX(Integer.parseInt(c[0])), y, info), false);
                        case "sheet-move" -> mc.gui.screen().mouseDragged(new net.minecraft.client.input.MouseButtonEvent(sc.cellCenterX(Integer.parseInt(c[0])), y + 30, info), 0, 0);
                        case "sheet-release" -> mc.gui.screen().mouseReleased(new net.minecraft.client.input.MouseButtonEvent(0, 0, info));
                        default -> {
                            double x1 = sc.cellCenterX(Integer.parseInt(c[0])), x2 = sc.cellCenterX(Integer.parseInt(c[1]));
                            sc.mouseClicked(new net.minecraft.client.input.MouseButtonEvent(x1, y, info), false);
                            for (int i = 1; i <= 6; i++) mc.gui.screen().mouseDragged(new net.minecraft.client.input.MouseButtonEvent(x1 + (x2 - x1) * i / 6, y + 30, info), 0, 0);
                            mc.gui.screen().mouseReleased(new net.minecraft.client.input.MouseButtonEvent(x2, y + 30, info));
                        }
                    }
                    say(w[0] + " " + selection() + " scroll " + sc.scrollNow());
                } else {
                    say(w[0] + " no sheet screen");
                }
                finishNow();
            }
            case "sheet-focus-text" -> {
                if (mc.gui.screen() instanceof SheetScreen sc) say("sheet-focus-text " + sc.focusCellText());
                finishNow();
            }
            case "screen-name" -> {
                say("screen-name " + (mc.gui.screen() == null ? "none" : mc.gui.screen().getClass().getSimpleName()));
                finishNow();
            }
            case "sheet-selection" -> {
                say("sheet-selection " + selection());
                finishNow();
            }
            case "sheet-undo" -> {
                say("sheet undo " + SheetState.sheet.undo());
                finishNow();
            }
            case "sheet-apply" -> {
                say("sheet applied " + SheetState.apply());
                finishNow();
            }
            case "sheet-save" -> {
                try {
                    SheetState.save();
                    say("sheet saved " + SheetState.fileName(SheetState.sheet.name()));
                } catch (java.io.IOException e) {
                    say("sheet save failed " + e);
                }
                finishNow();
            }
            case "sheet-load" -> {
                try {
                    SheetState.load(rest.trim());
                    say("sheet loaded " + SheetState.sheet.size());
                } catch (java.io.IOException | RuntimeException e) {
                    say("sheet load failed " + e);
                }
                finishNow();
            }
            case "sheet-dump" -> {
                StringBuilder sb = new StringBuilder("sheet-dump " + SheetState.sheet.size() + " changes " + SheetState.sheet.changes() + ":");
                for (var c : SheetState.sheet.cells()) sb.append(' ').append(c.data() == null ? "-" : c.data().label());
                say(sb.toString());
                finishNow();
            }
            case "label" -> {
                String[] c = rest.split(",");
                var d = VocalState.blocks.get(BlockPos.asLong(Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim())));
                say("label " + (d == null ? "none" : d.label() + (d.melisma() ? " melisma" : "") + " mode " + d.lengthMode() + " ms " + d.lengthMs() + " voice " + d.voiceId()));
                finishNow();
            }
            case "last-result" -> {
                say("last-result " + VocalState.lastResult + " | protocol " + VocalState.protocol);
                finishNow();
            }
            case "cache" -> {
                var e = VocalAudio.currentEngine();
                say("cache " + (e == null ? "no engine" : e.cacheCounters()) + " disk " + VocalAudio.cacheBytes() + " bytes, mode " + (VocalSettings.cacheOn ? "cache" : "live"));
                finishNow();
            }
            case "stats" -> {
                say("sings received " + VocalHooks.singCount + ", muted instrument sounds " + VocalHooks.mutedCount + ", blocks known " + VocalState.blocks.size() + ", pending " + VocalState.pending.size()
                    + ", engine errors " + (VocalAudio.currentEngine() == null ? -1 : VocalAudio.currentEngine().errorCount()));
                finishNow();
            }
            case "query" -> {
                VocalNet.queryAround(mc, true);
                finishNow();
            }
            case "cmd" -> {
                mc.player.connection.sendCommand(rest);
                finishNow();
            }
            case "sleep" -> {
                sleepTicks = Integer.parseInt(rest.strip()) / 50;
                waiting = "sleep";
            }
            case "quit" -> {
                say("quit");
                mc.stop();
            }
            default -> {
                say("unknown command " + line);
                finishNow();
            }
        }
    }

    /** "male=.5,vh=6,transpose=-3" to the block settings (keys male female child vc vh breathy ring volume transpose). */
    private static kr.noteblock.notevocal.voice.VoiceOverride parseExt(String text) {
        String[] keys = {"male", "female", "child", "vc", "vh", "breathy", "ring", "volume", "transpose"};
        Float[] v = new Float[keys.length];
        for (String kv : text.split(",")) {
            if (kv.isBlank()) continue;
            String[] p = kv.split("=");
            for (int i = 0; i < keys.length; i++) if (keys[i].equals(p[0])) v[i] = Float.parseFloat(p[1]);
        }
        return kr.noteblock.notevocal.voice.VoiceOverride.of(v);
    }

    private static void finishNow() {
        finish();
    }
}
