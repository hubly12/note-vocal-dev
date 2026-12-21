package kr.noteblock.notevocal.dev;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/** The capability scan: the real module passes, and each forbidden API of the contract is found wherever it is referenced. */
class ModuleScannerTest {
    @Test
    void theRealModuleIsAccepted() throws Exception {
        ModuleJar jar = ModuleJar.read(Files.readAllBytes(Path.of(System.getProperty("notevocal.module.jar"))));
        assertEquals(List.of(), ModuleScanner.scan(jar.classes()));
        jar.scan();
        assertEquals("kr.noteblock.notevocal.client.VocalModule", jar.entryClass());
    }

    @Test
    void aSmallModuleWrittenAgainstTheApiIsAccepted() throws Exception {
        ModuleJar jar = ModuleJar.read(TestModules.module("0.0.1", "ok"));
        jar.scan();
    }

    /** A class with one method whose body is {@code invokestatic owner.name desc} (the scan reads bytecode; the class never runs). */
    private static Map<String, byte[]> callTo(String owner, String name, String desc) {
        ClassWriter w = new ClassWriter(0);
        w.visit(Opcodes.V25, Opcodes.ACC_PUBLIC, "kr/noteblock/notevocal/client/Bad", null, "java/lang/Object", null);
        var m = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "m", "()V", null, null);
        m.visitCode();
        m.visitMethodInsn(Opcodes.INVOKESTATIC, owner, name, desc, false);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        w.visitEnd();
        return Map.of("kr/noteblock/notevocal/client/Bad.class", w.toByteArray());
    }

    private static Map<String, byte[]> construct(String type) {
        ClassWriter w = new ClassWriter(0);
        w.visit(Opcodes.V25, Opcodes.ACC_PUBLIC, "kr/noteblock/notevocal/client/Bad", null, "java/lang/Object", null);
        var m = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "m", "()V", null, null);
        m.visitCode();
        m.visitTypeInsn(Opcodes.NEW, type);
        m.visitInsn(Opcodes.POP);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        w.visitEnd();
        return Map.of("kr/noteblock/notevocal/client/Bad.class", w.toByteArray());
    }

    static Stream<Arguments> forbidden() {
        return Stream.of(
            Arguments.of("java.io.File", construct("java/io/File")),
            Arguments.of("java.io.FileInputStream", construct("java/io/FileInputStream")),
            Arguments.of("java.io.RandomAccessFile", construct("java/io/RandomAccessFile")),
            Arguments.of("java.nio.file.Files", callTo("java/nio/file/Files", "exists", "(Ljava/nio/file/Path;[Ljava/nio/file/LinkOption;)Z")),
            Arguments.of("java.nio.channels", construct("java/nio/channels/FileChannel")),
            Arguments.of("java.net.URL", construct("java/net/URL")),
            Arguments.of("java.net.http", construct("java/net/http/HttpClient")),
            Arguments.of("java.net.Socket", construct("java/net/Socket")),
            Arguments.of("ProcessBuilder", construct("java/lang/ProcessBuilder")),
            Arguments.of("Runtime.exec", callTo("java/lang/Runtime", "exec", "(Ljava/lang/String;)V")),
            Arguments.of("System.load", callTo("java/lang/System", "load", "(Ljava/lang/String;)V")),
            Arguments.of("System.loadLibrary", callTo("java/lang/System", "loadLibrary", "(Ljava/lang/String;)V")),
            Arguments.of("java.lang.reflect", construct("java/lang/reflect/Method")),
            Arguments.of("Class.forName", callTo("java/lang/Class", "forName", "(Ljava/lang/String;)V")),
            Arguments.of("Class.getDeclaredMethod", callTo("java/lang/Class", "getDeclaredMethod", "()V")),
            Arguments.of("java.lang.invoke", callTo("java/lang/invoke/MethodHandles", "lookup", "()V")),
            Arguments.of("ClassLoader", construct("java/lang/ClassLoader")),
            Arguments.of("URLClassLoader", construct("java/net/URLClassLoader")),
            Arguments.of("Unsafe", callTo("sun/misc/Unsafe", "getUnsafe", "()V")),
            Arguments.of("jdk.internal", callTo("jdk/internal/misc/Unsafe", "getUnsafe", "()V")),
            Arguments.of("new Thread", construct("java/lang/Thread")),
            Arguments.of("Thread.ofPlatform", callTo("java/lang/Thread", "ofPlatform", "()V")),
            Arguments.of("Executors", callTo("java/util/concurrent/Executors", "newFixedThreadPool", "(I)V")),
            Arguments.of("CompletableFuture.supplyAsync", callTo("java/util/concurrent/CompletableFuture", "supplyAsync", "()V")),
            Arguments.of("java.lang.foreign", construct("java/lang/foreign/Arena")),
            Arguments.of("Fabric", callTo("net/fabricmc/loader/api/FabricLoader", "getInstance", "()V")),
            Arguments.of("Mixin", construct("org/spongepowered/asm/mixin/Mixin")),
            Arguments.of("the loader's platform", callTo("kr/noteblock/notevocal/platform/PlatformHost", "activate", "()V")),
            Arguments.of("the engine's native loader", callTo("kr/noteblock/notevocal/audio/NativeLoader", "load", "()V")),
            Arguments.of("the dev loader itself", callTo("kr/noteblock/notevocal/dev/DevChannel", "tick", "()V")),
            Arguments.of("a Minecraft package off the list", callTo("net/minecraft/server/MinecraftServer", "getServer", "()V")),
            Arguments.of("javax.sound", construct("javax/sound/sampled/AudioSystem")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("forbidden")
    void rejectsEachForbiddenApi(String what, Map<String, byte[]> classes) {
        List<String> found = ModuleScanner.scan(classes);
        assertFalse(found.isEmpty(), what + " was not found");
    }

    @Test
    void findsAForbiddenApiInADescriptorAndInALambda() throws Exception {
        // a field of a forbidden type, a method returning one, and a lambda that calls Files.exists
        Map<String, byte[]> classes = TestModules.compile(Map.of("kr.noteblock.notevocal.client.Sneaky", """
            package kr.noteblock.notevocal.client;
            public final class Sneaky {
                java.nio.file.Path field;
                Runnable r = () -> System.out.println(java.nio.file.Files.exists(java.nio.file.Path.of("x")));
            }
            """));
        List<String> found = ModuleScanner.scan(Map.of("kr/noteblock/notevocal/client/Sneaky.class", classes.get("kr.noteblock.notevocal.client.Sneaky")));
        assertTrue(found.stream().anyMatch(f -> f.contains("java.nio.file.Path")), found.toString());
        assertTrue(found.stream().anyMatch(f -> f.contains("java.nio.file.Files")), found.toString());
    }

    @Test
    void ordinaryLambdasStringConcatenationAndRecordsAreFine() throws Exception {
        Map<String, byte[]> classes = TestModules.compile(Map.of("kr.noteblock.notevocal.client.Fine", """
            package kr.noteblock.notevocal.client;
            import java.util.*;
            public final class Fine {
                record P(int a, String b) {}
                Object run(List<String> xs) {
                    var out = new ArrayList<String>();
                    xs.forEach(x -> out.add("v=" + x));
                    Thread.currentThread().interrupt();
                    return new P(out.size(), String.join(",", out));
                }
            }
            """));
        Map<String, byte[]> files = new java.util.HashMap<>();
        classes.forEach((k, v) -> files.put(k.replace('.', '/') + ".class", v));
        assertEquals(List.of(), ModuleScanner.scan(files));
    }

    @Test
    void aJarWithFilesAModuleMustNotCarryIsRefused() throws Exception {
        byte[] good = TestModules.compile(Map.of(TestModules.ENTRY, "package kr.noteblock.notevocal.client; public final class TestModule {}")).get(TestModules.ENTRY);
        for (String bad : new String[] {"fabric.mod.json", "notevocal.mixins.json", "natives/windows-x86_64/evil.dll", "kr/noteblock/notevocal/platform/Evil.class",
            "kr/noteblock/notevocal/dev/Evil.class", "../escape.class", "module-info.class"}) {
            byte[] jar = TestModules.jarOfClasses("1", TestModules.ENTRY, Map.of("kr/noteblock/notevocal/client/TestModule.class", good, bad, new byte[] {1}));
            Refusal r = assertThrows(Refusal.class, () -> ModuleJar.read(jar), bad);
            assertEquals(Refusal.Stage.SCAN, r.stage());
        }
    }
}
