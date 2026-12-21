package kr.noteblock.notevocal.audio;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * The engine inside the loader jar as it is built, found by the name {@link NativeLoader} looks for and loaded with no {@code -Dnotevocal.dll} override.
 * (A loader once shipped whose Windows engine was stored under another file name than the one the loader asks for; every other test had the property set.)
 */
class BuiltInNativeTest {
    @Test
    void theEngineInTheBuiltLoaderJarIsFoundAndLoadsWithoutAnOverride() throws Exception {
        String jar = System.getProperty("notevocal.test.loaderJar");
        Assumptions.assumeTrue(jar != null && Files.isRegularFile(Path.of(jar)), "no loader jar built");
        Assumptions.assumeTrue(NativeLoader.resourceName() != null, "no native engine for this system");
        String saved = System.getProperty("notevocal.dll");
        System.clearProperty("notevocal.dll");
        // a folder that outlives the test: a loaded library cannot be deleted on Windows
        Path game = Files.createTempDirectory(Path.of("build"), "game-builtin");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {Path.of(jar).toUri().toURL()}, null)) {
            assertNotNull(loader.getResource(NativeLoader.resourceName()), "the jar has " + NativeLoader.resourceName());
            NativeLibrary lib = NativeLoader.load(game, loader);
            assertTrue(lib.path().startsWith(game), lib.path().toString());
            assertNull(lib.selfTest(), "the built-in engine passes the self-test");
        } finally {
            if (saved != null) System.setProperty("notevocal.dll", saved);
        }
    }
}
