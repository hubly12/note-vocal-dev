package kr.noteblock.notevocal.cache;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import kr.noteblock.notevocal.api.AudioHost.CacheFiles;
import kr.noteblock.notevocal.api.AudioHost.Tasks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The cache of rendered notes: a bounded LRU in memory in front of files on disk with a size cap.
 *
 * <p>The mixer thread only ever touches memory ({@link #memory}); loading from disk, writing, scanning and evicting happen on the host's cache
 * task thread (one thread, in order) through its {@link CacheFiles}: this class owns the logic and no file or thread. A file name is {@code <note>-<key>.nvc}; every file is written to a temporary name and moved into place, is checked
 * on reading (key, length, CRC) and deleted when damaged. When the files add up to more than the cap, the least recently used ones
 * (by the time the file was last read or written) go until 90% of the cap is left.
 */
public final class ClipStore implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    private static final String SUFFIX = ".nvc";

    /** One file: its size and when it was last used. */
    private record Entry(long size, long used) {
    }

    private final CacheFiles files;
    private final Tasks io;
    private volatile long capBytes;
    private final long memoryBytes;
    private final Object lock = new Object();
    private final Map<String, Entry> index = new HashMap<>();
    private final LinkedHashMap<String, Clip> memory = new LinkedHashMap<>(64, 0.75f, true);
    private long memoryUsed, diskUsed;
    private static final int MAX_QUEUED = 512;
    private final AtomicInteger queued = new AtomicInteger();
    private volatile boolean closed;
    private volatile boolean scanned;

    private final AtomicLong hits = new AtomicLong(), misses = new AtomicLong(), written = new AtomicLong(), loaded = new AtomicLong(),
        damaged = new AtomicLong(), evicted = new AtomicLong(), dropped = new AtomicLong();

    public ClipStore(CacheFiles files, Tasks io, long capBytes, long memoryBytes) {
        this.files = files;
        this.io = io;
        this.capBytes = capBytes;
        this.memoryBytes = memoryBytes;
        enqueue(this::scan);
    }

    // ----- mixer thread: memory only

    /** The clip when it is in memory, else null (and a background load is queued when the disk has it). */
    public Clip memory(ClipKey key) {
        synchronized (lock) {
            Clip c = memory.get(key.full());
            if (c != null) {
                hits.incrementAndGet();
                // playing a clip counts as using its file: the least recently played ones are evicted first
                index.computeIfPresent(key.note() + "-" + key.full(), (name, e) -> new Entry(e.size(), System.currentTimeMillis()));
                return c;
            }
        }
        misses.incrementAndGet();
        return null;
    }

    public boolean has(ClipKey key) {
        synchronized (lock) {
            return memory.containsKey(key.full()) || index.containsKey(key.note() + "-" + key.full());
        }
    }

    /** Loads every clip of this note (any neighbours) from disk into memory, in the background, for the plays that follow. */
    public void warm(String note) {
        List<String> names;
        synchronized (lock) {
            names = new ArrayList<>();
            for (String full : index.keySet()) if (full.startsWith(note + "-") && !memory.containsKey(full.substring(note.length() + 1))) names.add(full);
        }
        if (names.isEmpty()) return;
        enqueue(() -> names.forEach(this::load));
    }

    /** Saves a clip in the background (dropped when the writer is far behind). */
    public void put(ClipKey key, Clip clip) {
        synchronized (lock) {
            remember(key.full(), clip);
        }
        enqueue(() -> write(key, clip));
    }

    // ----- numbers and settings

    public long diskBytes() {
        synchronized (lock) {
            return diskUsed;
        }
    }

    public long memoryUsed() {
        synchronized (lock) {
            return memoryUsed;
        }
    }

    public int files() {
        synchronized (lock) {
            return index.size();
        }
    }

    public Map<String, Long> counters() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("hits", hits.get());
        m.put("misses", misses.get());
        m.put("written", written.get());
        m.put("loaded", loaded.get());
        m.put("damaged", damaged.get());
        m.put("evicted", evicted.get());
        m.put("dropped", dropped.get());
        return m;
    }

    public void setCap(long bytes) {
        capBytes = bytes;
        enqueue(this::evict);
    }

    /** Deletes every file and empties the memory. */
    public void clear() {
        synchronized (lock) {
            memory.clear();
            memoryUsed = 0;
        }
        enqueue(() -> {
            List<String> names;
            synchronized (lock) {
                names = new ArrayList<>(index.keySet());
            }
            for (String name : names) delete(name);
        });
    }

    /** Waits until the background work queued so far is done (tests). */
    public void flush() throws InterruptedException {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        io.run(done::countDown);
        done.await();
    }

    public boolean scanned() {
        return scanned;
    }

    @Override
    public void close() {
        closed = true;
    }

    // ----- background thread

    private void enqueue(Runnable r) {
        if (closed || queued.incrementAndGet() > MAX_QUEUED) {
            queued.decrementAndGet();
            dropped.incrementAndGet();
            return;
        }
        io.run(() -> {
            try {
                if (!closed) r.run();
            } catch (RuntimeException e) {
                LOG.warn("NoteVocal cache task failed", e);
            } finally {
                queued.decrementAndGet();
            }
        });
    }

    private static String file(String full) {
        return full + SUFFIX;
    }

    private void scan() {
        try {
            for (CacheFiles.Info f : files.list()) {
                String name = f.name();
                try {
                    if (name.endsWith(".tmp")) {
                        files.delete(name);
                    } else if (name.endsWith(SUFFIX) && name.length() > SUFFIX.length() + 40) {
                        synchronized (lock) {
                            index.put(name.substring(0, name.length() - SUFFIX.length()), new Entry(f.size(), f.modifiedMs()));
                            diskUsed += f.size();
                        }
                    }
                } catch (IOException e) {
                    // a file we cannot read is as good as missing
                }
            }
        } catch (IOException e) {
            LOG.warn("NoteVocal cache folder could not be read", e);
        }
        scanned = true;
        evict();
    }

    private void load(String full) {
        try {
            byte[] bytes = files.read(file(full));
            if (bytes == null) {
                synchronized (lock) {
                    Entry old = index.remove(full);
                    if (old != null) diskUsed -= old.size();
                }
                return;
            }
            String key = full.substring(full.indexOf('-') + 1);
            byte[] digest = java.util.HexFormat.of().parseHex(key.substring(0, 32));
            Clip clip = ClipCodec.decode(digest, bytes);
            if (clip == null) {
                damaged.incrementAndGet();
                delete(full);
                return;
            }
            files.touch(file(full));
            synchronized (lock) {
                remember(key, clip);
                index.put(full, new Entry(bytes.length, System.currentTimeMillis()));
            }
            loaded.incrementAndGet();
        } catch (IOException | RuntimeException e) {
            damaged.incrementAndGet();
            delete(full);
        }
    }

    private void write(ClipKey key, Clip clip) {
        String full = key.note() + "-" + key.full();
        synchronized (lock) {
            if (index.containsKey(full)) return; // already on disk
        }
        try {
            byte[] bytes = ClipCodec.encode(key.digest(), clip);
            files.write(file(full), bytes);
            synchronized (lock) {
                Entry old = index.put(full, new Entry(bytes.length, System.currentTimeMillis()));
                diskUsed += bytes.length - (old == null ? 0 : old.size());
            }
            written.incrementAndGet();
            if (diskUsed > capBytes) evict();
        } catch (IOException e) {
            LOG.warn("NoteVocal cache could not write {}", full, e);
        }
    }

    private void evict() {
        long cap = capBytes;
        List<Map.Entry<String, Entry>> order;
        synchronized (lock) {
            if (diskUsed <= cap) return;
            order = new ArrayList<>(index.entrySet());
        }
        order.sort((a, b) -> Long.compare(a.getValue().used(), b.getValue().used()));
        long target = cap / 10 * 9;
        for (Map.Entry<String, Entry> e : order) {
            synchronized (lock) {
                if (diskUsed <= target) return;
            }
            delete(e.getKey());
            evicted.incrementAndGet();
        }
    }

    private void delete(String full) {
        try {
            files.delete(file(full));
        } catch (IOException e) {
            LOG.warn("NoteVocal cache could not delete {}", full, e);
        }
        synchronized (lock) {
            Entry old = index.remove(full);
            if (old != null) diskUsed -= old.size();
            memory.remove(full.substring(full.indexOf('-') + 1));
            recount();
        }
    }

    private void recount() {
        long used = 0;
        for (Clip c : memory.values()) used += c.bytes();
        memoryUsed = used;
    }

    /** Holds the lock. */
    private void remember(String key, Clip clip) {
        Clip old = memory.put(key, clip);
        if (old != null) memoryUsed -= old.bytes();
        memoryUsed += clip.bytes();
        var it = memory.entrySet().iterator();
        while (memoryUsed > memoryBytes && it.hasNext()) {
            Clip drop = it.next().getValue();
            if (drop == clip) continue;
            memoryUsed -= drop.bytes();
            it.remove();
        }
    }
}
