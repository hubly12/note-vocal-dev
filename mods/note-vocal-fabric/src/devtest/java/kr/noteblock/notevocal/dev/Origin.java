package kr.noteblock.notevocal.dev;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * TEST BUILD ONLY (compiled into {@code note-vocal-dev-test-*.jar}, never into the loader that ships): the origin, the pinned keys, the poll
 * interval, the consent and an event log come from system properties, so the end-to-end test can serve its own releases from a local test origin.
 */
final class Origin {
    static final String BASE = System.getProperty("notevocal.devtest.origin", "http://127.0.0.1:48399/");

    private Origin() {
    }

    static boolean allowPlainHttp() {
        return true;
    }

    static long pollMillis() {
        return Long.getLong("notevocal.devtest.poll", 2000);
    }

    static boolean autoConsent() {
        return Boolean.getBoolean("notevocal.devtest.consent");
    }

    static Path stateDir(Path gameDir) {
        String p = System.getProperty("notevocal.devtest.state");
        return p != null ? Path.of(p) : gameDir.resolve("notevocal-dev");
    }

    static Pins pins() {
        try {
            return Pins.parse(Files.readAllBytes(Path.of(System.getProperty("notevocal.devtest.pins"))));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int shotTicks, keyTicks, consentTicks;
    private static boolean fakeMenuMade;

    /** A menu that is not the vanilla title screen (what a launcher profile with a custom main menu shows). */
    private static final class FakeMenu extends net.minecraft.client.gui.screens.Screen {
        FakeMenu() {
            super(net.minecraft.network.chat.Component.literal("custom main menu"));
        }
    }

    /** {@code -Dnotevocal.devtest.consentshot=<dir>}: reports the screen the consent question opens over and photographs it; {@code .faketitle=true} swaps the title screen for {@link FakeMenu}. */
    private static void consentTest(net.minecraft.client.Minecraft mc) {
        String dir = System.getProperty("notevocal.devtest.consentshot");
        if (dir == null) return;
        if (Boolean.getBoolean("notevocal.devtest.faketitle") && !fakeMenuMade && mc.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen) {
            fakeMenuMade = true;
            mc.gui.setScreen(new FakeMenu());
            return;
        }
        if (mc.gui.screen() instanceof ConsentScreen c) {
            if (consentTicks++ == 0) event("consent screen over " + c.parentName());
            else if (consentTicks == 60) {
                net.minecraft.client.Screenshot.grab(new java.io.File(dir), "consent-screen.png", mc.gameRenderer.mainRenderTarget(), 1, m -> {
                });
                event("shot consent-screen");
            }
        }
    }


    /** {@code -Dnotevocal.devtest.loaderkey=true}: in a world with no module, presses the K key through the game's own key handling (no real input) and reports the screen it opened. */
    private static void keyTest(net.minecraft.client.Minecraft mc) {
        if (mc.level == null || mc.player == null) return;
        keyTicks++;
        if (keyTicks == 100 && mc.gui.screen() == null) {
            // the game's own click counter of the key (what a key press increments), read by consumeClick like a real press
            try {
                var f = net.minecraft.client.KeyMapping.class.getDeclaredField("clickCount");
                f.setAccessible(true);
                f.setInt(kr.noteblock.notevocal.platform.PlatformHost.menuKey(), f.getInt(kr.noteblock.notevocal.platform.PlatformHost.menuKey()) + 1);
            } catch (ReflectiveOperationException e) {
                event("key test failed " + e);
            }
        } else if (keyTicks == 140) {
            event("key screen " + (mc.gui.screen() == null ? "none" : mc.gui.screen().getClass().getSimpleName()));
        }
    }

    /** {@code -Dnotevocal.devtest.loaderscreen=<dir>}: opens the loader's own screen once the title screen is up and saves a screenshot of it there. */
    static void tick(net.minecraft.client.Minecraft mc) {
        if (Boolean.getBoolean("notevocal.devtest.loaderkey")) keyTest(mc);
        consentTest(mc);
        String dir = System.getProperty("notevocal.devtest.loaderscreen");
        if (dir == null || !(mc.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen || mc.gui.screen() instanceof LoaderScreen)) return;
        if (mc.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen && shotTicks == 0) {
            shotTicks = 1;
            mc.gui.setScreen(DevEntry.loaderScreen(null));
        } else if (shotTicks > 0 && ++shotTicks == 240) {
            net.minecraft.client.Screenshot.grab(new java.io.File(dir), "loader-screen.png", mc.gameRenderer.mainRenderTarget(), 1, m -> {
            });
            event("shot loader-screen");
        }
    }

    static void configure(DevChannel channel) {
        String choice = System.getProperty("notevocal.devtest.nativechoice");
        if (choice != null && channel.state().nativesChoice == 0) channel.setNativesChoice(Integer.parseInt(choice));
    }

    static void event(String line) {
        String p = System.getProperty("notevocal.devtest.events");
        if (p == null) return;
        try {
            Files.writeString(Path.of(p), System.currentTimeMillis() + " " + line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // the test notices the missing line
        }
    }
}
