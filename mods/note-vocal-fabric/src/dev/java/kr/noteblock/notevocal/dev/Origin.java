package kr.noteblock.notevocal.dev;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

/** The fixed facts of the production loader: where releases come from, the keys it trusts, and nothing a test could change. */
final class Origin {
    /** The only place code is fetched from. */
    static final String BASE = "https://noteblock.kr/dev/notevocal/";

    private Origin() {
    }

    static boolean allowPlainHttp() {
        return false;
    }

    static long pollMillis() {
        return 600_000;
    }

    static boolean autoConsent() {
        return false;
    }

    static Path stateDir(Path gameDir) {
        return gameDir.resolve("notevocal-dev");
    }

    static Pins pins() {
        try (InputStream in = Origin.class.getResourceAsStream("/notevocal/dev/pins.json")) {
            if (in == null) throw new IllegalStateException("pins.json is missing from the loader jar");
            return Pins.parse(in.readAllBytes());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void event(String line) {
    }

    /** Nothing in the loader that ships (the test build answers the native question from a property). */
    static void configure(DevChannel channel) {
    }

    /** Every client tick: nothing in the loader that ships (the test build opens its screens here for a screenshot). */
    static void tick(net.minecraft.client.Minecraft mc) {
    }
}
