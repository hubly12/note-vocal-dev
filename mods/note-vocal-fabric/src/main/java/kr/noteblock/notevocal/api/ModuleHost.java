package kr.noteblock.notevocal.api;

import com.mojang.blaze3d.vertex.PoseStack;
import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;

/**
 * What the loader gives a module: game events, the five keys, the notevocal packet channels, client commands, a small file store,
 * and the audio engine (which lives in the loader and survives module changes: {@code kr.noteblock.notevocal.audio.VocalAudio}).
 * Registrations belong to this host object and are dropped when the module stops. All callbacks run on the client thread, except
 * where noted.
 */
public interface ModuleHost {
    /** The version of the code the player runs: the mod's version in the release jar, the module's in the dev channel. */
    String version();

    /** The dev channel's panel (status, switches), or null in the release jar. */
    DevPanel devPanel();

    /** The native voices, the audio device and the cache folder; the loader owns all of them and they outlive this module. */
    AudioHost audio();

    // ----- events

    /** End of every client tick. */
    void onClientTick(Consumer<Minecraft> listener);

    /** Joined a world or server (the connection is up). */
    void onJoin(Consumer<Minecraft> listener);

    /** Left the world or server. */
    void onDisconnect(Runnable listener);

    /** The game is closing. */
    void onStopping(Runnable listener);

    /** A right click on a block with the main hand (client side); the result is passed to the game. */
    void onUseBlock(BlockInteraction listener);

    /** A left click on a block with the main hand (client side). */
    void onAttackBlock(BlockInteraction listener);

    /** Every frame while the world is collected for rendering. */
    void onWorldRender(Consumer<WorldRender> listener);

    /** Every sound the game starts; the listener returns true to cancel it. May run on any thread the sound engine plays from. */
    void onSound(SoundListener listener);

    // ----- keys, commands

    /** One of the mod's keys: {@code menu}, {@code skip}, {@code back}, {@code merge}, {@code hold}. */
    Key key(String id);

    /** Registers a client command tree under every name in {@code roots}; the tree's handlers are looked up at run time, so it follows module changes. */
    void registerCommand(List<String> roots, ClientCommand tree);

    // ----- packets

    /** Sends one message on {@code notevocal:<channel>} (hello, query, edit, voice_edit, voice_delete). */
    void send(String channel, byte[] data);

    /** Receives {@code notevocal:<channel>} (hello, voices, sing, blocks, result, cleared); the bytes are the payload after the channel id. */
    void onPacket(String channel, Consumer<byte[]> handler);

    // ----- files

    /** Files in the game's config folder, only names that start with {@code notevocal} (sub-folders one level deep). */
    Storage storage();

    @FunctionalInterface
    interface BlockInteraction {
        InteractionResult interact(BlockPos pos);
    }

    @FunctionalInterface
    interface SoundListener {
        /** {@code pitch} is the pitch factor the sound was created with (a note block's 2^((note-12)/12)). */
        boolean onSound(SoundInstance sound, float pitch);
    }

    interface WorldRender {
        Vec3 cameraPos();

        PoseStack poseStack();

        SubmitNodeCollector collector();

        net.minecraft.client.renderer.state.level.CameraRenderState cameraState();
    }

    interface Key {
        /** True once per press since the last call. */
        boolean consumeClick();

        /** The key as the player has bound it. */
        String label();
    }

    interface Feedback {
        void send(Component message);
    }

    @FunctionalInterface
    interface CommandRun {
        int run(Feedback feedback);
    }

    /**
     * One literal of a client command. {@code forward} makes the literal (and anything typed after it) fall through to the server, like
     * a command the client does not know.
     */
    record ClientCommand(String name, CommandRun run, boolean forward, List<ClientCommand> children) {
        public ClientCommand(String name, CommandRun run, ClientCommand... children) {
            this(name, run, false, List.of(children));
        }

        public static ClientCommand forwarded(String name) {
            return new ClientCommand(name, null, true, List.of());
        }
    }

    interface Storage {
        /** The file's bytes, or null when there is none. */
        byte [] read(String name) throws IOException;

        /** Writes the whole file at once (a crash leaves the old one) and creates the folder. */
        void write(String name, byte[] data) throws IOException;

        /** The file names (not paths) in a folder, sorted; empty when the folder does not exist. */
        List<String> list(String folder) throws IOException;
    }

    /**
     * What the dev channel is and does, for the module's "공개 정보" screen. Everything comes from the loader's own constants and state, so the screen
     * cannot say something the loader does not do. Empty strings / 0 where unknown (no module running, no source in the manifest).
     */
    record DevFacts(String origin, List<String> files, long pollSeconds, String userAgent, String stateFolder, String verifyUrl, String version, int seq,
                    String sha256, String sourceRepo, String sourceCommit) {
    }

    /** The native sound engine in use: empty version and hash for the one inside the loader; {@code choice} 0 not asked, 1 updates taken, 2 declined. */
    record NativeFacts(String version, String sha256, int choice) {
    }

    /** What the dev channel shows in the module's menu. Null in the release jar. */
    interface DevPanel {
        /** The native engine in use and the player's choice about signed native updates (loader 0.3.0; older loaders throw a LinkageError). */
        NativeFacts nativeFacts();

        /** Takes or declines signed native updates (declining goes back to the engine inside the loader). */
        void setNatives(boolean on);

        /** The loader's facts for the "공개 정보" screen. A loader older than 0.2.1 does not have this method (the module catches the LinkageError). */
        DevFacts facts();

        /** One line: module version, manifest seq, short hash, last result. */
        String statusLine();

        boolean autoApply();

        void setAutoApply(boolean on);

        boolean canRollback();

        /** Goes back to the previous module (the one before the current). */
        void rollback();

        /** Asks the channel now (rate limited). */
        void checkNow();
    }
}
