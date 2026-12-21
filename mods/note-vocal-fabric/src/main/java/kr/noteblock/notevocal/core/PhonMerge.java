package kr.noteblock.notevocal.core;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.voice.Pronouncer;

import kr.noteblock.notevocal.voice.Pronouncer.Piece;
import java.util.ArrayList;
import java.util.List;

/**
 * Puts several sung syllables onto one note ("fire" sung on one note although the dictionary has two, "to you" on one note): one vowel is
 * kept, the stressed one (a plain vowel over an r-coloured one, the first when equal), and every consonant stays, in order, before or after it. The vowels that
 * are given up are dropped, except an r-coloured vowel, which stays as the consonant r.
 */
public final class PhonMerge {
    private PhonMerge() {
    }

    /** The syllable made of {@code pieces}; its spelling is theirs joined, cut to {@code maxBytes} of UTF-8. */
    public static Piece merge(List<Piece> pieces, int maxBytes) {
        StringBuilder text = new StringBuilder();
        for (Piece p : pieces) if (!p.text().equals("~")) text.append(p.text());
        if (text.isEmpty()) text.append('~');
        String label = Chars.cut(text.toString(), maxBytes);
        // the vowel that stays: the stressed one; between equals a plain vowel over an r-coloured one; then the first
        int chosen = -1, best = -1;
        for (int i = 0; i < pieces.size(); i++) {
            String[] part = split(pieces.get(i).phon());
            if (part == null) continue;
            int rank = (pieces.get(i).stress() == 1 ? 4 : pieces.get(i).stress() == 2 ? 2 : 0) + (rhotic(part[1]) == null ? 1 : 0);
            if (rank > best) {
                best = rank;
                chosen = i;
            }
        }
        if (chosen < 0) return new Piece(label, "", 0);
        List<String> onset = new ArrayList<>(), coda = new ArrayList<>();
        String nucleus = "";
        for (int i = 0; i < pieces.size(); i++) {
            String[] part = split(pieces.get(i).phon());
            if (part == null) continue;
            List<String> target = i < chosen ? onset : coda;
            if (i <= chosen) addAll(onset, part[0]);
            else addAll(coda, part[0]);
            if (i == chosen) {
                nucleus = part[1];
            } else {
                String r = rhotic(part[1]);
                if (r != null) target.add(r);
            }
            if (i < chosen) addAll(onset, part[2]);
            else addAll(coda, part[2]);
        }
        String phon = String.join(".", onset) + "|" + nucleus + "|" + String.join(".", coda);
        if (phon.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > VocalData.MAX_PHON_BYTES) phon = "";
        return new Piece(label, phon, pieces.get(chosen).stress());
    }

    private static void addAll(List<String> out, String joined) {
        for (String s : joined.split("\\.")) if (!s.isEmpty()) out.add(s);
    }

    private static String[] split(String phon) {
        if (phon.isEmpty()) return null;
        String[] p = phon.split("\\|", -1);
        return p.length == 3 ? p : null;
    }

    /** The consonant an r-coloured vowel leaves behind when it is not the one that is sung, else null. */
    private static String rhotic(String vowel) {
        return vowel.equals("ɚ") || vowel.equals("ɝ") ? "ɹ" : null;
    }
}
