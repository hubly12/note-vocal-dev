package kr.noteblock.notevocal.dev;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** The signed manifest ({@code manifest.json}) and the loader's rules on it. Only read after the signature and the proof passed. */
public record Manifest(int seq, long issuedMs, long expiresMs, String loaderMin, List<String> mc, Module module, List<String> allow,
                       Hashed allowHashed, List<Integer> revoked, List<String> notes, Natives natives) {
    public static final long MAX_VALID_MS = 30L * 86_400_000L, FUTURE_SKEW_MS = 120_000L;
    private static final Pattern ISO = Pattern.compile("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ");
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}"), SALT = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern URL = Pattern.compile("[A-Za-z0-9._+-]+\\.jar");

    /**
     * The tester list as salted hashes ({@code allow_hashed}): each entry is SHA-256 over UTF-8 of
     * {@code "notevocal-dev-tester/v1\n" + salt + "\n" + uuid} (uuid lowercase with dashes), so a manifest names nobody. The loader hashes
     * the logged-in player's own UUID here; nothing is sent anywhere.
     */
    public record Hashed(String salt, List<String> sha256) {
        static final String CONTEXT = "notevocal-dev-tester/v1\n";

        public static String hash(String salt, String uuid) {
            return Release.sha256((CONTEXT + salt + "\n" + canonical(uuid)).getBytes(StandardCharsets.UTF_8));
        }

        /** Lowercase with dashes; a 32-digit form gets its dashes. */
        static String canonical(String uuid) {
            String u = uuid.toLowerCase(Locale.ROOT);
            return u.length() == 32 && !u.contains("-") ? u.substring(0, 8) + "-" + u.substring(8, 12) + "-" + u.substring(12, 16) + "-" + u.substring(16, 20) + "-" + u.substring(20) : u;
        }

        boolean contains(String uuid) {
            return sha256.contains(hash(salt, uuid));
        }
    }

    /** How many testers the manifest lists, whichever form it uses. */
    public int testers() {
        return allowHashed != null ? allowHashed.sha256().size() : allow.size();
    }

    /** The module the manifest points at; {@code url} is a plain file name next to the manifest. */
    public record Module(String version, String url, String sha256, long size, boolean requiresRestart, Source source) {
    }

    /** The optional signed native engine of the release: its version, the table of functions it speaks ({@code abi}) and one file per platform. */
    public record Natives(String version, int abi, java.util.Map<String, NativeFile> files) {
    }

    public record NativeFile(String url, long size, String sha256) {
    }

    /** The newest native function table this loader speaks. */
    public static final int NATIVE_ABI = 1;
    /** A native library is about a megabyte or two; this is the most the loader fetches. */
    public static final long MAX_NATIVE_BYTES = 12L << 20;
    private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z0-9._+-]+");

    private static Natives natives(JsonObject m) throws Refusal {
        if (!m.has("natives")) return null;
        JsonObject n = m.getAsJsonObject("natives");
        java.util.Map<String, NativeFile> files = new java.util.TreeMap<>();
        for (var e : n.getAsJsonObject("files").entrySet()) {
            JsonObject f = e.getValue().getAsJsonObject();
            files.put(e.getKey(), new NativeFile(f.get("url").getAsString(), integer(f.get("size")), f.get("sha256").getAsString()));
        }
        return new Natives(n.get("version").getAsString(), (int) integer(n.get("abi")), java.util.Collections.unmodifiableMap(files));
    }

    /** Where the module's source is published (optional {@code module.source}); only shown to the player, never used to decide anything. */
    public record Source(String repo, String commit) {
    }

    private static final Pattern REPO = Pattern.compile("https://github\\.com/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+");
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}");

    /** The {@code module.source} object when it is well formed, else null (an unknown or malformed field is ignored, not refused). */
    private static Source source(JsonObject mod) {
        try {
            if (!mod.has("source") || !mod.get("source").isJsonObject()) return null;
            JsonObject s = mod.getAsJsonObject("source");
            String repo = s.get("repo").getAsString(), commit = s.get("commit").getAsString();
            return REPO.matcher(repo).matches() && COMMIT.matcher(commit).matches() ? new Source(repo, commit) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** What this client is, for the rules. */
    public record Client(long nowMs, int lastSeq, String mc, String loaderVersion, String playerUuid) {
    }

    public static Manifest parse(byte[] raw) throws Refusal {
        try {
            JsonObject m = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
            if (integer(m.get("schema")) != 1 || !"notevocal-dev".equals(m.get("channel").getAsString())) throw fail("wrong manifest schema or channel");
            JsonObject mod = m.getAsJsonObject("module");
            Module module = new Module(mod.get("version").getAsString(), mod.get("url").getAsString(), mod.get("sha256").getAsString(),
                integer(mod.get("size")), mod.has("requiresRestart") && mod.get("requiresRestart").getAsBoolean(), source(mod));
            if (m.has("allow") == m.has("allow_hashed")) throw fail("a manifest has exactly one of allow and allow_hashed");
            Hashed hashed = null;
            if (m.has("allow_hashed")) {
                JsonObject h = m.getAsJsonObject("allow_hashed");
                String salt = h.get("salt").getAsString();
                List<String> sums = strings(h.getAsJsonArray("sha256"));
                if (!SALT.matcher(salt).matches() || !sums.stream().allMatch(x -> HEX64.matcher(x).matches())) throw fail("bad allow_hashed");
                hashed = new Hashed(salt, sums);
            }
            List<Integer> revoked = new ArrayList<>();
            for (JsonElement e : m.getAsJsonArray("revoked")) revoked.add((int) integer(e));
            return new Manifest((int) integer(m.get("seq")), iso(m.get("issued")), iso(m.get("expires")),
                m.has("loader") && m.getAsJsonObject("loader").has("min") ? m.getAsJsonObject("loader").get("min").getAsString() : "",
                strings(m.getAsJsonArray("mc")), module, m.has("allow") ? strings(m.getAsJsonArray("allow")) : List.of(), hashed, List.copyOf(revoked),
                m.has("notes") ? strings(m.getAsJsonArray("notes")) : List.of(), natives(m));
        } catch (Refusal r) {
            throw r;
        } catch (RuntimeException e) {
            throw new Refusal(Refusal.Stage.MANIFEST, "malformed manifest: " + e, e);
        }
    }

    /** The loader's rules, in the order of the reference verifier; the first that fails refuses. */
    public void check(Client c) throws Refusal {
        if (seq < 1) throw fail("bad seq");
        if (expiresMs - issuedMs > MAX_VALID_MS || expiresMs <= issuedMs) throw fail("validity window is longer than 30 days");
        if (c.nowMs() >= expiresMs) throw fail("manifest expired");
        if (issuedMs > c.nowMs() + FUTURE_SKEW_MS) throw fail("manifest is from the future");
        if (seq <= c.lastSeq()) throw fail("seq " + seq + " is not newer than the last accepted " + c.lastSeq());
        if (revoked.contains(seq)) throw fail("seq " + seq + " is revoked");
        if (!mc.contains(c.mc())) throw fail("Minecraft " + c.mc() + " is not supported by this release");
        if (!loaderMin.isEmpty() && compare(c.loaderVersion(), loaderMin) < 0) throw fail("loader " + c.loaderVersion() + " is older than " + loaderMin);
        if (c.playerUuid() == null || !(allowHashed != null ? allowHashed.contains(c.playerUuid()) : allow.stream().anyMatch(a -> a.equalsIgnoreCase(c.playerUuid()))))
            throw fail("this account is not on the tester list");
        if (!URL.matcher(module.url()).matches()) throw fail("module url must be a plain file name");
        if (!HEX64.matcher(module.sha256()).matches() || module.size() <= 0) throw fail("bad module entry");
        if (natives != null) {
            if (natives.abi() != NATIVE_ABI) throw fail("natives abi " + natives.abi() + " needs a newer loader");
            for (NativeFile f : natives.files().values())
                if (!PLAIN_NAME.matcher(f.url()).matches() || !HEX64.matcher(f.sha256()).matches() || f.size() <= 0 || f.size() > MAX_NATIVE_BYTES) throw fail("bad natives entry");
        }
    }

    private static Refusal fail(String why) {
        return new Refusal(Refusal.Stage.MANIFEST, why);
    }

    static long integer(JsonElement e) throws Refusal {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw fail("not an integer");
        BigDecimal d = e.getAsBigDecimal();
        try {
            return d.longValueExact();
        } catch (ArithmeticException x) {
            throw fail("not an integer");
        }
    }

    private static long iso(JsonElement e) throws Refusal {
        String s = e.getAsString();
        if (!ISO.matcher(s).matches()) throw fail("bad timestamp " + s);
        return Instant.parse(s).toEpochMilli();
    }

    private static List<String> strings(com.google.gson.JsonArray a) {
        List<String> out = new ArrayList<>();
        for (JsonElement e : a) out.add(e.getAsString());
        return List.copyOf(out);
    }

    /** Dotted versions: numbers compare as numbers, other segments as text; segments are split at . + -. */
    public static int compare(String a, String b) {
        String[] x = a.split("[.+-]"), y = b.split("[.+-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String p = i < x.length ? x[i] : "0", q = i < y.length ? y[i] : "0";
            boolean np = p.chars().allMatch(Character::isDigit) && !p.isEmpty(), nq = q.chars().allMatch(Character::isDigit) && !q.isEmpty();
            int c = np && nq ? Long.compare(Long.parseLong(p), Long.parseLong(q)) : p.toLowerCase(Locale.ROOT).compareTo(q.toLowerCase(Locale.ROOT));
            if (c != 0) return c;
        }
        return 0;
    }
}
