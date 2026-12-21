package kr.noteblock.notevocal.audio;

import kr.noteblock.notevocal.engine.Synth;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The release path: the DLL inside a jar is extracted to {@code .cache/note-vocal/<sha256>/} and loaded from there. */
class NativeLoaderTest {
    private String savedProperty;

    @BeforeEach
    void clearOverride() {
        savedProperty = System.getProperty("notevocal.dll");
        System.clearProperty("notevocal.dll");
    }

    @AfterEach
    void restoreOverride() {
        if (savedProperty != null) System.setProperty("notevocal.dll", savedProperty);
    }

    private static Path jarWith(Path dir, byte[] dll) throws IOException {
        Path jar = dir.resolve("mod.jar");
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            if (dll != null) {
                zip.putNextEntry(new ZipEntry(NativeLoader.resourceName()));
                zip.write(dll);
                zip.closeEntry();
            }
        }
        return jar;
    }

    @Test
    void extractsByContentHashLoadsAndReusesTheFile(@TempDir Path dir) throws Exception {
        // A loaded DLL stays locked on Windows until the JVM ends, so its folder is under build/ (cleaned by gradle clean), not a temp dir.
        Path game = Path.of("build/test-game").toAbsolutePath();
        Assumptions.assumeTrue(savedProperty != null && Files.isRegularFile(Path.of(savedProperty)), "no native DLL built");
        Assumptions.assumeTrue(NativeLoader.resourceName() != null && NativeLoader.resourceName().contains("windows"), "Windows DLL only");
        byte[] dll = Files.readAllBytes(Path.of(savedProperty));
        Path jar = jarWith(dir, dll);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            NativeLibrary lib = NativeLoader.load(game, loader);
            String sha = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(dll));
            Path expected = game.resolve(".cache/note-vocal").resolve(sha).resolve("note_vocal.dll");
            assertEquals(expected, lib.path());
            assertTrue(Files.isRegularFile(expected));
            long stamp = Files.getLastModifiedTime(expected).toMillis();
            Thread.sleep(20);
            NativeLibrary again = NativeLoader.load(game, loader);
            assertEquals(stamp, Files.getLastModifiedTime(again.path()).toMillis(), "a second start does not write the file again");
            kr.noteblock.notevocal.api.AudioHost.NativeVoice s = lib.create(48000, 1);
            try {
                VoiceParams d = VoiceParams.DEFAULT;
                s.setParams(d.male(), d.female(), d.child(), d.vibratoCents(), d.vibratoHz(), d.breathy(), d.ring(), d.volume());
                assertTrue(s.noteOn("라", 60, 0.8f, false, false, 0, 0) >= 0);
                assertEquals(128, s.render(new float[128], 128));
            } finally {
                lib.free(s);
            }
        }
    }

    @Test
    void theLibraryIsChosenByOsAndArchitecture() {
        String os = System.getProperty("os.name"), arch = System.getProperty("os.arch");
        try {
            String[][] cases = {
                {"Windows 11", "amd64", "natives/windows-x86_64/note_vocal.dll"},
                {"Linux", "amd64", "natives/linux-x86_64/libnote_vocal.so"},
                {"Linux", "aarch64", "natives/linux-aarch64/libnote_vocal.so"},
                {"Mac OS X", "aarch64", "natives/macos-aarch64/libnote_vocal.dylib"},
                {"Mac OS X", "x86_64", "natives/macos-x86_64/libnote_vocal.dylib"},
            };
            for (String[] c : cases) {
                System.setProperty("os.name", c[0]);
                System.setProperty("os.arch", c[1]);
                assertEquals(c[2], NativeLoader.resourceName(), c[0] + " " + c[1]);
            }
            for (String[] none : new String[][] {{"FreeBSD", "amd64"}, {"Linux", "riscv64"}, {"Windows 11", "x86"}}) {
                System.setProperty("os.name", none[0]);
                System.setProperty("os.arch", none[1]);
                assertNull(NativeLoader.resourceName(), none[0] + " " + none[1]);
            }
        } finally {
            System.setProperty("os.name", os);
            System.setProperty("os.arch", arch);
        }
    }

    @Test
    void aJarWithoutTheLibraryFailsWithAReadableMessage(@TempDir Path dir) throws Exception {
        Path jar = jarWith(dir, null);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> NativeLoader.load(dir.resolve("game"), loader));
            assertTrue(e.getMessage().contains("note_vocal"), e.getMessage());
        }
    }

    @Test
    void aFileThatIsNotALibraryFailsInsteadOfCrashing(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(NativeLoader.resourceName() != null && NativeLoader.resourceName().contains("windows"), "Windows DLL only");
        Path jar = jarWith(dir, "this is not a dll".getBytes());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> NativeLoader.load(dir.resolve("game"), loader));
            assertTrue(e.getMessage().contains("cannot load"), e.getMessage());
        }
    }
}
