package kr.noteblock.notevocal.dev;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Defines a module's classes from the jar's bytes (parent: the loader's own loader, which sees the API, the engine and Minecraft). The module's
 * own packages are loaded here first so a new version never mixes with an old one; resources are served from the jar only. {@link #close()}
 * drops the bytes and refuses new class loads, so an old module cannot grow back after it is stopped.
 */
public final class ModuleClassLoader extends ClassLoader {
    static {
        registerAsParallelCapable();
    }

    private volatile Map<String, byte[]> entries;
    private final Map<String, Class<?>> defined = new HashMap<>();

    public ModuleClassLoader(ClassLoader parent, ModuleJar jar) {
        super("notevocal-module", parent);
        this.entries = jar.entries();
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c == null && ownPackage(name)) {
                Map<String, byte[]> e = entries;
                byte[] bytes = e == null ? null : e.get(name.replace('.', '/') + ".class");
                if (bytes != null) c = defineClass(name, bytes, 0, bytes.length);
                else if (e == null) throw new ClassNotFoundException(name + " (module closed)");
            }
            if (c == null) c = super.loadClass(name, false);
            if (resolve) resolveClass(c);
            return c;
        }
    }

    /** The packages a module is made of: the feature code and the engine logic (voices, mixer, cache); the loader has the rest. */
    static final String[] PACKAGES = {"core", "client", "voice", "engine", "cache"};

    private static boolean ownPackage(String name) {
        for (String p : PACKAGES) if (name.startsWith("kr.noteblock.notevocal." + p + ".")) return true;
        return false;
    }

    /** True for a class file path of a module package. */
    static boolean ownPath(String path) {
        for (String p : PACKAGES) if (path.startsWith("kr/noteblock/notevocal/" + p + "/")) return true;
        return false;
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        Map<String, byte[]> e = entries;
        byte[] b = e == null ? null : e.get(name.startsWith("/") ? name.substring(1) : name);
        return b == null ? null : new ByteArrayInputStream(b);
    }

    @Override
    public java.net.URL getResource(String name) {
        return null;
    }

    public void close() {
        entries = null;
    }
}
