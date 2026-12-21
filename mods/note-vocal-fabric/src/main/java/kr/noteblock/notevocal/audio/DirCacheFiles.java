package kr.noteblock.notevocal.audio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import kr.noteblock.notevocal.api.AudioHost.CacheFiles;

/** The audio cache's folder: plain file names only, every write goes to a temporary file and is moved into place. */
public final class DirCacheFiles implements CacheFiles {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,200}");
    private final Path dir;

    public DirCacheFiles(Path dir) {
        this.dir = dir;
    }

    private Path path(String name) throws IOException {
        if (!NAME.matcher(name).matches() || name.startsWith(".")) throw new IOException("not a cache file name: " + name);
        return dir.resolve(name);
    }

    @Override
    public List<Info> list() throws IOException {
        List<Info> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                try {
                    out.add(new Info(p.getFileName().toString(), Files.size(p), Files.getLastModifiedTime(p).toMillis()));
                } catch (IOException unreadable) {
                    // a file we cannot read is as good as missing
                }
            }
        } catch (NoSuchFileException none) {
            return List.of();
        }
        return out;
    }

    @Override
    public byte[] read(String name) throws IOException {
        try {
            return Files.readAllBytes(path(name));
        } catch (NoSuchFileException none) {
            return null;
        }
    }

    @Override
    public void write(String name, byte[] data) throws IOException {
        Path target = path(name);
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "w", ".tmp");
        try {
            Files.write(tmp, data);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Override
    public void delete(String name) throws IOException {
        Files.deleteIfExists(path(name));
    }

    @Override
    public void touch(String name) throws IOException {
        try {
            Files.setLastModifiedTime(path(name), FileTime.fromMillis(System.currentTimeMillis()));
        } catch (NoSuchFileException none) {
            // gone already
        }
    }
}
