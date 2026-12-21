package kr.noteblock.notevocal.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Groups note block plays heard in the same instant (a chord) for the 녹음 mode. A group opens with its first hit and
 * takes every hit that follows within {@code windowMs}; it is handed out once that window has passed. The same block
 * twice in a group counts once.
 */
public final class ChordGrouper<T> {
    /** One heard note: when, which block, and its estimated pitch (higher = higher note). */
    public record Hit<T>(double timeMs, T key, float pitch) {
    }

    /** What the user wants done with a chord. */
    public enum Rule {
        ASK("항상 물어보기"), HIGHEST("가장 높은 음"), LOWEST("가장 낮은 음"), SKIP_CHORDS("화음 건너뛰기");

        public final String label;

        Rule(String label) {
            this.label = label;
        }
    }

    private final double windowMs;
    private final List<List<Hit<T>>> open = new ArrayList<>();

    public ChordGrouper(double windowMs) {
        this.windowMs = windowMs;
    }

    public void offer(Hit<T> hit) {
        if (!open.isEmpty()) {
            List<Hit<T>> last = open.getLast();
            if (hit.timeMs() - last.getFirst().timeMs() <= windowMs) {
                for (Hit<T> h : last) if (h.key().equals(hit.key())) return;
                last.add(hit);
                return;
            }
        }
        List<Hit<T>> group = new ArrayList<>(2);
        group.add(hit);
        open.add(group);
    }

    /** The groups whose window has closed by {@code nowMs}, oldest first, each sorted from the highest pitch down. */
    public List<List<Hit<T>>> ready(double nowMs) {
        List<List<Hit<T>>> out = new ArrayList<>();
        while (!open.isEmpty() && nowMs - open.getFirst().getFirst().timeMs() > windowMs) {
            List<Hit<T>> g = open.removeFirst();
            g.sort(Comparator.comparingDouble((Hit<T> h) -> h.pitch()).reversed());
            out.add(g);
        }
        return out;
    }

    public void clear() {
        open.clear();
    }

    /**
     * The block that takes the syllable under {@code rule}, or null when the group is skipped. Returns the sorted group's
     * element; for {@link Rule#ASK} with several hits the caller must ask (see {@link #needsAsking}).
     */
    public static <T> Hit<T> choose(List<Hit<T>> sortedHighFirst, Rule rule) {
        if (sortedHighFirst.size() == 1) return sortedHighFirst.getFirst();
        return switch (rule) {
            case HIGHEST, ASK -> sortedHighFirst.getFirst();
            case LOWEST -> sortedHighFirst.getLast();
            case SKIP_CHORDS -> null;
        };
    }

    public static <T> boolean needsAsking(List<Hit<T>> group, Rule rule) {
        return group.size() > 1 && rule == Rule.ASK;
    }
}
