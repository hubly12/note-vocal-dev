package kr.noteblock.notevocal.platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.regex.Pattern;
import kr.noteblock.notevocal.api.ModuleHost;

/** {@link ModuleHost.Storage} over the game's config folder: only {@code notevocal*} names, at most one sub-folder, nothing that climbs out. */
public final class ConfigStorage implements ModuleHost.Storage {
    private static final Pattern NAME = Pattern.compile("notevocal[A-Za-z0-9._-]*(/[^/\\\\:*?\"<>|\\x00-\\x1f]+)?");
    private static final Pattern FOLDER = Pattern.compile("notevocal[A-Za-z0-9._-]*");
    private final Path root;

    public ConfigStorage(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    Path resolve(String name, Pattern shape) {
        if (!shape.matcher(name).matches() || name.endsWith("/.") || name.endsWith("/..")) throw new IllegalArgumentException("not a NoteVocal config name: " + name);
        Path p = root.resolve(name).normalize();
        if (!p.startsWith(root)) throw new IllegalArgumentException("outside the config folder: " + name);
        return p;
    }

    @Override
    public byte[] read(String name) throws IOException {
        try {
            return Files.readAllBytes(resolve(name, NAME));
        } catch (NoSuchFileException none) {
            return null;
        }
    }

    @Override
    public void write(String name, byte[] data) throws IOException {
        Path file = resolve(name, NAME);
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, data);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public List<String> list(String folder) throws IOException {
        Path dir = resolve(folder, FOLDER);
        try (var s = Files.list(dir)) {
            return s.filter(Files::isRegularFile).map(p -> p.getFileName().toString()).filter(n -> !n.endsWith(".tmp")).sorted().toList();
        } catch (NoSuchFileException none) {
            return List.of();
        }
    }
}
