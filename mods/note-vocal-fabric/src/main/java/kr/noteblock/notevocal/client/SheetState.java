package kr.noteblock.notevocal.client;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import kr.noteblock.notevocal.core.Messages.EditOp;
import kr.noteblock.notevocal.core.SongSheet;
import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.api.ModuleHost;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

/** The lyric sheet being edited, how its blocks are collected (listening to a play-through, clicking blocks, an area), and its files. */
final class SheetState {
    static SongSheet sheet;
    /** Listening to a play-through: the note blocks heard, in order. */
    static volatile boolean listening;
    /** Right clicks on note blocks add them to the sheet. */
    static volatile boolean adding;
    private static final List<Long> heardOrder = new ArrayList<>();
    private static final java.util.Set<Long> heardSet = new java.util.HashSet<>();

    private SheetState() {
    }

    static boolean isSelected(long key) {
        SongSheet s = sheet;
        if (s == null || !s.hasSelection()) return false;
        int i = s.indexOf(key);
        return i >= 0 && s.selected(i);
    }

    // ----- collecting

    static void startListening() {
        synchronized (heardOrder) {
            heardOrder.clear();
            heardSet.clear();
        }
        listening = true;
    }

    /** Called on the render thread for every note block sound heard. */
    static void heard(long key) {
        synchronized (heardOrder) {
            if (heardSet.add(key)) heardOrder.add(key);
        }
    }

    static int heardCount() {
        synchronized (heardOrder) {
            return heardOrder.size();
        }
    }

    /** The end of the play-through: the blocks heard, in the order they were first heard, become the sheet. */
    static SongSheet stopListening(String name) {
        listening = false;
        List<Long> order;
        synchronized (heardOrder) {
            order = new ArrayList<>(heardOrder);
        }
        sheet = SongSheet.fromPlayOrder(name, order, serverView());
        return sheet;
    }

    /** What the mod knows the server has: the saved lyrics. */
    static Map<Long, VocalData> serverView() {
        return new HashMap<>(VocalState.blocks);
    }

    static boolean add(long pos) {
        if (sheet == null) sheet = new SongSheet("새 시트");
        return sheet.append(pos, VocalState.blocks.get(pos));
    }

    /** The saved vocal blocks in a box, in reading order (west to east, then north to south): the fallback when no play-through is available. */
    static SongSheet fromBox(String name, BlockPos a, BlockPos b) {
        int x1 = Math.min(a.getX(), b.getX()), x2 = Math.max(a.getX(), b.getX()), y1 = Math.min(a.getY(), b.getY()), y2 = Math.max(a.getY(), b.getY());
        int z1 = Math.min(a.getZ(), b.getZ()), z2 = Math.max(a.getZ(), b.getZ());
        List<Long> found = new ArrayList<>();
        for (long key : VocalState.blocks.keySet()) {
            int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
            if (x >= x1 && x <= x2 && y >= y1 && y <= y2 && z >= z1 && z <= z2) found.add(key);
        }
        found.sort(java.util.Comparator.comparingInt((Long k) -> BlockPos.getX(k)).thenComparingInt(k -> BlockPos.getZ(k)).thenComparingInt(k -> BlockPos.getY(k)));
        sheet = SongSheet.fromPlayOrder(name, found, serverView());
        return sheet;
    }

    // ----- the server

    /** How many changed cells the last {@link #apply} left because their blocks are out of the server's reach. */
    static int lastLeftFar;

    /**
     * Sends what changed (batches of 256, two ticks apart, like 적용) and returns how many edits. Blocks the server would not take from where the
     * player stands stay changes of the sheet ({@link #lastLeftFar}): walk there and apply again.
     */
    static int apply() {
        if (sheet == null) return 0;
        Minecraft mc = Minecraft.getInstance();
        List<EditOp> ops = new ArrayList<>();
        java.util.Set<Long> sent = new java.util.HashSet<>();
        lastLeftFar = 0;
        for (SongSheet.Edit e : sheet.edits()) {
            if (!VocalNet.inReach(mc, e.pos())) {
                lastLeftFar++;
                continue;
            }
            sent.add(e.pos());
            ops.add(new EditOp(BlockPos.getX(e.pos()), BlockPos.getY(e.pos()), BlockPos.getZ(e.pos()), e.data()));
        }
        VocalNet.queueEdits(ops);
        sheet.applied(sent::contains);
        return ops.size();
    }

    // ----- files

    private static ModuleHost.Storage storage;

    /** The host's file store; set when the module starts. */
    static void bind(ModuleHost.Storage s) {
        storage = s;
    }

    private static final String DIR = "notevocal-sheets";

    static String fileName(String name) {
        String n = name.replaceAll("[\\\\/:*?\"<>|]", "_").strip();
        return (n.isEmpty() ? "시트" : n) + ".json";
    }

    static void save() throws IOException {
        String json = sheet.toJson(k -> new int[] {BlockPos.getX(k), BlockPos.getY(k), BlockPos.getZ(k)});
        storage.write(DIR + "/" + fileName(sheet.name()), json.getBytes(StandardCharsets.UTF_8));
    }

    static List<String> files() {
        List<String> out = new ArrayList<>();
        try {
            for (String n : storage.list(DIR)) if (n.endsWith(".json")) out.add(n.replaceAll("\\.json$", ""));
        } catch (IOException none) {
            // no folder yet
        }
        return out;
    }

    static void load(String name) throws IOException {
        byte[] bytes = storage.read(DIR + "/" + fileName(name));
        if (bytes == null) throw new IOException("no such sheet: " + name);
        String json = new String(bytes, StandardCharsets.UTF_8);
        JsonParser.parseString(json); // a damaged file fails here, before the sheet is replaced
        sheet = SongSheet.fromJson(json, a -> BlockPos.asLong(a[0], a[1], a[2]), serverView());
    }
}
