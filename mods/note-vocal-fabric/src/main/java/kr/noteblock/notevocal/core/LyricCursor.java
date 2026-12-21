package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.Pronouncer;

import java.util.ArrayList;
import java.util.List;

/**
 * A lyric split into notes with a cursor on the current one (the 직접 지정 and 녹음 modes).
 *
 * <p>Rules: see {@link LyricParser}. The list can change while the lyric is sung through: {@link #mergeNext()} puts the next syllable on the
 * current note and {@link #hold()} holds the current one over the next note; both are undone with {@link #snapshot()} and
 * {@link #restore}.
 */
public final class LyricCursor {
    /**
     * One note of the lyric. {@code melisma} syllables have no text; {@code phon} is how the syllable is pronounced (empty = the spelling is
     * sung); {@code word} and {@code line} say where it came from (the preview and the status line group by them).
     */
    public record Syllable(String text, boolean melisma, String phon, int word, int line) {
        public Syllable(String text, boolean melisma) {
            this(text, melisma, "", 0, 0);
        }

        public String label() {
            return melisma ? "~" : text;
        }
    }

    /** The state of the lyric at one moment: the notes and where the cursor was. */
    public record Snapshot(List<Syllable> syllables, int position) {
    }

    private List<Syllable> syllables;
    private int position;

    /** Splits {@code line} without a pronouncer: Latin words are cut into chunks of at most 8 bytes at their hyphens. */
    public LyricCursor(String line) {
        this(parse(line));
    }

    public LyricCursor(List<Syllable> syllables) {
        this.syllables = List.copyOf(syllables);
    }

    public static List<Syllable> parse(String line) {
        return new LyricParser(null).parse(LyricText.clean(line, false));
    }

    public List<Syllable> syllables() {
        return syllables;
    }

    public int size() {
        return syllables.size();
    }

    public int position() {
        return position;
    }

    public boolean done() {
        return position >= syllables.size();
    }

    /** The syllable under the cursor, or null at the end. */
    public Syllable current() {
        return done() ? null : syllables.get(position);
    }

    public Syllable at(int index) {
        return syllables.get(index);
    }

    /** Moves past the current syllable (assigned or skipped); false at the end. */
    public boolean advance() {
        if (done()) return false;
        position++;
        return true;
    }

    /** Moves back one syllable; false at the start. */
    public boolean back() {
        if (position == 0) return false;
        position--;
        return true;
    }

    public void seek(int index) {
        position = Math.max(0, Math.min(syllables.size(), index));
    }

    public Snapshot snapshot() {
        return new Snapshot(syllables, position);
    }

    public void restore(Snapshot s) {
        syllables = s.syllables();
        position = s.position();
    }

    /** Whether {@link #mergeNext()} has something to do: a current and a next syllable. */
    public boolean canMerge() {
        return position + 1 < syllables.size();
    }

    /**
     * The next syllable goes onto the current note: one vowel is kept (see {@link PhonMerge}), the spelling is both joined, and the note
     * after the current one is what was after the next. A melisma next to a syllable is absorbed by it.
     */
    public boolean mergeNext() {
        if (!canMerge()) return false;
        Syllable c = syllables.get(position), n = syllables.get(position + 1);
        Syllable merged;
        if (n.melisma()) merged = c;
        else if (c.melisma()) merged = n;
        else {
            List<Pronouncer.Piece> pieces = List.of(new Pronouncer.Piece(c.text(), c.phon(), 1), new Pronouncer.Piece(n.text(), n.phon(), 0));
            Pronouncer.Piece m = c.phon().isEmpty() || n.phon().isEmpty() ? new Pronouncer.Piece(Chars.cut(c.text() + n.text(), VocalData.MAX_SYLLABLE_BYTES), c.phon(), 1)
                : PhonMerge.merge(pieces, VocalData.MAX_SYLLABLE_BYTES);
            merged = new Syllable(m.text(), false, m.phon(), c.word(), c.line());
        }
        List<Syllable> next = new ArrayList<>(syllables.size() - 1);
        next.addAll(syllables.subList(0, position));
        next.add(merged);
        next.addAll(syllables.subList(position + 2, syllables.size()));
        syllables = List.copyOf(next);
        return true;
    }

    /**
     * The syllable sung last is held over the next note: a melisma ({@code ~}) is put at the cursor, so the next block takes it and the
     * syllable now under the cursor comes after. What {@code ~} typed after the syllable does, decided while clicking through the song.
     */
    public boolean hold() {
        Syllable at = position < syllables.size() ? syllables.get(position) : null;
        Syllable before = position > 0 ? syllables.get(position - 1) : at;
        List<Syllable> next = new ArrayList<>(syllables.size() + 1);
        next.addAll(syllables.subList(0, position));
        next.add(new Syllable("", true, "", before == null ? 0 : before.word(), before == null ? 0 : before.line()));
        next.addAll(syllables.subList(position, syllables.size()));
        syllables = List.copyOf(next);
        return true;
    }

    /** The line as {@code 학교 [종] 이 ...} with the current syllable in brackets, for the status line. */
    public String render(int before, int after) {
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, position - before), to = Math.min(syllables.size(), position + after + 1);
        if (from > 0) sb.append("… ");
        for (int i = from; i < to; i++) {
            String l = syllables.get(i).label();
            sb.append(i == position ? "[" + l + "]" : l).append(' ');
        }
        if (to < syllables.size()) sb.append('…');
        return sb.toString().trim();
    }
}
