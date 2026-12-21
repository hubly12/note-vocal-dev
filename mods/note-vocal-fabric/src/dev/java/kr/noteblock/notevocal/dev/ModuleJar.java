package kr.noteblock.notevocal.dev;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** A module jar read into memory (nothing is extracted to disk), with its entries checked against what a module may contain. */
public final class ModuleJar {
    public static final long MAX_BYTES = 48L << 20;
    private static final int MAX_ENTRIES = 20_000;
    private final Map<String, byte[]> entries;
    private final String entry, version;

    private ModuleJar(Map<String, byte[]> entries, String entry, String version) {
        this.entries = entries;
        this.entry = entry;
        this.version = version;
    }

    /** Reads {@code jar}, refusing zip tricks and files a module must not carry (descriptors, mixins, natives, other mods' packages). */
    public static ModuleJar read(byte[] jar) throws Refusal {
        Map<String, byte[]> out = new LinkedHashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar), StandardCharsets.UTF_8)) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                String name = e.getName();
                if (e.isDirectory()) continue;
                if (out.size() >= MAX_ENTRIES) throw scan("too many entries");
                if (name.startsWith("/") || name.contains("..") || name.contains("\\") || name.indexOf(':') >= 0) throw scan("unsafe entry name " + name);
                if (!allowedName(name)) throw scan("entry not allowed in a module: " + name);
                byte[] bytes = readLimited(zip, MAX_BYTES - total);
                total += bytes.length;
                if (out.put(name, bytes) != null) throw scan("duplicate entry " + name);
            }
        } catch (IOException e) {
            throw new Refusal(Refusal.Stage.SCAN, "the module is not a readable jar: " + e.getMessage(), e);
        }
        byte[] props = out.get("META-INF/notevocal-module.properties");
        if (props == null) throw scan("META-INF/notevocal-module.properties is missing");
        Properties p = new Properties();
        try {
            p.load(new java.io.StringReader(new String(props, StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw scan("bad module properties");
        }
        String entry = p.getProperty("entry", ""), version = p.getProperty("version", "");
        if (!out.containsKey(entry.replace('.', '/') + ".class") || !entry.startsWith("kr.noteblock.notevocal.client.")) throw scan("module entry class is not in the jar: " + entry);
        return new ModuleJar(out, entry, version);
    }

    private static boolean allowedName(String n) {
        if (n.equals("META-INF/MANIFEST.MF") || n.equals("META-INF/notevocal-module.properties")) return true;
        if (n.endsWith(".class")) return ModuleClassLoader.ownPath(n);
        return n.startsWith("notevocal/") && !n.endsWith("/") && (n.endsWith(".txt") || n.endsWith(".gz") || n.endsWith(".json"));
    }

    private static byte[] readLimited(InputStream in, long limit) throws IOException, Refusal {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) {
            if (out.size() + n > limit) throw scan("the module is larger than " + (MAX_BYTES >> 20) + " MB unpacked");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static Refusal scan(String why) {
        return new Refusal(Refusal.Stage.SCAN, why);
    }

    /** Class files only, by entry name. */
    public Map<String, byte[]> classes() {
        Map<String, byte[]> c = new LinkedHashMap<>();
        entries.forEach((k, v) -> {
            if (k.endsWith(".class")) c.put(k, v);
        });
        return c;
    }

    Map<String, byte[]> entries() {
        return entries;
    }

    /** The implementation class of {@code NoteVocalModule}. */
    public String entryClass() {
        return entry;
    }

    /** The version the module's own descriptor claims (shown next to the manifest's). */
    public String version() {
        return version;
    }

    /** The capability scan; throws SCAN with the first findings. */
    public void scan() throws Refusal {
        var found = ModuleScanner.scan(classes());
        if (!found.isEmpty()) throw scan("the module uses what a module may not: " + String.join("; ", found.subList(0, Math.min(found.size(), 5))));
    }
}
