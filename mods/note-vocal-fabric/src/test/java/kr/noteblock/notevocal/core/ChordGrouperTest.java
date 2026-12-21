package kr.noteblock.notevocal.core;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.core.ChordGrouper.Hit;
import kr.noteblock.notevocal.core.ChordGrouper.Rule;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChordGrouperTest {
    @Test
    void hitsWithinTheWindowFormOneChordHighestFirst() {
        ChordGrouper<String> g = new ChordGrouper<>(30);
        g.offer(new Hit<>(1000, "low", 60));
        g.offer(new Hit<>(1010, "high", 72));
        g.offer(new Hit<>(1020, "mid", 64));
        assertTrue(g.ready(1025).isEmpty(), "the window is still open");
        List<List<Hit<String>>> out = g.ready(1031);
        assertEquals(1, out.size());
        assertEquals(List.of("high", "mid", "low"), out.getFirst().stream().map(Hit::key).toList());
    }

    @Test
    void laterHitsStartANewGroupAndTheSameBlockCountsOnce() {
        ChordGrouper<String> g = new ChordGrouper<>(30);
        g.offer(new Hit<>(0, "a", 60));
        g.offer(new Hit<>(5, "a", 60));
        g.offer(new Hit<>(400, "b", 62));
        List<List<Hit<String>>> out = g.ready(1000);
        assertEquals(2, out.size());
        assertEquals(1, out.get(0).size());
        assertEquals("b", out.get(1).getFirst().key());
    }

    @Test
    void ruleChoosesTheBlock() {
        List<Hit<String>> chord = List.of(new Hit<>(0, "high", 72), new Hit<>(0, "low", 60));
        assertEquals("high", ChordGrouper.choose(chord, Rule.HIGHEST).key());
        assertEquals("low", ChordGrouper.choose(chord, Rule.LOWEST).key());
        assertNull(ChordGrouper.choose(chord, Rule.SKIP_CHORDS));
        assertTrue(ChordGrouper.needsAsking(chord, Rule.ASK));
        List<Hit<String>> single = List.of(new Hit<>(0, "solo", 60));
        assertEquals("solo", ChordGrouper.choose(single, Rule.SKIP_CHORDS).key(), "a single note is never a chord");
        assertFalse(ChordGrouper.needsAsking(single, Rule.ASK));
    }
}
