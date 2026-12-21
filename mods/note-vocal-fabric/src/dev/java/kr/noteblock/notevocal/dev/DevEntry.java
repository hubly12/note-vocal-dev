package kr.noteblock.notevocal.dev;

import java.nio.file.Path;
import kr.noteblock.notevocal.platform.PlatformHost;
import kr.noteblock.notevocal.platform.VocalPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The dev loader mod: the platform (mixins, natives, keys, packets), then the dev channel, which fetches the signed module, verifies it and runs
 * it through the same {@code NoteVocalModule} API the release jar links statically.
 */
public final class DevEntry implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    private static DevChannel channel;
    private static boolean consentAsked, consentToasted;

    /**
     * Where the first-run question may open: on the title screen, on any other menu that replaced it (a launcher profile with a custom main menu never shows
     * the vanilla one), and once in a world when nothing else came; never over the loading splash or a connecting/loading screen.
     */
    private static boolean canAsk(Minecraft mc) {
        Screen s = mc.gui.screen();
        if (s == null) return mc.level != null && mc.player != null;
        if (mc.gui.overlay() != null) return false;
        if (s instanceof TitleScreen) return true;
        String n = s.getClass().getSimpleName();
        for (String transient_ : new String[] {"Loading", "Connect", "Progress", "Receiving", "GenericMessage", "GenericWaiting", "Download", "Reconfiguration", "Disconnect", "Pause"})
            if (n.contains(transient_)) return false;
        return true;
    }

    @Override
    public void onInitializeClient() {
        PlatformHost.init();
        FabricLoader fabric = FabricLoader.getInstance();
        String loaderVersion = fabric.getModContainer("notevocal-dev").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("0");
        String mc = fabric.getModContainer("minecraft").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("");
        Path dir = Origin.stateDir(fabric.getGameDir());
        ModuleRunnerHolder holder = new ModuleRunnerHolder();
        ModuleRunner runner = new ModuleRunner(DevEntry.class.getClassLoader(), PlatformHost::newHost, PlatformHost::activate, DevEntry::closeScreens,
            System::currentTimeMillis, () -> holder.channel);
        DevChannel ch = new DevChannel(dir, new HttpFetcher(Origin.BASE, Origin.allowPlainHttp()), Origin.pins(),
            () -> new DevChannel.ClientInfo(mc, loaderVersion, uuid()), System::currentTimeMillis, runner, DevEntry::toast, Origin::event);
        holder.channel = ch;
        channel = ch;
        ch.setNativeControl(PlatformHost.nativeControl());
        ch.setPollPeriod(Origin.pollMillis());
        Origin.configure(ch);
        if (Origin.autoConsent() && !ch.consent()) ch.setConsent(true);
        ch.startup();
        if (ch.consent()) ch.startPolling(0);
        ClientTickEvents.END_CLIENT_TICK.register(DevEntry::tick);
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(c -> ch.stopping());
        // the game server may say "look now": no URL and no code travel with it, the content is never read
        var hint = VocalPayload.type("dev_check");
        PayloadTypeRegistry.clientboundPlay().register(hint, VocalPayload.codec(hint));
        ClientPlayNetworking.registerGlobalReceiver(hint, (payload, context) -> ch.hint());
        LOG.info("NoteVocal dev loader {} on Minecraft {} (module: {})", loaderVersion, mc, ch.statusLine());
    }

    private static final class ModuleRunnerHolder {
        DevChannel channel;
    }

    static String uuid() {
        var id = Minecraft.getInstance().getUser().getProfileId();
        return id == null ? null : id.toString();
    }

    /** The loader's own screen (no module runs, or Mod Menu's button). */
    static Screen loaderScreen(Screen parent) {
        return new LoaderScreen(parent, channel, channel.facts().verifyUrl());
    }

    private static void tick(Minecraft mc) {
        Origin.tick(mc);
        DevChannel ch = channel;
        // with no module running there is no K menu: the loader answers the key itself
        if (ch.runningModule() == null && mc.gui.screen() == null && PlatformHost.menuKeyClicked()) mc.gui.setScreen(loaderScreen(null));
        if (!ch.consent()) {
            if (!consentToasted) {
                consentToasted = true;
                toast("K 키로 개발 채널 동의 화면을 열 수 있어요");
            }
            if (!consentAsked && canAsk(mc)) {
                consentAsked = true;
                mc.gui.setScreen(new ConsentScreen(mc.gui.screen(), ch, Origin.pins(), uuid()));
            }
            return;
        }
        ch.tick();
        if (ch.nativesAskPending() && !nativeAsked && mc.gui.screen() == null && mc.level != null) {
            nativeAsked = true;
            mc.gui.setScreen(new NativeConsentScreen(null, ch));
        } else if (!ch.nativesAskPending()) {
            nativeAsked = false;
        }
    }

    private static boolean nativeAsked;

    /** A module's screens are closed before the module stops: nothing of the old class loader stays on the screen. */
    private static void closeScreens(ClassLoader loader) {
        Minecraft mc = Minecraft.getInstance();
        Screen s = mc.gui.screen();
        if (s != null && s.getClass().getClassLoader() == loader) mc.gui.setScreen(null);
    }

    private static void toast(String message) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> SystemToast.add(mc.gui.toastManager(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION, Component.literal("노래 블록 개발 채널"), Component.literal(message)));
    }
}
