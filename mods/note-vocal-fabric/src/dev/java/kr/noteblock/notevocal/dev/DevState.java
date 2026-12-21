package kr.noteblock.notevocal.dev;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** What the dev channel remembers between runs ({@code <gameDir>/notevocal-dev/state.json}) and where it keeps module jars and manifests. */
public final class DevState {
    /** One accepted release: the manifest's seq, the module's version and sha256 (its file is {@code modules/<sha256>.jar}). */
    public static final class Slot {
        public int seq;
        public String version = "";
        public String sha256 = "";

        public Slot() {
        }

        public Slot(int seq, String version, String sha256) {
            this.seq = seq;
            this.version = version;
            this.sha256 = sha256;
        }

        String shortHash() {
            return sha256.length() >= 8 ? sha256.substring(0, 8) : sha256;
        }
    }

    /** The consent of the player: false until the first-run screen was agreed. */
    public boolean consent;
    public boolean autoApply = true;
    /** The highest seq whose release was fully verified (signature, proof, rules, module); a lower or equal seq of another manifest is refused. */
    public int lastSeq;
    /** SHA-256 of the manifest bytes of {@link #lastSeq}: fetching the same manifest again is "up to date", not a replay. */
    public String lastManifestSha = "";
    public List<Integer> revoked = new ArrayList<>();
    public Slot current, previous, staged;
    /** The signed native engine: 0 not asked yet, 1 the player takes native updates, 2 declined (the engine inside the loader is used). */
    public int nativesChoice;
    /** The native engine in use (not the built-in one) and the one downloaded and waiting. */
    public Slot currentNative, stagedNative;
    /** SHA-256 of a native that was swapped in and has not yet run for a minute: a game that ends with this set crashed inside it (a native crash cannot be caught), so it is not loaded again. */
    public String nativeTrial = "";
    /** Natives that failed their self-test or did not load: never tried again. */
    public List<String> badNative = new ArrayList<>();
    /** The module of the last accepted release, whatever became of it: a manual retry has something to start when nothing is current or staged. */
    public Slot last;
    /** Modules that failed to start or kept throwing: never staged again. */
    public List<String> badSha = new ArrayList<>();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static DevState load(Path dir) {
        try {
            Path f = dir.resolve("state.json");
            if (Files.exists(f)) {
                DevState s = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), DevState.class);
                if (s != null) return s;
            }
        } catch (IOException | RuntimeException e) {
            // an unreadable state is the same as none: nothing is trusted, everything is fetched and checked again
        }
        return new DevState();
    }

    public void save(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path f = dir.resolve("state.json"), tmp = dir.resolve("state.json.tmp");
        Files.writeString(tmp, GSON.toJson(this), StandardCharsets.UTF_8);
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static Path jar(Path dir, String sha) {
        return dir.resolve("modules").resolve(sha + ".jar");
    }

    static Path release(Path dir, int seq, String name) {
        return dir.resolve("releases").resolve(Integer.toString(seq)).resolve(name);
    }
}
