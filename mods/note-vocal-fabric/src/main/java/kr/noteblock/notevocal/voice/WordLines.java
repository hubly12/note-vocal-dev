package kr.noteblock.notevocal.voice;

import java.util.ArrayList;
import java.util.List;
import kr.noteblock.notevocal.voice.Pronouncer.Piece;

/** The native word splitter's answer ({@code spelling TAB pronunciation TAB stress LF} per syllable) as pieces. */
public final class WordLines {
    private WordLines() {
    }

    public static List<Piece> parse(String lines) {
        List<Piece> pieces = new ArrayList<>();
        for (String line : lines.split("\n")) {
            if (line.isEmpty()) continue;
            String[] f = line.split("\t", -1);
            if (f.length != 3) continue;
            try {
                pieces.add(new Piece(f[0], f[1], Integer.parseInt(f[2].strip())));
            } catch (NumberFormatException bad) {
                // a line we cannot read is skipped
            }
        }
        return pieces;
    }
}
