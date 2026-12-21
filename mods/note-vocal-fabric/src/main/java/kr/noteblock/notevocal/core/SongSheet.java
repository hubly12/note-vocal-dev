package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.Pronouncer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A song as an ordered list of note blocks: the model of the lyric sheet. The order is the play order (or the order the blocks were added
 * in), each cell has the block's position and what it sings now ({@code null} = nothing), and {@link #base} remembers what the server
 * has, so {@link #edits} is the difference. Every change is one undo step; the pure list operations never touch the game.
 *
 * <p>Cells are immutable and the list is replaced on every change, so a snapshot for undo is one reference.
 */
public final class SongSheet {
    /** One block of the song. {@code data == null}: the block has no lyric in this sheet. */
    public record Cell(long pos, VocalData data) {
    }

    /** One edit to send: {@code data == null} clears the block. */
    public record Edit(long pos, VocalData data) {
    }

    public static final int MAX_CELLS = 20_000;

    private String name;
    private List<Cell> cells = List.of();
    /** What the server has for each block of the sheet when it was last loaded or applied. */
    private Map<Long, VocalData> base = new LinkedHashMap<>();
    private final Deque<List<Cell>> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private int from = -1, to = -1;

    public SongSheet(String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    public void rename(String n) {
        name = n;
    }

    public int size() {
        return cells.size();
    }

    public Cell get(int i) {
        return cells.get(i);
    }

    public List<Cell> cells() {
        return cells;
    }

    public int indexOf(long pos) {
        for (int i = 0; i < cells.size(); i++) if (cells.get(i).pos == pos) return i;
        return -1;
    }

    // ----- selection

    /** Selects {@code a..b} (either order), clamped to the sheet; nothing when it is empty. */
    public void select(int a, int b) {
        if (cells.isEmpty()) {
            from = to = -1;
            return;
        }
        from = Math.max(0, Math.min(cells.size() - 1, Math.min(a, b)));
        to = Math.max(0, Math.min(cells.size() - 1, Math.max(a, b)));
    }

    public void clearSelection() {
        from = to = -1;
    }

    public boolean hasSelection() {
        return from >= 0;
    }

    public int from() {
        return from;
    }

    public int to() {
        return to;
    }

    public boolean selected(int i) {
        return from >= 0 && i >= from && i <= to;
    }

    // ----- building

    /** The blocks of a play-through, in the order they were first heard; what the server has for them (null = nothing) fills the cells. */
    public static SongSheet fromPlayOrder(String name, List<Long> inOrder, Map<Long, VocalData> server) {
        SongSheet s = new SongSheet(name);
        List<Cell> out = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (long pos : inOrder) {
            if (out.size() >= MAX_CELLS) break;
            if (seen.add(pos)) out.add(new Cell(pos, server.get(pos)));
        }
        s.cells = List.copyOf(out);
        for (Cell c : out) s.base.put(c.pos, c.data);
        return s;
    }

    /** Adds a block at the end (the block-by-block entry); false when it is already there or the sheet is full. */
    public boolean append(long pos, VocalData server) {
        if (cells.size() >= MAX_CELLS || indexOf(pos) >= 0) return false;
        push();
        List<Cell> next = new ArrayList<>(cells);
        next.add(new Cell(pos, server));
        cells = List.copyOf(next);
        base.put(pos, server);
        return true;
    }

    /** Removes the selected cells from the sheet (not from the server): blocks that do not belong to the song. */
    public int removeSelected() {
        if (!hasSelection()) return 0;
        push();
        List<Cell> next = new ArrayList<>(cells.subList(0, from));
        next.addAll(cells.subList(to + 1, cells.size()));
        int n = to - from + 1;
        cells = List.copyOf(next);
        clearSelection();
        return n;
    }

    // ----- changes (each one undo step)

    private void push() {
        redo.clear();
        undo.push(cells);
        while (undo.size() > 200) undo.removeLast();
    }

    /** How many undo steps there are (a way to tell whether anything changed since a step was made). */
    public int undoDepth() {
        return undo.size();
    }

    public boolean canUndo() {
        return !undo.isEmpty();
    }

    public boolean undo() {
        if (undo.isEmpty()) return false;
        redo.push(cells);
        cells = undo.pop();
        if (from >= cells.size() || to >= cells.size()) select(cells.size() - 1, cells.size() - 1);
        return true;
    }

    public boolean canRedo() {
        return !redo.isEmpty();
    }

    /** Takes back the last {@link #undo()}; any new change forgets what could be redone. */
    public boolean redo() {
        if (redo.isEmpty()) return false;
        undo.push(cells);
        cells = redo.pop();
        if (from >= cells.size() || to >= cells.size()) select(cells.size() - 1, cells.size() - 1);
        return true;
    }

    private void replace(int a, int b, java.util.function.UnaryOperator<Cell> f) {
        push();
        List<Cell> next = new ArrayList<>(cells);
        for (int i = a; i <= b; i++) next.set(i, f.apply(next.get(i)));
        cells = List.copyOf(next);
    }

    /** Clears the lyrics of the selection. */
    public int clear() {
        if (!hasSelection()) return 0;
        replace(from, to, c -> new Cell(c.pos, null));
        return to - from + 1;
    }

    /** The selected cells that sing take this voice (cells without a lyric stay empty). */
    public int voice(int voiceId) {
        if (!hasSelection()) return 0;
        replace(from, to, c -> c.data == null ? c : new Cell(c.pos, c.data.withVoice(voiceId)));
        return to - from + 1;
    }

    public int length(int mode, int ms) {
        if (!hasSelection()) return 0;
        replace(from, to, c -> c.data == null ? c : new Cell(c.pos, new VocalData(c.data.syllable(), c.data.voiceId(), mode, mode == VocalData.FIXED ? ms : 0,
            c.data.bendIn(), c.data.bendOut(), c.data.melisma(), c.data.phon())));
        return to - from + 1;
    }

    /** Melisma on: the block holds the previous vowel (its letters go); off: blocks that have letters stop being one (a bare ~ stays). */
    public int melisma(boolean on, int voiceId) {
        if (!hasSelection()) return 0;
        replace(from, to, c -> {
            VocalData d = c.data;
            if (on) return new Cell(c.pos, new VocalData("", d == null ? voiceId : d.voiceId(), d == null ? VocalData.LEGATO : d.lengthMode(), d == null ? 0 : d.lengthMs(),
                d == null ? 0 : d.bendIn(), d == null ? 0 : d.bendOut(), true));
            if (d == null || d.syllable().isEmpty()) return c;
            return new Cell(c.pos, new VocalData(d.syllable(), d.voiceId(), d.lengthMode(), d.lengthMs(), d.bendIn(), d.bendOut(), false, d.phon()));
        });
        return to - from + 1;
    }

    /**
     * Gives the cells from the selection's start (or the first cell) the syllables in order, one each, with the voice, length and bends of
     * {@code template}; a melisma syllable becomes a melisma cell. Returns how many cells took one; the rest of the lyric does not fit when
     * the sheet is shorter.
     */
    public int fill(List<LyricCursor.Syllable> syllables, VocalData template) {
        int start = hasSelection() ? from : 0;
        int n = Math.min(syllables.size(), cells.size() - start);
        if (n <= 0) return 0;
        push();
        List<Cell> next = new ArrayList<>(cells);
        for (int i = 0; i < n; i++) {
            LyricCursor.Syllable y = syllables.get(i);
            VocalData d = new VocalData(y.melisma() ? "" : y.text(), template.voiceId(), template.lengthMode(), template.lengthMs(), template.bendIn(), template.bendOut(),
                y.melisma(), y.phon());
            next.set(start + i, new Cell(next.get(start + i).pos, d));
        }
        cells = List.copyOf(next);
        return n;
    }

    /** Puts one cell's lyric (the cell editor): {@code null} clears it. */
    public void set(int i, VocalData d) {
        push();
        List<Cell> next = new ArrayList<>(cells);
        next.set(i, new Cell(next.get(i).pos, d));
        cells = List.copyOf(next);
    }

    /** 합치기 on cell {@code i}: the next cell's syllable joins it, the next cell is emptied (its block keeps no lyric, the song shifts nothing). */
    public boolean mergeWithNext(int i) {
        if (i < 0 || i + 1 >= cells.size() || cells.get(i).data == null || cells.get(i + 1).data == null) return false;
        VocalData a = cells.get(i).data, b = cells.get(i + 1).data;
        if (a.melisma() || b.melisma()) return false;
        List<Pronouncer.Piece> pieces = List.of(new Pronouncer.Piece(a.syllable(), a.phon(), 1), new Pronouncer.Piece(b.syllable(), b.phon(), 0));
        Pronouncer.Piece m = a.phon().isEmpty() || b.phon().isEmpty()
            ? new Pronouncer.Piece(Chars.cut(a.syllable() + b.syllable(), VocalData.MAX_SYLLABLE_BYTES), a.phon(), 1) : PhonMerge.merge(pieces, VocalData.MAX_SYLLABLE_BYTES);
        push();
        List<Cell> next = new ArrayList<>(cells);
        next.set(i, new Cell(cells.get(i).pos, new VocalData(m.text(), a.voiceId(), a.lengthMode(), a.lengthMs(), a.bendIn(), a.bendOut(), false, m.phon())));
        next.set(i + 1, new Cell(cells.get(i + 1).pos, new VocalData("", b.voiceId(), b.lengthMode(), b.lengthMs(), b.bendIn(), b.bendOut(), true)));
        cells = List.copyOf(next);
        return true;
    }

    // ----- against the server

    /** What has to be sent so the server matches the sheet: cells whose lyric differs from what the server had. */
    public List<Edit> edits() {
        List<Edit> out = new ArrayList<>();
        for (Cell c : cells) {
            VocalData was = base.get(c.pos);
            if (c.data == null ? was != null : !c.data.normalized().equals(was == null ? null : was.normalized())) out.add(new Edit(c.pos, c.data == null ? null : c.data.normalized()));
        }
        return out;
    }

    /** The sheet was sent: what it holds is what the server will have. */
    public void applied() {
        applied(pos -> true);
    }

    /** Only the cells whose block {@code sent} accepts were sent (the others were too far away): they stay changes. */
    public void applied(java.util.function.LongPredicate sent) {
        for (Cell c : cells) if (sent.test(c.pos)) base.put(c.pos, c.data == null ? null : c.data.normalized());
    }

    public int changes() {
        return edits().size();
    }

    // ----- files

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** The contract of the sheet file (and of a web editor): {@code {name, cells:[{pos:[x,y,z], label, phon, melisma, voice, mode, ms, bendIn, bendOut}]}}. */
    public String toJson(java.util.function.LongFunction<int[]> xyz) {
        JsonObject o = new JsonObject();
        o.addProperty("format", 1);
        o.addProperty("name", name);
        JsonArray arr = new JsonArray();
        for (Cell c : cells) {
            JsonObject j = new JsonObject();
            int[] p = xyz.apply(c.pos);
            JsonArray pos = new JsonArray();
            for (int v : p) pos.add(v);
            j.add("pos", pos);
            if (c.data != null) {
                j.addProperty("label", c.data.syllable());
                j.addProperty("phon", c.data.phon());
                j.addProperty("melisma", c.data.melisma());
                j.addProperty("voice", c.data.voiceId());
                j.addProperty("mode", c.data.lengthMode());
                j.addProperty("ms", c.data.lengthMs());
                j.addProperty("bendIn", c.data.bendIn());
                j.addProperty("bendOut", c.data.bendOut());
            }
            arr.add(j);
        }
        o.add("cells", arr);
        return GSON.toJson(o);
    }

    /** Reads a sheet file; the server state of its blocks is {@code server} (what is there now), so the sheet shows its changes as pending. */
    public static SongSheet fromJson(String json, java.util.function.ToLongFunction<int[]> key, Map<Long, VocalData> server) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        SongSheet s = new SongSheet(o.has("name") ? o.get("name").getAsString() : "시트");
        List<Cell> out = new ArrayList<>();
        for (var e : o.getAsJsonArray("cells")) {
            if (out.size() >= MAX_CELLS) break;
            JsonObject j = e.getAsJsonObject();
            JsonArray p = j.getAsJsonArray("pos");
            long pos = key.applyAsLong(new int[] {p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt()});
            VocalData d = null;
            if (j.has("voice")) {
                d = new VocalData(j.get("label").getAsString(), j.get("voice").getAsInt(), j.get("mode").getAsInt(), j.get("ms").getAsInt(), j.get("bendIn").getAsInt(),
                    j.get("bendOut").getAsInt(), j.get("melisma").getAsBoolean(), j.has("phon") ? j.get("phon").getAsString() : "");
            }
            out.add(new Cell(pos, d));
            s.base.put(pos, server.get(pos));
        }
        s.cells = List.copyOf(out);
        return s;
    }
}
