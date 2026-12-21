package kr.noteblock.notevocal.dev;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import javax.tools.StandardJavaFileManager;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.FileObject;
import javax.tools.JavaFileManager;

/** Real module jars for tests, compiled from source at test time against the API. */
final class TestModules {
    private TestModules() {
    }

    static final String ENTRY = "kr.noteblock.notevocal.client.TestModule";

    /**
     * A module that logs its start and stop into {@code notevocal-test.log} of the host's storage and hands a value over.
     * {@code behavior}: "ok", "flag" (start throws while the file notevocal-flag exists), "failStart" (start throws) or "errors" (every client tick throws).
     */
    static byte[] module(String version, String behavior) throws IOException {
        String src = """
            package kr.noteblock.notevocal.client;
            import kr.noteblock.notevocal.api.*;
            import java.util.*;
            public final class TestModule implements NoteVocalModule {
                static final String VERSION = "%V%", BEHAVIOR = "%B%";
                private ModuleHost host;
                public void start(ModuleHost host, Map<String, byte[]> state) {
                    this.host = host;
                    if (BEHAVIOR.equals("failStart")) throw new IllegalStateException("boom");
                    try {
                        if (BEHAVIOR.equals("flag") && host.storage().read("notevocal-flag") != null) throw new IllegalStateException("device busy");
                    } catch (java.io.IOException e) {
                        throw new RuntimeException(e);
                    }
                    log("start " + VERSION + " state=" + new String(state.getOrDefault("k", new byte[0])));
                    if (BEHAVIOR.equals("errors")) host.onClientTick(mc -> { throw new IllegalStateException("tick"); });
                }
                public Map<String, byte[]> stop() {
                    log("stop " + VERSION);
                    return Map.of("k", ("from " + VERSION).getBytes());
                }
                private void log(String line) {
                    try {
                        byte[] old = host.storage().read("notevocal-test.log");
                        String s = (old == null ? "" : new String(old)) + line + "\\n";
                        host.storage().write("notevocal-test.log", s.getBytes());
                    } catch (java.io.IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
            """.replace("%V%", version).replace("%B%", behavior);
        return jar(version, ENTRY, Map.of(ENTRY, src));
    }

    /** Compiles {@code sources} (class name to source) and packs them with the module descriptor. */
    static byte[] jar(String version, String entry, Map<String, String> sources) throws IOException {
        Map<String, byte[]> classes = compile(sources);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            put(zip, "META-INF/notevocal-module.properties", ("entry=" + entry + "\nversion=" + version + "\n").getBytes(StandardCharsets.UTF_8));
            for (var e : new TreeMap<>(classes).entrySet()) put(zip, e.getKey().replace('.', '/') + ".class", e.getValue());
        }
        return out.toByteArray();
    }

    static byte[] jarOfClasses(String version, String entry, Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            put(zip, "META-INF/notevocal-module.properties", ("entry=" + entry + "\nversion=" + version + "\n").getBytes(StandardCharsets.UTF_8));
            for (var e : files.entrySet()) put(zip, e.getKey(), e.getValue());
        }
        return out.toByteArray();
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    static Map<String, byte[]> compile(Map<String, String> sources) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Map<String, ByteArrayOutputStream> out = new TreeMap<>();
        StandardJavaFileManager std = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8);
        JavaFileManager fm = new ForwardingJavaFileManager<>(std) {
            @Override
            public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind, FileObject sibling) {
                return new SimpleJavaFileObject(URI.create("mem:///" + className.replace('.', '/') + ".class"), kind) {
                    @Override
                    public java.io.OutputStream openOutputStream() {
                        ByteArrayOutputStream b = new ByteArrayOutputStream();
                        out.put(className, b);
                        return b;
                    }
                };
            }
        };
        List<JavaFileObject> units = sources.entrySet().stream().map(e -> (JavaFileObject) new SimpleJavaFileObject(
            URI.create("mem:///" + e.getKey().replace('.', '/') + ".java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignore) {
                return e.getValue();
            }
        }).toList();
        var task = compiler.getTask(null, fm, null, List.of("-classpath", System.getProperty("java.class.path"), "--release", "25"), null, units);
        if (!task.call()) throw new IOException("test module did not compile");
        Map<String, byte[]> result = new TreeMap<>();
        out.forEach((k, v) -> result.put(k, v.toByteArray()));
        return result;
    }
}
