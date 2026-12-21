package kr.noteblock.notevocal.platform;

import com.mojang.blaze3d.vertex.PoseStack;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.rendering.v1.level.AbstractLevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.renderer.SubmitNodeCollector;

/**
 * Fabric API's {@code COLLECT_SUBMITS} hands out a {@code LevelRenderContext} on Minecraft 26.3 and a
 * {@code LevelSubmitContext} on 26.4 (same callback interface, same methods, other type name). One jar serves both, so
 * the callback is a proxy of that interface and the two context methods used here are bound to whichever type this
 * game has. Everything else comes from {@link AbstractLevelRenderContext}, the same on both.
 */
public final class LevelHook {
    private static final MethodHandle POSE_STACK, COLLECTOR;

    static {
        try {
            Class<?> context = Arrays.stream(LevelRenderEvents.CollectSubmits.class.getMethods())
                .filter(m -> m.getName().equals("collectSubmits")).findFirst().orElseThrow().getParameterTypes()[0];
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            POSE_STACK = lookup.findVirtual(context, "poseStack", MethodType.methodType(PoseStack.class));
            COLLECTOR = lookup.findVirtual(context, "submitNodeCollector", MethodType.methodType(SubmitNodeCollector.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private LevelHook() {
    }

    static void register(Consumer<AbstractLevelRenderContext> callback) {
        LevelRenderEvents.CollectSubmits hook = (LevelRenderEvents.CollectSubmits) Proxy.newProxyInstance(
            LevelRenderEvents.CollectSubmits.class.getClassLoader(), new Class<?>[]{LevelRenderEvents.CollectSubmits.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "collectSubmits" -> {
                    callback.accept((AbstractLevelRenderContext) args[0]);
                    yield null;
                }
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> "LevelHook";
            });
        LevelRenderEvents.COLLECT_SUBMITS.register(hook);
    }

    static PoseStack poseStack(AbstractLevelRenderContext context) {
        try {
            return (PoseStack) POSE_STACK.invoke(context);
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    static SubmitNodeCollector collector(AbstractLevelRenderContext context) {
        try {
            return (SubmitNodeCollector) COLLECTOR.invoke(context);
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /** The render context as the module sees it. */
    static final class Render implements kr.noteblock.notevocal.api.ModuleHost.WorldRender {
        private final AbstractLevelRenderContext context;

        Render(AbstractLevelRenderContext context) {
            this.context = context;
        }

        @Override
        public net.minecraft.world.phys.Vec3 cameraPos() {
            return context.levelState().cameraRenderState.pos;
        }

        @Override
        public net.minecraft.client.renderer.state.level.CameraRenderState cameraState() {
            return context.levelState().cameraRenderState;
        }

        @Override
        public PoseStack poseStack() {
            return LevelHook.poseStack(context);
        }

        @Override
        public SubmitNodeCollector collector() {
            return LevelHook.collector(context);
        }
    }
}
