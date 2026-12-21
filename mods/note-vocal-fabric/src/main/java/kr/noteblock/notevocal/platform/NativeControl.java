package kr.noteblock.notevocal.platform;

import java.nio.file.Path;

/**
 * What the dev channel needs of the sound engine to replace the native library while the game runs. The calls come with no module running (the channel stops
 * the module first, which fades its voices out and gives them back) and on the client thread.
 */
public interface NativeControl {
    /**
     * Loads the library at {@code file}, runs its self-test and puts it in use. Returns null when it is in use now, else why not; the library in use before stays
     * in use then.
     */
    String swapTo(Path file);

    /** Back to the engine inside the loader (never fails). */
    void useBuiltIn();

    /** True while the engine inside the loader is in use. */
    boolean builtInInUse();
}
