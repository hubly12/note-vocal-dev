package kr.noteblock.notevocal.dev;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * The capability scan of a module's bytecode: a module may only talk to the game through {@code kr.noteblock.notevocal.api} (and the engine
 * facade and Minecraft packages below), never to files, the network, processes, reflection, class loading, threads, natives, internals, or Fabric
 * and Mixin. Every type, field and method reference of every class is checked, including descriptors and lambda bootstrap arguments. A module
 * that fails is reported and never loaded.
 */
public final class ModuleScanner {
    /** Packages (exact, no sub-packages) a module may use besides the deny rules. */
    static final Set<String> ALLOWED_PACKAGES = Set.of(
        "java/lang", "java/util", "java/util/function", "java/util/regex", "java/util/stream", "java/util/zip", "java/util/concurrent",
        "java/util/concurrent/atomic", "java/util/concurrent/locks", "java/io", "java/nio", "java/nio/charset", "java/text", "java/time", "java/math",
        "java/lang/annotation", "java/lang/runtime", "com/google/gson", "com/google/gson/reflect", "org/slf4j", "org/joml", "it/unimi/dsi/fastutil/longs", "it/unimi/dsi/fastutil/ints",
        "com/mojang/blaze3d/vertex", "com/mojang/blaze3d/platform", "com/mojang/brigadier", "com/mojang/math",
        "kr/noteblock/notevocal/api", "kr/noteblock/notevocal/core", "kr/noteblock/notevocal/client", "kr/noteblock/notevocal/voice",
        "kr/noteblock/notevocal/engine", "kr/noteblock/notevocal/cache");
    /** Minecraft packages the feature uses (exact). */
    static final Set<String> MINECRAFT_PACKAGES = Set.of(
        "net/minecraft", "net/minecraft/client", "net/minecraft/client/gui", "net/minecraft/client/gui/components", "net/minecraft/client/gui/components/events",
        "net/minecraft/client/gui/screens", "net/minecraft/client/gui/narration", "net/minecraft/client/gui/navigation", "net/minecraft/client/gui/font",
        "net/minecraft/client/gui/layouts", "net/minecraft/client/input", "net/minecraft/client/multiplayer", "net/minecraft/client/player",
        "net/minecraft/client/renderer", "net/minecraft/client/renderer/state/level", "net/minecraft/client/resources/sounds",
        "net/minecraft/core", "net/minecraft/network/chat", "net/minecraft/resources", "net/minecraft/sounds", "net/minecraft/util",
        "net/minecraft/world", "net/minecraft/world/entity", "net/minecraft/world/level", "net/minecraft/world/level/block",
        "net/minecraft/world/level/block/state", "net/minecraft/world/level/block/state/properties", "net/minecraft/world/phys", "net/minecraft/network/chat/contents");

    private static final List<String> DENY_PREFIXES = List.of(
        "java/io/File", "java/io/RandomAccessFile", "java/nio/file/", "java/nio/channels/", "java/net/", "javax/", "java/lang/Process", "java/lang/reflect/",
        "java/lang/invoke/", "java/lang/ClassLoader", "java/lang/foreign/", "java/lang/Module", "java/lang/SecurityManager", "java/lang/Thread$",
        "java/lang/ThreadGroup", "java/lang/VirtualThread", "java/lang/StackWalker", "java/lang/ref/Cleaner", "java/security/", "sun/", "jdk/", "com/sun/",
        "java/awt/", "java/rmi/", "java/sql/", "java/util/ServiceLoader", "java/util/spi/", "java/util/Timer", "java/util/concurrent/Executor",
        "java/util/concurrent/ForkJoin", "java/util/concurrent/ThreadPool", "java/util/concurrent/ScheduledThread", "java/util/concurrent/ThreadFactory",
        "net/fabricmc/", "org/spongepowered/", "org/objectweb/", "com/terraformersmc/", "org/lwjgl/", "com/mojang/authlib/", "com/mojang/blaze3d/systems/",
        "net/minecraft/server/", "net/minecraft/client/server/", "net/minecraft/client/main/", "net/minecraft/client/resources/language/",
        "net/minecraft/client/User", "net/minecraft/client/Screenshot");
    private static final Set<String> THREAD_OK = Set.of("currentThread", "interrupted", "isInterrupted", "interrupt", "getName", "threadId", "sleep", "onSpinWait", "yield");
    private static final Set<String> BOOTSTRAPS = Set.of("java/lang/invoke/LambdaMetafactory", "java/lang/invoke/StringConcatFactory",
        "java/lang/runtime/ObjectMethods", "java/lang/runtime/SwitchBootstraps");
    private static final Set<String> CLASS_DENIED = Set.of("forName", "getDeclaredFields", "getDeclaredField", "getDeclaredMethods", "getDeclaredMethod",
        "getDeclaredConstructors", "getDeclaredConstructor", "getMethods", "getMethod", "getFields", "getField", "getConstructors", "getConstructor", "newInstance",
        "getClassLoader", "getProtectionDomain", "getModule", "getResource", "getNestHost", "getNestMembers", "getEnclosingMethod", "getRecordComponents",
        "getPermittedSubclasses", "arrayType", "componentType", "describeConstable", "getDeclaringClass", "getDeclaredClasses", "getClasses", "asSubclass");
    private static final Set<String> SYSTEM_DENIED = Set.of("load", "loadLibrary", "mapLibraryName", "exit", "getenv", "setProperty", "clearProperty", "setProperties",
        "setOut", "setErr", "setIn", "setSecurityManager", "getSecurityManager", "console", "inheritedChannel", "runFinalization", "getLogger");
    private static final Set<String> RUNTIME_DENIED = Set.of("exec", "load", "loadLibrary", "halt", "exit", "addShutdownHook", "removeShutdownHook");

    private ModuleScanner() {
    }

    /** The violations found in {@code classes} (class file name to bytes); empty when the module may load. */
    public static List<String> scan(Map<String, byte[]> classes) {
        List<String> found = new ArrayList<>();
        for (var e : new java.util.TreeMap<>(classes).entrySet()) {
            try {
                new ClassReader(e.getValue()).accept(new Scan(e.getKey(), found), ClassReader.SKIP_FRAMES);
            } catch (RuntimeException x) {
                found.add(e.getKey() + ": not readable bytecode (" + x + ")");
            }
            if (found.size() > 40) {
                found.add("... and more");
                break;
            }
        }
        return found;
    }

    /** Why a referenced class is not allowed, or null. */
    static String denyType(String internal) {
        // hashing is harmless and the cache keys need it; the rest of java.security (providers, class loaders, policies) is not
        if (internal.equals("java/security/MessageDigest") || internal.equals("java/security/NoSuchAlgorithmException")) return null;
        for (String p : DENY_PREFIXES) if (internal.startsWith(p)) return "forbidden API " + internal.replace('/', '.');
        int slash = internal.lastIndexOf('/');
        String pkg = slash < 0 ? "" : internal.substring(0, slash);
        if (ALLOWED_PACKAGES.contains(pkg) || MINECRAFT_PACKAGES.contains(pkg)) return null;
        return "package not on the module allow list: " + internal.replace('/', '.');
    }

    static String denyMember(String owner, String name, String desc) {
        if (owner.startsWith("[")) return null;
        switch (owner) {
            case "java/lang/Thread" -> {
                if (!THREAD_OK.contains(name)) return "thread creation or control: Thread." + name;
            }
            case "java/lang/Class" -> {
                if (CLASS_DENIED.contains(name)) return "reflection: Class." + name;
            }
            case "java/lang/System" -> {
                if (SYSTEM_DENIED.contains(name)) return "System." + name;
            }
            case "java/lang/Runtime" -> {
                if (RUNTIME_DENIED.contains(name)) return "Runtime." + name;
            }
            case "java/util/concurrent/CompletableFuture" -> {
                if (name.endsWith("Async") || name.equals("completeOnTimeout") || name.equals("orTimeout")) return "CompletableFuture." + name + " (runs on other threads)";
            }
            case "java/lang/Object" -> {
                if (name.equals("getClass")) return "reflection: Object.getClass";
            }
            default -> {
            }
        }
        return null;
    }

    private static class Scan extends ClassVisitor {
        private final String file;
        private final List<String> found;

        Scan(String file, List<String> found) {
            super(Opcodes.ASM9);
            this.file = file;
            this.found = found;
        }

        void report(String what) {
            if (!found.contains(file + ": " + what)) found.add(file + ": " + what);
        }

        void type(String internal, String where) {
            if (internal == null) return;
            while (internal.startsWith("[")) internal = internal.substring(1);
            if (internal.length() > 1 && internal.charAt(0) == 'L' && internal.endsWith(";")) internal = internal.substring(1, internal.length() - 1);
            if (internal.length() <= 1 && !internal.contains("/")) return; // a primitive
            String why = denyType(internal);
            if (why != null) report(why + " (" + where + ")");
        }

        void desc(String d, String where) {
            if (d == null) return;
            if (d.startsWith("(")) {
                for (Type t : Type.getArgumentTypes(d)) typeOf(t, where);
                typeOf(Type.getReturnType(d), where);
            } else {
                typeOf(Type.getType(d), where);
            }
        }

        void typeOf(Type t, String where) {
            if (t.getSort() == Type.ARRAY) t = t.getElementType();
            if (t.getSort() == Type.OBJECT) type(t.getInternalName(), where);
        }

        void member(String owner, String name, String desc, String where) {
            type(owner, where);
            desc(desc, where);
            String why = denyMember(owner, name, desc);
            if (why != null) report(why + " (" + where + ")");
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            if (superName != null) type(superName, "superclass");
            if (interfaces != null) for (String i : interfaces) type(i, "interface");
            if ("java/lang/Thread".equals(superName)) report("thread creation: extends Thread");
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            desc(descriptor, "field " + name);
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            desc(descriptor, "method " + name);
            if (exceptions != null) for (String e : exceptions) type(e, "throws");
            String m = name;
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitTypeInsn(int opcode, String t) {
                    type(t, m);
                    if (opcode == Opcodes.NEW && t.equals("java/lang/Thread")) report("thread creation: new Thread (" + m + ")");
                }

                @Override
                public void visitFieldInsn(int opcode, String owner, String n, String d) {
                    member(owner, n, d, m);
                }

                @Override
                public void visitMethodInsn(int opcode, String owner, String n, String d, boolean itf) {
                    member(owner, n, d, m);
                }

                @Override
                public void visitMultiANewArrayInsn(String d, int dims) {
                    desc(d, m);
                }

                @Override
                public void visitTryCatchBlock(org.objectweb.asm.Label s, org.objectweb.asm.Label e, org.objectweb.asm.Label h, String t) {
                    type(t, m);
                }

                @Override
                public void visitLdcInsn(Object v) {
                    constant(v, m);
                }

                @Override
                public void visitInvokeDynamicInsn(String n, String d, Handle bsm, Object... args) {
                    desc(d, m);
                    if (!BOOTSTRAPS.contains(bsm.getOwner())) {
                        report("bootstrap method not allowed: " + bsm.getOwner().replace('/', '.') + "." + bsm.getName() + " (" + m + ")");
                        return;
                    }
                    for (Object a : args) constant(a, m);
                }

                private void constant(Object v, String where) {
                    if (v instanceof Type t) {
                        if (t.getSort() == Type.METHOD) desc(t.getDescriptor(), where);
                        else typeOf(t, where);
                    } else if (v instanceof Handle h) {
                        member(h.getOwner(), h.getName(), h.getDesc(), where);
                    } else if (v instanceof ConstantDynamic) {
                        report("dynamic constant not allowed (" + where + ")");
                    }
                }
            };
        }
    }
}
