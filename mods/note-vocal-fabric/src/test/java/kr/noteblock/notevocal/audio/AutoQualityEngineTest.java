package kr.noteblock.notevocal.audio;

import kr.noteblock.notevocal.engine.CheckAudio;
import kr.noteblock.notevocal.engine.VocalEngine;
import kr.noteblock.notevocal.voice.Quality;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** 음질 자동: the engine sings a phrase on the voice kind its first note asks for, and both kinds are pooled. */
class AutoQualityEngineTest {
    private static final VoiceParams FEMALE = new VoiceParams(0, 1, 0, 0, 0, 0, 0, 1, 0);

    private static final class Rig implements AutoCloseable {
        final List<EngineTest.FakeSynth> os1 = new CopyOnWriteArrayList<>(), os2 = new CopyOnWriteArrayList<>();
        final VocalEngine engine;
        final List<String> notes = new CopyOnWriteArrayList<>();

        Rig(int pool, Quality quality) {
            engine = CheckAudio.engine((rate, os) -> {
                EngineTest.FakeSynth s = new EngineTest.FakeSynth();
                (os == 2 ? os2 : os1).add(s);
                return s;
            }, new EngineTest.CaptureSink(), pool, quality);
            engine.onQuality((midi, os) -> notes.add(midi + ":" + os));
        }

        void waitFor(java.util.function.BooleanSupplier c) throws InterruptedException {
            long end = System.currentTimeMillis() + 3000;
            while (!c.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(5);
        }

        void waitForHighPool() throws InterruptedException {
            waitFor(() -> engine.voiceKinds().contains(2));
        }

        @Override
        public void close() {
            engine.close();
        }
    }

    private static VocalData legato(int voice) {
        return new VocalData("라", voice, 0, 0, 0, 0, false);
    }

    @Test
    void autoPoolsBothKindsAndPicksByTheFirstNoteOfAPhrase() throws Exception {
        try (Rig r = new Rig(2, Quality.AUTO)) {
            r.waitForHighPool();
            assertEquals(List.of(1, 1, 2, 2), r.engine.voiceKinds());
            r.engine.sing(1, FEMALE, legato(1), 60, null, 1, 0);
            r.engine.sing(2, FEMALE, legato(2), 84, null, 1, 0);
            r.waitFor(() -> r.notes.size() >= 2);
            assertTrue(r.notes.containsAll(List.of("60.0:1", "84.0:2")), r.notes.toString());
            // the low voice glides up to a high note: it stays on its light engine
            r.engine.sing(1, FEMALE, legato(1), 90, null, 2, 0);
            r.waitFor(() -> r.notes.size() >= 3);
            assertTrue(r.notes.contains("90.0:1"), "no switch mid-legato: " + r.notes);
            assertEquals(1, r.os2.stream().filter(s -> s.log.stream().anyMatch(l -> l.startsWith("on"))).count(), "only voice 2 used a high-quality engine");
        }
    }

    @Test
    void aPhraseThatReachedThresholdPlusThreeStartsHighAtTheNextFreshAttack() throws Exception {
        try (Rig r = new Rig(2, Quality.AUTO)) {
            r.waitForHighPool();
            VocalData detached = new VocalData("라", 1, 1, 0, 0, 0, false);
            r.engine.sing(1, FEMALE, legato(1), 60, null, 1, 0);
            r.engine.sing(1, FEMALE, legato(1), 76, null, 2, 0);
            r.waitFor(() -> r.notes.size() >= 2);
            r.engine.sing(1, FEMALE, detached, 60, null, 2, 0); // the same tick: the later note wins and attacks afresh
            r.waitFor(() -> r.notes.size() >= 3);
            assertEquals("60.0:2", r.notes.get(2), "the next fresh attack goes to the high-quality engine: " + r.notes);
        }
    }

    @Test
    void theHighPoolIsFreedWhenIdleAndAnyNoteBringsItBack() throws Exception {
        System.setProperty("notevocal.highIdleSeconds", "1");
        try (Rig r = new Rig(1, Quality.AUTO)) {
            r.waitForHighPool();
            assertEquals(List.of(1, 2), r.engine.voiceKinds());
            r.waitFor(() -> !r.engine.voiceKinds().contains(2)); // idle for a second: freed
            assertEquals(List.of(1), r.engine.voiceKinds());
            r.engine.sing(1, FEMALE, legato(1), 60, null, 1, 0); // a low note brings the pool back
            r.waitForHighPool();
            assertEquals(List.of(1, 2), r.engine.voiceKinds());
            r.engine.sing(2, FEMALE, legato(2), 80, null, 1, 0);
            r.waitFor(() -> r.notes.size() >= 2);
            assertTrue(r.notes.contains("80.0:2"), r.notes.toString());
        } finally {
            System.clearProperty("notevocal.highIdleSeconds");
        }
    }

    @Test
    void lightAndHighModesUseOneKindOnly() throws Exception {
        try (Rig r = new Rig(2, Quality.LIGHT)) {
            assertEquals(List.of(1, 1), r.engine.voiceKinds());
            r.engine.sing(1, FEMALE, legato(1), 90, null, 1, 0);
            r.waitFor(() -> !r.notes.isEmpty());
            assertEquals("90.0:1", r.notes.getFirst());
        }
        try (Rig r = new Rig(2, Quality.HIGH)) {
            assertEquals(List.of(2, 2), r.engine.voiceKinds());
            r.engine.sing(1, FEMALE, legato(1), 40, null, 1, 0);
            r.waitFor(() -> !r.notes.isEmpty());
            assertEquals("40.0:2", r.notes.getFirst());
        }
    }

    @Test
    void autoSingsOnTheLightKindWhileTheHighPoolIsNotThereYet() throws Exception {
        List<String> notes = new CopyOnWriteArrayList<>();
        try (VocalEngine e = CheckAudio.engine((rate, os) -> {
            if (os == 2) {
                try {
                    Thread.sleep(400); // a slow warm-up
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            return new EngineTest.FakeSynth();
        }, new EngineTest.CaptureSink(), 1, Quality.AUTO)) {
            e.onQuality((midi, os) -> notes.add(midi + ":" + os));
            e.sing(1, FEMALE, legato(1), 90, null, 1, 0);
            Thread.sleep(150);
            assertEquals(List.of("90.0:1"), notes, "a note is never dropped or delayed for the warm-up");
        }
    }
}
