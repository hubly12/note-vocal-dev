package kr.noteblock.notevocal.voice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides, per voice, when a sung note starts, glides, is re-attacked and is released (contract section 2). Pure logic on
 * a caller-supplied clock in milliseconds, one thread only.
 *
 * <ul>
 *   <li>legato (0) and detached (1) hold until the next note of the same voice or {@link #HOLD_MAX_MS}; fixed (2) lasts
 *       {@code lengthMs}.</li>
 *   <li>The mode of the note that is <em>sounding</em> decides how the next note of that voice starts: after a legato note it
 *       glides ({@code legato = true}); after a detached or fixed note that still sounds it is a fresh attack. A note
 *       already released also starts afresh.</li>
 *   <li>Two notes of one voice in the same group (the same game tick): the later wins; the earlier is dropped when
 *       it has not been released yet, which is how the engine sees it: a fresh attack replaces it.</li>
 * </ul>
 */
public final class NoteScheduler {
    public static final double HOLD_MAX_MS = 4000;
    /** The native engine slides the pitch for this long after note_off before it releases, so a fixed note with a bend out is released this much early. */
    public static final double BEND_OUT_MS = 150;

    /** An instruction for the voice's engine. {@code note} is null for a release. */
    public record Action(double atMs, int voiceId, Note note) {
        public boolean isRelease() {
            return note == null;
        }
    }

    /** A note start: the syllable and pitch (transpose already applied) and how it joins what sounds. */
    public record Note(String syllable, float midi, boolean legato, boolean melisma, float bendInSemitones,
                       float bendOutSemitones, VocalData data) {
    }

    private static final class State {
        boolean sounding;
        double releaseAtMs;
        int mode;
        long group;
    }

    private final Map<Integer, State> states = new HashMap<>();

    /** A note for {@code voiceId} at {@code nowMs}; {@code group} is any number equal for notes of one tick. */
    public List<Action> sing(int voiceId, VocalData data, float midi, double nowMs, long group) {
        List<Action> out = new ArrayList<>(2);
        expire(nowMs, out);
        State s = states.computeIfAbsent(voiceId, k -> new State());
        boolean glide = s.sounding && s.group != group && s.mode == VocalData.LEGATO;
        out.add(new Action(nowMs, voiceId, new Note(data.singText(), midi, glide, data.melisma(),
            data.bendIn() / 4f, data.bendOut() / 4f, data)));
        s.sounding = true;
        s.mode = data.lengthMode();
        s.group = group;
        s.releaseAtMs = nowMs + (data.lengthMode() == VocalData.FIXED ? Math.max(20, data.lengthMs() - (data.bendOut() != 0 ? BEND_OUT_MS : 0)) : HOLD_MAX_MS);
        return out;
    }

    /** Whether a note of {@code voiceId} in {@code group} at {@code nowMs} would glide (call after {@link #advance}). */
    public boolean wouldGlide(int voiceId, int nextMode, long group) {
        State s = states.get(voiceId);
        return s != null && s.sounding && s.group != group && s.mode == VocalData.LEGATO;
    }

    /** Releases every note whose time has come by {@code nowMs}. */
    public List<Action> advance(double nowMs) {
        List<Action> out = new ArrayList<>(2);
        expire(nowMs, out);
        return out;
    }

    /** The next release time, or NaN when nothing sounds. */
    public double nextRelease() {
        double next = Double.NaN;
        for (State s : states.values()) if (s.sounding && (Double.isNaN(next) || s.releaseAtMs < next)) next = s.releaseAtMs;
        return next;
    }

    /** Releases everything now (stop, disconnect). */
    public List<Action> releaseAll(double nowMs) {
        List<Action> out = new ArrayList<>(2);
        for (Map.Entry<Integer, State> e : states.entrySet())
            if (e.getValue().sounding) {
                e.getValue().sounding = false;
                out.add(new Action(nowMs, e.getKey(), null));
            }
        return out;
    }

    /** Releases one voice now (a preview restarting). */
    public List<Action> release(int voiceId, double nowMs) {
        State s = states.get(voiceId);
        if (s == null || !s.sounding) return List.of();
        s.sounding = false;
        return List.of(new Action(nowMs, voiceId, null));
    }

    /** The voice lost its engine (taken by another voice): forget its state without a release. */
    public void forget(int voiceId) {
        states.remove(voiceId);
    }

    public boolean sounding(int voiceId) {
        State s = states.get(voiceId);
        return s != null && s.sounding;
    }

    private void expire(double nowMs, List<Action> out) {
        for (Map.Entry<Integer, State> e : states.entrySet()) {
            State s = e.getValue();
            if (s.sounding && s.releaseAtMs <= nowMs) {
                s.sounding = false;
                out.add(new Action(s.releaseAtMs, e.getKey(), null));
            }
        }
        // Releases of several voices come in time order.
        out.sort((a, b) -> Double.compare(a.atMs(), b.atMs()));
    }
}
