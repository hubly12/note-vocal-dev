package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.client.VocalAudio;
import kr.noteblock.notevocal.api.AudioHost;
import kr.noteblock.notevocal.voice.WordLines;
import kr.noteblock.notevocal.voice.Pronouncer;
import kr.noteblock.notevocal.voice.Pronouncer.Piece;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The lyric splitter's link to the native engine: the pronouncing dictionary (CMUdict, bundled gzipped in the jar, about 0.9 MB) is handed to the
 * engine the first time an English word is looked up, never before; answers are remembered per word so typing in the lyric box costs nothing.
 */
final class Phonetics {
    private static final Logger LOG = LoggerFactory.getLogger("notevocal");
    private static final Map<String, List<Piece>>[] MEMO = newMemo();
    private static volatile boolean dictionaryTried;
    /** How long the dictionary took to load and its size once expanded, for the log and the docs. */
    static volatile long loadMillis, expandedBytes;

    private Phonetics() {
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Piece>>[] newMemo() {
        return new Map[] {new HashMap<String, List<Piece>>(), new HashMap<String, List<Piece>>(), new HashMap<String, List<Piece>>()};
    }

    /** The pronouncer for lyric language {@code lang} (0 English, 1 Spanish, 2 Turkish), or null while the engine is not loaded. */
    static synchronized Pronouncer pronouncer(int lang) {
        if (!VocalAudio.available()) return null;
        AudioHost.Natives lib = VocalAudio.host().natives();
        Map<String, List<Piece>> memo = MEMO[lang];
        // the dictionary is loaded when the first English word is looked up, not when a lyric (Korean, say) has no Latin words at all
        return w -> {
            synchronized (Phonetics.class) {
                if (lang == 0) ensureDictionary(lib);
                List<Piece> known = memo.get(w);
                if (known != null) return known;
                List<Piece> read = WordLines.parse(lib.word(w, lang));
                // an empty answer (a failed call, a dictionary not ready) is not remembered: the word is asked again next time instead of being
                // sung from its bare spelling for the rest of the session
                if (!read.isEmpty()) memo.put(w, read);
                return read;
            }
        };
    }

    private static void ensureDictionary(AudioHost.Natives lib) {
        if (dictionaryTried) return;
        dictionaryTried = true;
        long t0 = System.nanoTime();
        try (InputStream in = Phonetics.class.getResourceAsStream("/notevocal/cmudict.txt.gz")) {
            if (in == null) throw new IOException("cmudict.txt.gz is not in the jar");
            byte[] text = new GZIPInputStream(in, 1 << 16).readAllBytes();
            lib.loadEnglish(text);
            expandedBytes = text.length;
            loadMillis = (System.nanoTime() - t0) / 1_000_000;
            LOG.info("NoteVocal loaded the English pronouncing dictionary: {} KB of text in {} ms", text.length / 1024, loadMillis);
        } catch (IOException | RuntimeException e) {
            LOG.warn("NoteVocal could not load the English dictionary; English words use the spelling rules", e);
        }
    }

    /**
     * Loads the English dictionary and warms the native word splitter on the audio worker thread (at join), so the first lyric a player pastes does
     * not wait about 100 ms on the game thread. The host's worker thread runs it.
     */
    static void warmAsync() {
        if (!VocalAudio.available()) return;
        AudioHost.Natives lib = VocalAudio.host().natives();
        VocalAudio.host().worker().run(() -> {
            synchronized (Phonetics.class) {
                ensureDictionary(lib);
            }
            lib.word("baby", 0);
        });
    }

    /** Forgets the remembered words (a new dictionary, tests). */
    static synchronized void forget() {
        for (Map<String, List<Piece>> m : MEMO) m.clear();
    }
}
