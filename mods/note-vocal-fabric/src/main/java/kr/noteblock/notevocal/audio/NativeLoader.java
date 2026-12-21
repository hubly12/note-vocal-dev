package kr.noteblock.notevocal.audio;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Finds the native engine inside the mod jar ({@code natives/<os>-<arch>/note_vocal.dll}), extracts it to
 * {@code <gameDir>/.cache/note-vocal/<sha256>/} (once per content, so a mod update never overwrites a DLL another running
 * game has loaded) and opens it. {@code -Dnotevocal.dll=<path>} loads a DLL straight from a path (development).
 */
public final class NativeLoader {
    private NativeLoader() {
    }

    /** The jar resource of this platform, or null when the OS/architecture is not shipped. */
    public static String resourceName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String cpu = arch.equals("amd64") || arch.equals("x86_64") ? "x86_64" : arch.equals("aarch64") ? "aarch64" : null;
        if (cpu == null) return null;
        if (os.contains("win")) return "natives/windows-" + cpu + "/note_vocal.dll";
        if (os.contains("mac")) return "natives/macos-" + cpu + "/libnote_vocal.dylib";
        if (os.contains("linux")) return "natives/linux-" + cpu + "/libnote_vocal.so";
        return null;
    }

    /** The platform entry name in the manifest's natives ({@code windows-x86_64}...), or null when the OS/architecture is not supported. */
    public static String platformKey() {
        String r = resourceName();
        return r == null ? null : r.substring("natives/".length(), r.indexOf('/', "natives/".length()));
    }

    /** The file extension a native library has on this system. */
    public static String libraryExtension() {
        String r = resourceName();
        return r == null ? "bin" : r.substring(r.lastIndexOf('.') + 1);
    }

    /**
     * @param gameDir the game directory; {@code loader} finds the resource (the mod's class loader)
     * @throws IllegalStateException with a message fit for a log when the library cannot be loaded
     */
    public static NativeLibrary load(Path gameDir, ClassLoader loader) {
        String override = System.getProperty("notevocal.dll");
        if (override != null && !override.isBlank()) {
            Path p = Path.of(override);
            if (!Files.isRegularFile(p)) throw new IllegalStateException("notevocal.dll does not exist: " + p);
            return NativeLibrary.open(p);
        }
        String resource = resourceName();
        if (resource == null) throw new IllegalStateException("no native engine for this system (" + System.getProperty("os.name") + " " + System.getProperty("os.arch") + ")");
        byte[] bytes;
        try (InputStream in = loader.getResourceAsStream(resource)) {
            if (in == null) throw new IllegalStateException("the jar has no " + resource);
            bytes = in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + resource, e);
        }
        try {
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            Path dir = gameDir.resolve(".cache").resolve("note-vocal").resolve(sha);
            Path file = dir.resolve(resource.substring(resource.lastIndexOf('/') + 1));
            if (!Files.isRegularFile(file) || Files.size(file) != bytes.length) {
                Files.createDirectories(dir);
                Path tmp = Files.createTempFile(dir, "extract", ".tmp");
                Files.write(tmp, bytes);
                try {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException locked) {
                    // Another game already holds this exact file open: use it.
                    Files.deleteIfExists(tmp);
                    if (!Files.isRegularFile(file)) throw locked;
                }
            }
            return NativeLibrary.open(file);
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("cannot extract the native engine: " + e, e);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            throw new IllegalStateException("cannot load the native engine: " + e, e);
        }
    }
}
