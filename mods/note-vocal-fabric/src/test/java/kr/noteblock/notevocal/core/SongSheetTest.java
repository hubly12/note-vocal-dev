package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.VocalData;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import kr.noteblock.notevocal.core.LyricCursor.Syllable;
import org.junit.jupiter.api.Test;

class SongSheetTest {
    static VocalData la(String s) {
        return new VocalData(s, 3, VocalData.LEGATO, 0, 0, 0, false);
    }

    static SongSheet sheet(int n, Map<Long, VocalData> server) {
        List<Long> order = new ArrayList<>();
        for (int i = 0; i < n; i++) order.add((long) i);
        return SongSheet.fromPlayOrder("test", order, server);
    }

    @Test
    void playOrderKeepsTheFirstHearingOfEveryBlock() {
        SongSheet s = SongSheet.fromPlayOrder("t", List.of(5L, 7L, 5L, 9L, 7L), Map.of(7L, la("라")));
        assertEquals(3, s.size());
        assertEquals(List.of(5L, 7L, 9L), s.cells().stream().map(SongSheet.Cell::pos).toList());
        assertEquals(la("라"), s.get(1).data());
        assertNull(s.get(0).data());
        assertEquals(0, s.changes(), "nothing changed yet");
    }

    @Test
    void fillGivesTheCellsFromTheSelectionTheSyllablesInOrder() {
        SongSheet s = sheet(6, Map.of());
        s.select(2, 2);
        int n = s.fill(List.of(new Syllable("가", false), new Syllable("", true), new Syllable("나", false), new Syllable("다", false)), la(""));
        assertEquals(4, n);
        assertNull(s.get(1).data());
        assertEquals("가", s.get(2).data().syllable());
        assertTrue(s.get(3).data().melisma());
        assertEquals(4, s.changes());
        assertEquals(2, s.fill(List.of(new Syllable("x", false), new Syllable("y", false)), la("")), "a second fill starts at the selection again");
    }

    @Test
    void clearVoiceLengthAndMelismaActOnTheSelectionOnlyAndEachIsOneUndo() {
        Map<Long, VocalData> server = new HashMap<>();
        for (long i = 0; i < 8; i++) server.put(i, la("라"));
        SongSheet s = sheet(8, server);
        s.select(2, 5);
        assertEquals(4, s.voice(9));
        assertEquals(9, s.get(3).data().voiceId());
        assertEquals(3, s.get(1).data().voiceId());
        s.length(VocalData.FIXED, 300);
        assertEquals(300, s.get(4).data().lengthMs());
        s.melisma(true, 3);
        assertTrue(s.get(2).data().melisma() && s.get(2).data().syllable().isEmpty());
        assertFalse(s.get(6).data().melisma());
        s.melisma(false, 3);
        assertTrue(s.get(2).data().melisma(), "a bare ~ block has no letters to go back to");
        s.clear();
        assertNull(s.get(3).data());
        assertEquals(4, s.changes());
        for (int i = 0; i < 5; i++) assertTrue(s.undo());
        assertEquals(0, s.changes(), "five actions, five undo steps: back to the server's state");
        assertFalse(s.undo());
    }

    @Test
    void editsAreTheDifferenceToTheServerAndAppliedMakesThemEmpty() {
        SongSheet s = sheet(3, Map.of(0L, la("가"), 1L, la("나")));
        s.select(0, 2);
        s.clear();
        List<SongSheet.Edit> e = s.edits();
        assertEquals(2, e.size(), "the block that had no lyric is not an edit");
        assertTrue(e.stream().allMatch(x -> x.data() == null));
        s.applied();
        assertEquals(0, s.edits().size());
        s.undo();
        assertEquals(2, s.edits().size(), "undo after applying is a change again");
    }

    @Test
    void mergeWithNextPutsTwoSyllablesOnOneBlockAndEmptiesTheOther() {
        SongSheet s = sheet(2, Map.of(0L, new VocalData("peop", 3, 0, 0, 0, 0, false, "p|i|"), 1L, new VocalData("le", 3, 0, 0, 0, 0, false, "p|ə|l")));
        assertTrue(s.mergeWithNext(0));
        assertEquals("people", s.get(0).data().syllable());
        assertEquals("p|i|p.l", s.get(0).data().phon());
        assertTrue(s.get(1).data().melisma());
        assertFalse(s.mergeWithNext(1));
        s.undo();
        assertEquals("peop", s.get(0).data().syllable());
    }

    @Test
    void appendRemoveAndSelectionBounds() {
        SongSheet s = sheet(3, Map.of());
        assertTrue(s.append(99, null));
        assertFalse(s.append(99, null), "a block is in the sheet once");
        s.select(10, -4);
        assertEquals(0, s.from());
        assertEquals(3, s.to());
        assertEquals(4, s.removeSelected());
        assertEquals(0, s.size());
        s.select(0, 0);
        assertFalse(s.hasSelection());
        s.undo();
        assertEquals(4, s.size());
    }

    @Test
    void jsonRoundTripKeepsEveryField() {
        VocalData d = new VocalData("kle", 3, VocalData.FIXED, 250, 4, -2, false, "k|ə|l");
        SongSheet s = sheet(3, Map.of(0L, d, 1L, new VocalData("", 3, 0, 0, 0, 0, true)));
        String json = s.toJson(p -> new int[] {(int) p, 64, -2});
        SongSheet back = SongSheet.fromJson(json, a -> a[0], Map.of());
        assertEquals("test", back.name());
        assertEquals(3, back.size());
        assertEquals(d, back.get(0).data());
        assertTrue(back.get(1).data().melisma());
        assertNull(back.get(2).data());
        assertEquals(2, back.changes(), "against an empty server every lyric is a change");
    }

    @Test
    void aTenThousandCellSheetIsCheap() {
        long t = System.nanoTime();
        SongSheet s = sheet(10_000, Map.of());
        s.select(0, 9_999);
        List<Syllable> many = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) many.add(new Syllable("가", false));
        assertEquals(10_000, s.fill(many, la("")));
        assertEquals(10_000, s.edits().size());
        s.voice(5);
        s.undo();
        s.undo();
        assertTrue((System.nanoTime() - t) / 1e9 < 5, "seconds, not minutes");
    }

    @Test
    void redoTakesBackAnUndoAndAnyNewChangeForgetsIt() {
        SongSheet s = sheet(4, Map.of(1L, la("가")));
        s.select(0, 3);
        s.clear();
        assertEquals(1, s.changes());
        assertTrue(s.undo());
        assertEquals(0, s.changes());
        assertTrue(s.canRedo());
        assertTrue(s.redo());
        assertEquals(1, s.changes());
        assertFalse(s.canRedo());
        s.undo();
        s.select(0, 0);
        s.set(0, la("나"));
        assertFalse(s.canRedo(), "a new change ends the redo line");
        assertFalse(s.redo());
    }

    @Test
    void appliedForOnlySomeBlocksLeavesTheOthersAsChanges() {
        SongSheet s = sheet(4, Map.of());
        s.select(0, 3);
        s.fill(List.of(new Syllable("가", false), new Syllable("나", false), new Syllable("다", false), new Syllable("라", false)), la(""));
        assertEquals(4, s.changes());
        s.applied(pos -> pos < 2);
        assertEquals(2, s.changes(), "the two blocks that were too far away are still to send");
        assertEquals(List.of(2L, 3L), s.edits().stream().map(SongSheet.Edit::pos).toList());
        s.applied();
        assertEquals(0, s.changes());
    }
}
