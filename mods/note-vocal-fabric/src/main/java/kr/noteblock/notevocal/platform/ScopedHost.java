package kr.noteblock.notevocal.platform;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import kr.noteblock.notevocal.api.AudioHost;
import kr.noteblock.notevocal.api.ModuleHost;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link ModuleHost} of one module instance. Everything the module registers lands in this object's lists; {@link PlatformHost}
 * forwards the game's events to the active one, so dropping the host (or {@link #close()}) unregisters the whole module at once.
 * An exception a module callback throws is logged, counted and never reaches the game.
 */
public final class ScopedHost implements ModuleHost {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    private final String version;
    private final DevPanel panel;
    private final Storage storage;
    private volatile boolean closed;
    private final AtomicInteger errors = new AtomicInteger();
    private volatile Runnable onError = () -> {
    };
    private final List<Consumer<Minecraft>> ticks = new CopyOnWriteArrayList<>(), joins = new CopyOnWriteArrayList<>();
    private final List<Runnable> disconnects = new CopyOnWriteArrayList<>(), stoppings = new CopyOnWriteArrayList<>();
    private final List<BlockInteraction> uses = new CopyOnWriteArrayList<>(), attacks = new CopyOnWriteArrayList<>();
    private final List<Consumer<WorldRender>> renders = new CopyOnWriteArrayList<>();
    private final List<SoundListener> sounds = new CopyOnWriteArrayList<>();
    private final Map<String, Consumer<byte[]>> packets = new HashMap<>();
    private volatile List<String> commandRoots = List.of();
    private volatile ClientCommand commands;

    /** A host with its own file store; {@link PlatformHost#newHost} is the one for the running game. */
    public static ScopedHost create(String version, DevPanel panel, Storage storage) {
        return new ScopedHost(version, panel, storage, null);
    }

    ScopedHost(String version, DevPanel panel, Storage storage, AudioHost audio) {
        this.version = version;
        this.panel = panel;
        this.storage = storage;
        this.audio = audio;
    }

    private final AudioHost audio;

    @Override
    public AudioHost audio() {
        return audio;
    }

    /** Called (once) for every exception a callback of this module throws; the dev channel counts them for its rollback rule. */
    public void onError(Runnable listener) {
        onError = listener;
    }

    public int errors() {
        return errors.get();
    }

    /** After this no event reaches the module. */
    public void close() {
        closed = true;
        ticks.clear();
        joins.clear();
        disconnects.clear();
        stoppings.clear();
        uses.clear();
        attacks.clear();
        renders.clear();
        sounds.clear();
        synchronized (packets) {
            packets.clear();
        }
        commands = null;
    }

    boolean closed() {
        return closed;
    }

    private void failed(String what, Throwable t) {
        errors.incrementAndGet();
        LOG.warn("NoteVocal module {} failed in {}", version, what, t);
        try {
            onError.run();
        } catch (RuntimeException e) {
            LOG.warn("NoteVocal error listener failed", e);
        }
    }

    // ----- dispatch (from PlatformHost)

    public void tick(Minecraft mc) {
        for (var l : ticks) {
            try {
                l.accept(mc);
            } catch (RuntimeException | LinkageError e) {
                failed("tick", e);
            }
        }
    }

    void join(Minecraft mc) {
        for (var l : joins) {
            try {
                l.accept(mc);
            } catch (RuntimeException | LinkageError e) {
                failed("join", e);
            }
        }
    }

    void disconnect() {
        for (var l : disconnects) {
            try {
                l.run();
            } catch (RuntimeException | LinkageError e) {
                failed("disconnect", e);
            }
        }
    }

    void stopping() {
        for (var l : stoppings) {
            try {
                l.run();
            } catch (RuntimeException | LinkageError e) {
                failed("stopping", e);
            }
        }
    }

    InteractionResult use(BlockPos pos, boolean attack) {
        for (var l : attack ? attacks : uses) {
            try {
                InteractionResult r = l.interact(pos);
                if (r != InteractionResult.PASS) return r;
            } catch (RuntimeException | LinkageError e) {
                failed(attack ? "attack" : "use", e);
            }
        }
        return InteractionResult.PASS;
    }

    void render(WorldRender context) {
        for (var l : renders) {
            try {
                l.accept(context);
            } catch (RuntimeException | LinkageError e) {
                failed("render", e);
            }
        }
    }

    boolean sound(SoundInstance sound, float pitch) {
        for (var l : sounds) {
            try {
                if (l.onSound(sound, pitch)) return true;
            } catch (RuntimeException | LinkageError e) {
                failed("sound", e);
            }
        }
        return false;
    }

    void packet(String channel, byte[] data) {
        Consumer<byte[]> handler;
        synchronized (packets) {
            handler = packets.get(channel);
        }
        if (handler == null) return;
        try {
            handler.accept(data);
        } catch (RuntimeException | LinkageError e) {
            failed("packet " + channel, e);
        }
    }

    List<String> commandRoots() {
        return commandRoots;
    }

    ClientCommand commandTree() {
        return commands;
    }

    /** The command at {@code path} below the root, or null. */
    ClientCommand command(List<String> path) {
        ClientCommand at = commands;
        for (String name : path) {
            if (at == null) return null;
            ClientCommand next = null;
            for (ClientCommand c : at.children()) if (c.name().equals(name)) next = c;
            at = next;
        }
        return at;
    }

    int run(List<String> path, Feedback feedback) {
        ClientCommand c = command(path);
        if (c == null || c.run() == null) return 0;
        try {
            return c.run().run(feedback);
        } catch (RuntimeException | LinkageError e) {
            failed("command " + path, e);
            return 0;
        }
    }

    // ----- ModuleHost

    @Override
    public String version() {
        return version;
    }

    @Override
    public DevPanel devPanel() {
        return panel;
    }

    @Override
    public void onClientTick(Consumer<Minecraft> listener) {
        ticks.add(listener);
    }

    @Override
    public void onJoin(Consumer<Minecraft> listener) {
        joins.add(listener);
    }

    @Override
    public void onDisconnect(Runnable listener) {
        disconnects.add(listener);
    }

    @Override
    public void onStopping(Runnable listener) {
        stoppings.add(listener);
    }

    @Override
    public void onUseBlock(BlockInteraction listener) {
        uses.add(listener);
    }

    @Override
    public void onAttackBlock(BlockInteraction listener) {
        attacks.add(listener);
    }

    @Override
    public void onWorldRender(Consumer<WorldRender> listener) {
        renders.add(listener);
    }

    @Override
    public void onSound(SoundListener listener) {
        sounds.add(listener);
    }

    @Override
    public Key key(String id) {
        return PlatformHost.key(id);
    }

    @Override
    public void registerCommand(List<String> roots, ClientCommand tree) {
        commandRoots = List.copyOf(roots);
        commands = tree;
    }

    @Override
    public void send(String channel, byte[] data) {
        PlatformHost.send(channel, data);
    }

    @Override
    public void onPacket(String channel, Consumer<byte[]> handler) {
        synchronized (packets) {
            packets.put(channel, handler);
        }
    }

    @Override
    public Storage storage() {
        return storage;
    }
}
