package kr.noteblock.notevocal.platform;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import kr.noteblock.notevocal.api.ModuleHost;
import kr.noteblock.notevocal.audio.AudioCore;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The part of NoteVocal that is wired into the game once and never changes: the mixins' entry, Fabric events, keys, payload
 * registration, the command dispatcher and the native audio engine. Whatever module is active ({@link #activate}) gets the events
 * through its {@link ScopedHost}. Same code in the release jar and in the dev loader.
 */
public final class PlatformHost {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    private static final String[] KEY_IDS = {"menu", "skip", "back", "merge", "hold"};
    private static final int[] KEY_CODES = {InputConstants.KEY_K, InputConstants.KEY_LBRACKET, InputConstants.KEY_RBRACKET,
        InputConstants.KEY_SEMICOLON, InputConstants.KEY_APOSTROPHE};
    private static final Map<String, KeyMapping> KEYS = new HashMap<>();
    private static final Map<String, net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<VocalPayload>> OUT = new HashMap<>();
    private static volatile ScopedHost current;
    private static boolean initialized;
    private static AudioCore audio;
    private static kr.noteblock.notevocal.audio.NativeBackend builtIn;
    private static kr.noteblock.notevocal.audio.NativeLibrary downloaded;

    /** True once per press of the menu key: for the loader's own screen, when no module is there to answer it. */
    public static boolean menuKeyClicked() {
        KeyMapping k = KEYS.get("menu");
        return k != null && k.consumeClick();
    }

    /** The native engine swap for the dev channel. */
    public static NativeControl nativeControl() {
        return new NativeControl() {
            @Override
            public synchronized String swapTo(java.nio.file.Path file) {
                kr.noteblock.notevocal.audio.NativeLibrary lib;
                try {
                    lib = kr.noteblock.notevocal.audio.NativeLibrary.open(file, true);
                } catch (Throwable t) {
                    return "the library did not load: " + t;
                }
                String bad = lib.selfTest();
                if (bad != null) {
                    lib.close();
                    return bad;
                }
                var old = audio.swapBackend(lib);
                if (old == downloaded && downloaded != null) downloaded.close();
                downloaded = lib;
                return null;
            }

            @Override
            public synchronized void useBuiltIn() {
                var old = audio.swapBackend(builtIn);
                if (old == downloaded && downloaded != null) downloaded.close();
                downloaded = null;
            }

            @Override
            public boolean builtInInUse() {
                return downloaded == null;
            }
        };
    }

    /** The menu key's mapping (the test build presses it through the game's click counter). */
    public static KeyMapping menuKey() {
        return KEYS.get("menu");
    }

    private PlatformHost() {
    }

    /** Registers everything with the game; once. The native engine is loaded here (a failure keeps the mod inert and is shown by the module). */
    public static synchronized void init() {
        if (initialized) return;
        initialized = true;
        audio = AudioCore.forGame(FabricLoader.getInstance().getGameDir(), PlatformHost.class.getClassLoader());
        builtIn = audio.backend();
        registerPackets();
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("notevocal", "main"));
        for (int i = 0; i < KEY_IDS.length; i++)
            KEYS.put(KEY_IDS[i], KeyMappingHelper.registerKeyMapping(new KeyMapping("key.notevocal." + KEY_IDS[i], KEY_CODES[i], category)));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            ScopedHost h = current;
            if (h != null) h.join(client);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ScopedHost h = current;
            if (h != null) h.disconnect();
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            ScopedHost h = current;
            if (h != null) h.stopping();
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            ScopedHost h = current;
            if (h != null) h.tick(mc);
        });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            ScopedHost h = current;
            return h != null && level.isClientSide() && hand == InteractionHand.MAIN_HAND ? h.use(hit.getBlockPos(), false) : InteractionResult.PASS;
        });
        AttackBlockCallback.EVENT.register((player, level, hand, pos, direction) -> {
            ScopedHost h = current;
            return h != null && level.isClientSide() && hand == InteractionHand.MAIN_HAND ? h.use(pos, true) : InteractionResult.PASS;
        });
        LevelHook.register(context -> {
            ScopedHost h = current;
            if (h != null) h.render(new LevelHook.Render(context));
        });
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            ScopedHost h = current;
            if (h == null || h.commandTree() == null) return;
            for (String root : h.commandRoots()) dispatcher.register(build(root, h.commandTree(), new ArrayList<>(), true));
        });
    }

    private static void registerPackets() {
        var serverbound = List.of(VocalPayload.HELLO, VocalPayload.QUERY, VocalPayload.EDIT, VocalPayload.VOICE_EDIT, VocalPayload.VOICE_DELETE);
        var clientbound = List.of(VocalPayload.HELLO, VocalPayload.VOICES, VocalPayload.SING, VocalPayload.BLOCKS, VocalPayload.RESULT, VocalPayload.CLEARED);
        for (var t : serverbound) {
            PayloadTypeRegistry.serverboundPlay().register(t, VocalPayload.codec(t));
            OUT.put(t.id().getPath(), t);
        }
        for (var t : clientbound) {
            PayloadTypeRegistry.clientboundPlay().register(t, VocalPayload.codec(t));
            String channel = t.id().getPath();
            ClientPlayNetworking.registerGlobalReceiver(t, (p, c) -> {
                ScopedHost h = current;
                if (h != null) h.packet(channel, p.data());
            });
        }
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> build(String name, ModuleHost.ClientCommand c, List<String> path, boolean root) {
        LiteralArgumentBuilder<FabricClientCommandSource> b = ClientCommands.literal(name);
        if (c.forward()) {
            // A client command that throws "unknown command" is passed on to the server by Fabric
            b.executes(x -> unknown());
            b.then(ClientCommands.argument("args", StringArgumentType.greedyString()).executes(x -> unknown()));
        } else if (c.run() != null) {
            List<String> at = List.copyOf(path);
            b.executes(ctx -> {
                ScopedHost h = current;
                return h == null ? 0 : h.run(at, message -> ctx.getSource().sendFeedback(message));
            });
        }
        for (ModuleHost.ClientCommand child : c.children()) {
            List<String> next = new ArrayList<>(path);
            next.add(child.name());
            b.then(build(child.name(), child, next, false));
        }
        return b;
    }

    private static int unknown() throws CommandSyntaxException {
        throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create();
    }

    // ----- hosts

    /** A new host for a module about to start; it receives no events until {@link #activate}. */
    public static ScopedHost newHost(String version, ModuleHost.DevPanel panel) {
        return new ScopedHost(version, panel, new ConfigStorage(FabricLoader.getInstance().getConfigDir()), audio);
    }

    /** Makes {@code host} the one the game's events go to (null: none). */
    public static void activate(ScopedHost host) {
        current = host;
    }

    public static ScopedHost current() {
        return current;
    }

    static ModuleHost.Key key(String id) {
        KeyMapping k = KEYS.get(id);
        if (k == null) throw new IllegalArgumentException("no such key: " + id);
        return new ModuleHost.Key() {
            @Override
            public boolean consumeClick() {
                return k.consumeClick();
            }

            @Override
            public String label() {
                return k.getTranslatedKeyMessage().getString();
            }
        };
    }

    static void send(String channel, byte[] data) {
        var type = OUT.get(channel);
        if (type == null) throw new IllegalArgumentException("no such channel: " + channel);
        ClientPlayNetworking.send(new VocalPayload(type, data));
    }

    /** Called by the sound mixin for every sound the engine starts; true cancels it. */
    public static boolean onSound(SoundInstance sound, float pitch) {
        ScopedHost h = current;
        if (h == null) return false;
        try {
            return h.sound(sound, pitch);
        } catch (RuntimeException e) {
            LOG.warn("NoteVocal sound hook failed", e);
            return false;
        }
    }
}
