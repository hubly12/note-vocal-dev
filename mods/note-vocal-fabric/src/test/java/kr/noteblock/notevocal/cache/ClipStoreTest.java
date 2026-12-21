package kr.noteblock.notevocal.cache;

import kr.noteblock.notevocal.engine.CheckAudio;

import static org.junit.jupiter.api.Assertions.*;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClipStoreTest {
    @TempDir
    Path dir;

    static ClipKey key(int i) {
        return ClipKey.of("e", 48000, 1, new VocalData("라", 1, VocalData.LEGATO, 0, 0, 0, false), 40 + i, VoiceParams.DEFAULT, 0.9f, 0);
    }

    static Clip clip(int frames, int seed) {
        short[] p = new short[frames];
        java.util.Random r = new java.util.Random(seed);
        for (int i = 0; i < frames; i++) p[i] = (short) (r.nextInt(2000) - 1000);
        return new Clip(p, false);
    }

    static List<Path> files(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        }
    }

    @Test
    void clipsSurviveARestartAndWritesLeaveNoTemporaryFiles() throws Exception {
        Clip c = clip(4800, 1);
        try (ClipStore s = CheckAudio.store(dir, 64L << 20, 1L << 20)) {
            s.put(key(0), c);
            s.flush();
            assertEquals(1, s.files());
        }
        assertTrue(files(dir).stream().noneMatch(f -> f.toString().endsWith(".tmp")), "writes are atomic: no temp file is left");
        try (ClipStore s = CheckAudio.store(dir, 64L << 20, 1L << 20)) {
            s.flush();
            assertNull(s.memory(key(0)), "not in memory until the note is seen");
            s.warm(key(0).note());
            s.flush();
            Clip back = s.memory(key(0));
            assertNotNull(back);
            assertArrayEquals(c.pcm(), back.pcm());
            assertTrue(s.diskBytes() > 0);
        }
    }

    @Test
    void aDamagedFileIsDroppedAndTheNoteIsRenderedAgain() throws Exception {
        try (ClipStore s = CheckAudio.store(dir, 64L << 20, 1L << 20)) {
            s.put(key(1), clip(4800, 2));
            s.flush();
        }
        Path file = files(dir).getFirst();
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length / 2] ^= 0x55;
        Files.write(file, bytes);
        try (ClipStore s = CheckAudio.store(dir, 64L << 20, 1L << 20)) {
            s.flush();
            s.warm(key(1).note());
            s.flush();
            assertNull(s.memory(key(1)));
            assertEquals(1, s.counters().get("damaged"));
            assertEquals(0, files(dir).size(), "the damaged file is deleted");
            assertEquals(0, s.diskBytes());
        }
    }

    @Test
    void diskStaysUnderTheCapAndTheOldestClipGoesFirst() throws Exception {
        long cap = 300_000;
        try (ClipStore s = CheckAudio.store(dir, cap, 1L << 20)) {
            for (int i = 0; i < 30; i++) {
                s.put(key(i), clip(24000, i));
                s.flush();
                Thread.sleep(2);
                assertTrue(s.diskBytes() <= cap, "after clip " + i + ": " + s.diskBytes());
            }
            assertTrue(s.counters().get("evicted") > 0);
            assertTrue(s.has(key(29)), "the newest clip is kept");
            assertFalse(s.has(key(0)), "the oldest one is gone");
        }
        long total = 0;
        for (Path f : files(dir)) total += Files.size(f);
        assertTrue(total <= cap, "on disk " + total);
    }

    @Test
    void useRefreshesAClipSoItIsNotEvictedFirst() throws Exception {
        try (ClipStore s = CheckAudio.store(dir, 1_000_000, 1L << 20)) {
            for (int i = 0; i < 3; i++) {
                s.put(key(i), clip(24000, i));
                s.flush();
                Thread.sleep(5);
            }
            assertNotNull(s.memory(key(0)));
            s.flush();
            Thread.sleep(5);
            s.setCap(s.diskBytes() * 2 / 3);
            s.flush();
            assertTrue(s.has(key(0)), "the clip that was just played stays");
            assertFalse(s.has(key(1)), "the least recently used goes");
        }
    }

    @Test
    void memoryIsBoundedAndClearEmptiesEverything() throws Exception {
        try (ClipStore s = CheckAudio.store(dir, 64L << 20, 200_000)) {
            for (int i = 0; i < 10; i++) s.put(key(i), clip(24000, i));
            s.flush();
            assertTrue(s.memoryUsed() <= 200_000, "memory " + s.memoryUsed());
            assertNotNull(s.memory(key(9)));
            s.clear();
            s.flush();
            assertEquals(0, s.files());
            assertEquals(0, s.diskBytes());
            assertEquals(0, s.memoryUsed());
            assertEquals(0, files(dir).size());
            assertNull(s.memory(key(9)));
        }
    }
}
