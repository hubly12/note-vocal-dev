package kr.noteblock.notevocal.client;

import kr.noteblock.notevocal.voice.VocalData;
import kr.noteblock.notevocal.core.VoiceInfo;
import kr.noteblock.notevocal.voice.VoiceParams;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** What the mod knows about the server it is on: voices, the vocal blocks it has heard of, and the edits not yet sent. */
final class VocalState {
    /** The server's voices by id. */
    static final Map<Integer, VoiceInfo> voices = new TreeMap<>();
    /** Vocal blocks the server told us about, by {@code BlockPos.asLong()}. */
    static final Map<Long, VocalData> blocks = new HashMap<>();
    /** Edits waiting for the user's confirmation, in the order they were made; a null value clears the block. */
    static final LinkedHashMap<Long, VocalData> pending = new LinkedHashMap<>();
    static boolean helloed, canEdit;
    /** The protocol the server agreed in its hello (1 until it answers). */
    static int protocol = 1;
    static int maxVoices = 8;
    /** The voice new assignments use. */
    static int currentVoice;
    /** The newest answer of the server to an edit, for the screens. */
    static String lastResult = "";
    static long lastResultTick;
    /** The parameters the newest sing message was sung with (the voice's with the block's own settings on top), for the scripted checks. */
    static VoiceParams lastSingParams;
    /** Bumped on every change of voices, so screens know to refresh. */
    static int voiceVersion;

    private VocalState() {
    }

    static void reset() {
        voices.clear();
        blocks.clear();
        pending.clear();
        helloed = false;
        protocol = 1;
        canEdit = false;
        currentVoice = 0;
        lastResult = "";
        voiceVersion++;
    }

    static void setVoices(List<VoiceInfo> list) {
        voices.clear();
        for (VoiceInfo v : list) voices.put(v.id(), v);
        if (!voices.containsKey(currentVoice)) currentVoice = voices.isEmpty() ? 0 : voices.keySet().iterator().next();
        voiceVersion++;
    }

    static VoiceParams paramsOf(int voiceId) {
        VoiceInfo v = voices.get(voiceId);
        return v == null ? null : v.params();
    }

    static String voiceName(int id) {
        VoiceInfo v = voices.get(id);
        return v == null ? "#" + id : v.name();
    }

    static List<VoiceInfo> voiceList() {
        return new ArrayList<>(voices.values());
    }

    /** The voice after {@code id} in id order (wraps), or 0 when there are none. */
    static int nextVoice(int id, int step) {
        List<Integer> ids = new ArrayList<>(voices.keySet());
        if (ids.isEmpty()) return 0;
        int i = ids.indexOf(id);
        return ids.get(Math.floorMod((i < 0 ? 0 : i) + step, ids.size()));
    }

    static boolean mine(VoiceInfo v, UUID me) {
        return me != null && me.equals(v.owner());
    }

    /** The data a block currently shows: the pending edit if any, else what the server said. {@code null} = no data. */
    static VocalData shown(long pos) {
        if (pending.containsKey(pos)) return pending.get(pos);
        return blocks.get(pos);
    }
}
