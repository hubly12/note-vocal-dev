package kr.noteblock.notevocal.release;

import java.util.Map;
import kr.noteblock.notevocal.api.NoteVocalModule;
import kr.noteblock.notevocal.client.VocalModule;
import kr.noteblock.notevocal.platform.PlatformHost;
import kr.noteblock.notevocal.platform.ScopedHost;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/**
 * The release jar's entry: the platform and the feature module are linked statically, the module is the one in this jar and never
 * changes. (The dev loader starts a downloaded module through the same {@code NoteVocalModule} API.)
 */
public final class ReleaseEntry implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        PlatformHost.init();
        String version = FabricLoader.getInstance().getModContainer("notevocal").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("0");
        ScopedHost host = PlatformHost.newHost(version, null);
        NoteVocalModule module = new VocalModule();
        module.start(host, Map.of());
        PlatformHost.activate(host);
        try {
            // development self-checks (runVocalCheck); not part of any jar
            Class.forName("kr.noteblock.notevocal.client.CheckRun").getDeclaredMethod("init").invoke(null);
        } catch (ClassNotFoundException release) {
            // release jar
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
