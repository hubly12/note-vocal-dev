package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.core.ChordGrouper;
import kr.noteblock.notevocal.core.ChordGrouper.Hit;
import kr.noteblock.notevocal.core.ChordGrouper.Rule;
import kr.noteblock.notevocal.core.LyricCursor;
import kr.noteblock.notevocal.voice.VocalData;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;

/**
 * One lyric-assigning run, either 직접 지정 (the user clicks note blocks) or 녹음 (the song plays and the blocks heard take
 * the syllables in play order). Both only produce pending edits ({@link VocalState#pending}); the user confirms them later.
 */
final class SongSession {
    enum Kind {DIRECT, RECORD, SHEET}

    /** A recorded step, to undo it. */
    private record Step(long pos, boolean had, VocalData before, int cursor, LyricCursor.Snapshot lyric) {
    }

    /** The two ways to bound the area a recording listens to. */
    enum AreaKind {RADIUS, BOX}

    private static SongSession current;

    final Kind kind;
    final LyricCursor cursor;
    /** Voice, length and bends every assignment copies; the syllable is replaced per block. */
    final VocalData template;
    private final Deque<Step> history = new ArrayDeque<>();

    // recording
    Rule rule = Rule.HIGHEST;
    AreaKind areaKind = AreaKind.RADIUS;
    int radius = 24;
    BlockPos cornerA, cornerB;
    private final ChordGrouper<Long> grouper = new ChordGrouper<>(0);
    /** Chords waiting for the user's choice, oldest first. */
    final Deque<List<Hit<Long>>> asking = new ArrayDeque<>();
    int heardCount, skippedChords;

    private SongSession(Kind kind, LyricCursor cursor, VocalData template) {
        this.kind = kind;
        this.cursor = cursor;
        this.template = template;
    }

    /** Starts a run over a lyric already split into notes (the set-up screen's preview). */
    static SongSession start(Kind kind, java.util.List<LyricCursor.Syllable> syllables, VocalData template) {
        current = new SongSession(kind, new LyricCursor(syllables), template);
        return current;
    }

    /** Starts a run over a lyric typed or pasted as text: cleaned and split like the set-up screen does (tags removed, the chosen language). */
    static SongSession start(Kind kind, String lyrics, VocalData template) {
        return start(kind, LyricSetup.split(lyrics, true, VocalSettings.lyricLang), template);
    }

    static SongSession current() {
        return current;
    }

    static boolean active() {
        return current != null;
    }

    static void end() {
        current = null;
    }

    /** The data for the syllable under the cursor, or null at the end. */
    private VocalData next() {
        LyricCursor.Syllable s = cursor.current();
        if (s == null) return null;
        return new VocalData(s.melisma() ? "" : s.text(), template.voiceId(), template.lengthMode(), template.lengthMs(),
            template.bendIn(), template.bendOut(), s.melisma(), s.phon());
    }

    /** 직접 지정: gives the block the current syllable and moves on. False when the lyric is finished. */
    boolean assign(long pos) {
        VocalData data = next();
        if (data == null) return false;
        history.push(new Step(pos, VocalState.pending.containsKey(pos), VocalState.pending.get(pos), cursor.position(), null));
        VocalState.pending.put(pos, data);
        cursor.advance();
        return true;
    }

    /** 합치기: the next syllable goes onto the current note (undone with the left click like an assignment). */
    boolean merge() {
        LyricCursor.Snapshot before = cursor.snapshot();
        if (!cursor.mergeNext()) return false;
        history.push(new Step(-1, false, null, 0, before));
        return true;
    }

    /** 늘이기: the next block takes a melisma, the vowel of the syllable sung last held on a new pitch. */
    boolean hold() {
        LyricCursor.Snapshot before = cursor.snapshot();
        cursor.hold();
        history.push(new Step(-1, false, null, 0, before));
        return true;
    }

    /** Moves past the current syllable without a block. */
    void skip() {
        cursor.advance();
    }

    /** Undoes the newest assignment (its block and its place in the lyric); with none left, steps the cursor back. */
    boolean undo() {
        Step s = history.poll();
        if (s == null) return cursor.back();
        if (s.lyric() != null) {
            cursor.restore(s.lyric());
            return true;
        }
        if (s.had()) VocalState.pending.put(s.pos(), s.before());
        else VocalState.pending.remove(s.pos());
        cursor.seek(s.cursor());
        return true;
    }

    /** What was sent to the server can no longer be undone here. */
    void forgetSteps() {
        history.clear();
    }

    int assigned() {
        return history.size();
    }

    // ----- recording

    boolean inArea(long pos, Minecraft mc) {
        BlockPos p = BlockPos.of(pos);
        if (areaKind == AreaKind.BOX) {
            if (cornerA == null || cornerB == null) return false;
            return p.getX() >= Math.min(cornerA.getX(), cornerB.getX()) && p.getX() <= Math.max(cornerA.getX(), cornerB.getX())
                && p.getY() >= Math.min(cornerA.getY(), cornerB.getY()) && p.getY() <= Math.max(cornerA.getY(), cornerB.getY())
                && p.getZ() >= Math.min(cornerA.getZ(), cornerB.getZ()) && p.getZ() <= Math.max(cornerA.getZ(), cornerB.getZ());
        }
        return mc.player != null && mc.player.blockPosition().distSqr(p) <= (double) radius * radius;
    }

    /** A note block played near enough to hear (pitch is the sound's pitch factor). */
    void heard(long pos, float pitchFactor) {
        if (kind != Kind.RECORD || !recording) return;
        Minecraft mc = Minecraft.getInstance();
        if (!inArea(pos, mc)) return;
        float note = (float) (12 * Math.log(Math.max(pitchFactor, 1e-3)) / Math.log(2));
        grouper.offer(new Hit<>(VocalHooks.tick * 50.0, pos, note));
        heardCount++;
    }

    /** While false, plays are not recorded (choosing the area, or finished). */
    boolean recording;

    /** Every client tick: chords whose moment has passed take their syllable. Returns true when the lyric ran out. */
    boolean tick() {
        if (kind != Kind.RECORD) return false;
        for (List<Hit<Long>> group : grouper.ready(VocalHooks.tick * 50.0)) {
            if (cursor.done()) {
                grouper.clear();
                return true;
            }
            if (ChordGrouper.needsAsking(group, rule)) {
                asking.add(group);
            } else {
                Hit<Long> pick = ChordGrouper.choose(group, rule);
                if (pick == null) skippedChords++;
                else assign(pick.key());
            }
        }
        return cursor.done() && asking.isEmpty();
    }

    /** The user's answer for the oldest asked chord: a block, or null to skip the chord. */
    void answer(Long pos) {
        List<Hit<Long>> group = asking.poll();
        if (group == null) return;
        if (pos == null) skippedChords++;
        else assign(pos);
    }

    // ----- shared

    /** Overlay line for the action bar. */
    Component status() {
        String where = kind == Kind.DIRECT ? "직접 지정" : (recording ? "녹음 중" : "녹음 준비");
        String line = cursor.done() ? "가사 끝" : cursor.render(2, 6);
        String extra = kind == Kind.DIRECT
            ? " · 우클릭: 넣기 · 좌클릭: 되돌리기 · " + VocalModule.keyHelp()
            : " · 들린 음 " + heardCount + (asking.isEmpty() ? "" : " · 선택 대기 " + asking.size());
        return Component.literal(where + " " + (cursor.position()) + "/" + cursor.size() + "  " + line + extra
            + " · 대기 " + VocalState.pending.size() + "개 (K 키로 적용)");
    }

    static boolean isNoteBlock(Minecraft mc, BlockPos pos) {
        return mc.level != null && mc.level.getBlockState(pos).is(Blocks.NOTE_BLOCK);
    }

    List<Long> pendingPositions() {
        return new ArrayList<>(VocalState.pending.keySet());
    }
}
