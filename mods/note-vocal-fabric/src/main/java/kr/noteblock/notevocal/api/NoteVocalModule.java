package kr.noteblock.notevocal.api;

import java.util.Map;

/**
 * The feature code of NoteVocal (screens, sheet, session logic, net handlers, lyric logic). The release jar links one statically; the
 * dev loader loads one from a signed module jar. A module has no mixins and no natives: everything it needs from the game it asks
 * {@link ModuleHost}, and everything it registers there goes away with {@link #stop()}.
 *
 * <p>A module jar names its implementation in {@code META-INF/notevocal-module.properties} ({@code entry=<class>},
 * {@code version=<module version>}).
 */
public interface NoteVocalModule {
    /**
     * Starts the module on the client thread.
     *
     * @param state what the previous module's {@link #stop()} returned (empty on the first start); unknown keys are ignored
     */
    void start(ModuleHost host, Map<String, byte[]> state);

    /** Stops the module on the client thread (no screen of it is open any more) and returns the state the next module starts with. */
    Map<String, byte[]> stop();
}
