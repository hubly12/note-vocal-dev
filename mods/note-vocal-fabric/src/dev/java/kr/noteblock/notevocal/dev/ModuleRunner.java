package kr.noteblock.notevocal.dev;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import kr.noteblock.notevocal.api.ModuleHost;
import kr.noteblock.notevocal.api.NoteVocalModule;
import kr.noteblock.notevocal.platform.ScopedHost;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs one module at a time on the client thread: start, stop, hand the state over, and fall back when the new one will not start or keeps
 * failing. The loader's own class loader is the module loader's parent.
 */
public final class ModuleRunner {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    /** More errors than this within {@link #WATCH_MS} of a start roll the module back. */
    static final int MAX_ERRORS = 3;
    static final long WATCH_MS = 60_000;

    /** What is running. */
    public static final class Running {
        final DevState.Slot slot;
        final NoteVocalModule module;
        final ModuleClassLoader loader;
        final ScopedHost host;
        final long startedMs;
        final AtomicInteger errors = new AtomicInteger();

        Running(DevState.Slot slot, NoteVocalModule module, ModuleClassLoader loader, ScopedHost host, long startedMs) {
            this.slot = slot;
            this.module = module;
            this.loader = loader;
            this.host = host;
            this.startedMs = startedMs;
        }

        public DevState.Slot slot() {
            return slot;
        }

        public ClassLoader loader() {
            return loader;
        }
    }

    private final ClassLoader parent;
    private final BiFunction<String, ModuleHost.DevPanel, ScopedHost> hosts;
    private final Consumer<ScopedHost> activate;
    private final Consumer<ClassLoader> closeScreens;
    private final java.util.function.LongSupplier clock;
    private final java.util.function.Supplier<ModuleHost.DevPanel> panel;
    private volatile Running running;
    private volatile boolean failing;
    private Map<String, byte[]> lastSnapshot = Map.of();

    /**
     * @param hosts creates the host of a module of the given version
     * @param activate makes a host the one the game's events go to (null: none)
     * @param closeScreens closes every screen defined by the given (module) class loader
     */
    public ModuleRunner(ClassLoader parent, BiFunction<String, ModuleHost.DevPanel, ScopedHost> hosts, Consumer<ScopedHost> activate,
                        Consumer<ClassLoader> closeScreens, java.util.function.LongSupplier clock, java.util.function.Supplier<ModuleHost.DevPanel> panel) {
        this.parent = parent;
        this.hosts = hosts;
        this.activate = activate;
        this.closeScreens = closeScreens;
        this.clock = clock;
        this.panel = panel;
    }

    public Running running() {
        return running;
    }

    /** True once the running module crossed the error limit inside its watch window. */
    public boolean failing() {
        return failing;
    }

    /** Stops the running module (closing its screens first) and returns what it handed over; the module is gone afterwards. */
    public Map<String, byte[]> stop() {
        Running r = running;
        if (r == null) return Map.of();
        running = null;
        failing = false;
        Map<String, byte[]> snapshot;
        try {
            closeScreens.accept(r.loader);
            snapshot = r.module.stop();
            if (snapshot == null) snapshot = Map.of();
        } catch (RuntimeException | LinkageError e) {
            LOG.warn("NoteVocal module {} did not stop cleanly; the state before it is used instead", r.slot.version, e);
            snapshot = lastSnapshot;
        }
        activate.accept(null);
        r.host.close();
        r.loader.close();
        lastSnapshot = snapshot;
        return snapshot;
    }

    /**
     * Starts {@code jar} as {@code slot} with {@code state}. On failure nothing is left running and a START refusal is thrown.
     */
    public void start(DevState.Slot slot, byte[] jar, Map<String, byte[]> state) throws Refusal {
        ModuleJar module = ModuleJar.read(jar);
        module.scan();
        ModuleClassLoader loader = new ModuleClassLoader(parent, module);
        ScopedHost host = hosts.apply(slot.version, panel.get());
        try {
            Class<?> c = loader.loadClass(module.entryClass());
            NoteVocalModule m = (NoteVocalModule) c.getDeclaredConstructor().newInstance();
            Running r = new Running(slot, m, loader, host, clock.getAsLong());
            host.onError(() -> {
                if (r.errors.incrementAndGet() > MAX_ERRORS && clock.getAsLong() - r.startedMs <= WATCH_MS) failing = true;
            });
            m.start(host, state);
            running = r;
            activate.accept(host);
        } catch (Throwable t) {
            host.close();
            loader.close();
            activate.accept(null);
            running = null;
            throw new Refusal(Refusal.Stage.START, "the module " + slot.version + " did not start: " + t, t);
        }
    }
}
