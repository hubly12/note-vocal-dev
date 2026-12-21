package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.voice.VocalData;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.List;
import kr.noteblock.notevocal.api.ModuleHost.WorldRender;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * Draws the syllable above vocal blocks: yellow while the block sings it, aqua for a pending edit, white for what the server has,
 * red for a pending clear. Far labels are drawn larger so that they stay readable from a camera that stands back.
 */
final class LabelRenderer {
    /** Labels farther than this from the view are not drawn. A NoteCamera shot stands up to 40 blocks from what it frames. */
    static final double RANGE = 72;
    /** Labels get larger with the distance beyond this, so they keep about the same size on the screen. */
    private static final double FULL_SIZE_UNTIL = 12;
    private static final int MAX = 160;
    private static final int FULL_BRIGHT = 0xF000F0;

    /** What the last frame did (the development checks read them): labels drawn, known blocks within range, nearest known block. */
    static volatile int lastDrawn, lastInRange, lastKnown, lastWithin28, lastSinging;
    static volatile double lastNearest = Double.NaN;
    static volatile String lastView = "";

    private LabelRenderer() {
    }

    static boolean wanted(Minecraft mc) {
        return VocalState.helloed && (VocalSettings.labelsAlways || SongSession.active() || SessionController.picking()
            || !VocalState.pending.isEmpty() || mc.gui.screen() instanceof VScreen);
    }

    static void render(WorldRender context) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !wanted(mc)) return;
        Vec3 camera = context.cameraPos();
        PoseStack pose = context.poseStack();
        SubmitNodeCollector collector = context.collector();
        List<long[]> near = new ArrayList<>();
        collect(near, VocalState.blocks.keySet(), camera);
        collect(near, VocalState.pending.keySet(), camera);
        near.sort((a, b) -> Long.compare(a[1], b[1]));
        lastInRange = near.size();
        lastKnown = VocalState.blocks.size();
        int within = 0;
        for (long[] e : near) if (e[1] <= 28 * 28) within++;
        lastWithin28 = within;
        lastNearest = nearest(camera);
        lastView = String.format(java.util.Locale.ROOT, "camera %.1f %.1f %.1f", camera.x, camera.y, camera.z);
        java.util.Set<Long> done = new java.util.HashSet<>();
        long now = System.nanoTime();
        int drawn = 0, singing = 0;
        for (long[] e : near) {
            if (drawn >= MAX) break;
            long key = e[0];
            if (!done.add(key)) continue;
            boolean pending = VocalState.pending.containsKey(key);
            VocalData d = VocalState.shown(key);
            if (pending && d == null) {
                label(pose, collector, context, camera, key, "✕", ChatFormatting.RED, e[1]);
                drawn++;
                continue;
            }
            if (d == null) continue;
            BlockPos pos = BlockPos.of(key);
            // A block the server listed is a vocal block until the server says otherwise (cleared, or a newer query). What this client sees
            // is no proof: NoteCamera swaps blocks near the camera for air while it films, and at the first note the game mode changes
            // before the view does. Only an old server, which sends no cleared, needs a cleanup from what is seen: a block that is no note
            // block for a second and a half in a row, while the view is the player's own.
            if (!pending && !stillThere(mc, key, pos, now)) {
                VocalState.blocks.remove(key);
                continue;
            }
            boolean sings = NowSinging.active(key, now);
            if (sings) singing++;
            ChatFormatting color = SheetState.isSelected(key) ? ChatFormatting.GREEN : colorOf(sings, pending);
            label(pose, collector, context, camera, key, d.label(), color, e[1]);
            drawn++;
        }
        lastDrawn = drawn;
        lastSinging = singing;
    }

    /** Blocks seen as something else, by the nanoTime they were first seen so. */
    private static final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap doubtful = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private static final long DOUBT_NANOS = 1_500_000_000L;

    /** False when the block has not been a note block for {@link #DOUBT_NANOS} while the player looks through their own eyes. */
    private static boolean stillThere(Minecraft mc, long key, BlockPos pos, long now) {
        boolean ownView = mc.getCameraEntity() == mc.player && mc.gameMode != null
            && mc.gameMode.getPlayerMode() != net.minecraft.world.level.GameType.SPECTATOR;
        if (!ownView || !mc.level.hasChunkAt(pos) || SongSession.isNoteBlock(mc, pos)) {
            if (!doubtful.isEmpty()) doubtful.remove(key);
            return true;
        }
        long since = doubtful.get(key);
        if (since == 0) {
            doubtful.put(key, now);
            return true;
        }
        if (now - since < DOUBT_NANOS) return true;
        doubtful.remove(key);
        return false;
    }

    private static double nearest(Vec3 camera) {
        double best = Double.NaN;
        for (long key : VocalState.blocks.keySet()) {
            double dx = BlockPos.getX(key) + 0.5 - camera.x, dy = BlockPos.getY(key) + 0.5 - camera.y, dz = BlockPos.getZ(key) + 0.5 - camera.z;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (Double.isNaN(best) || d < best) best = d;
        }
        return best;
    }

    private static void collect(List<long[]> out, Iterable<Long> keys, Vec3 camera) {
        for (long key : keys) {
            double dx = BlockPos.getX(key) + 0.5 - camera.x, dy = BlockPos.getY(key) + 0.5 - camera.y, dz = BlockPos.getZ(key) + 0.5 - camera.z;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= RANGE * RANGE) out.add(new long[] {key, (long) d2});
        }
    }

    private static void label(PoseStack pose, SubmitNodeCollector collector, WorldRender context, Vec3 camera, long key,
                              String text, ChatFormatting color, long distanceSquared) {
        pose.pushPose();
        pose.translate(BlockPos.getX(key) + 0.5 - camera.x, BlockPos.getY(key) + 1.35 - camera.y, BlockPos.getZ(key) + 0.5 - camera.z);
        double distance = Math.sqrt(distanceSquared);
        float size = (float) (2.4 * Math.max(1, distance / FULL_SIZE_UNTIL));
        pose.scale(size, size, size);
        collector.submitNameTag(pose, Vec3.ZERO, 0, Component.literal(text).withStyle(color), true, FULL_BRIGHT,
            context.cameraState());
        pose.popPose();
    }


    /** Singing now is yellow, an edit not saved yet aqua, the rest white. */
    static ChatFormatting colorOf(boolean singing, boolean pending) {
        return singing ? ChatFormatting.YELLOW : pending ? ChatFormatting.AQUA : ChatFormatting.WHITE;
    }
}
