package kr.noteblock.notevocal.dev;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The keys the loader trusts, from {@code notevocal/dev/pins.json} inside the loader jar (the file is the same one the publishing tool keeps
 * in config/devchannel/pins.json): the owner's security key(s) that sign manifests, and the audit log's stream, collector and witness keys.
 */
public record Pins(List<Signer> signers, String stream, Key streamKey, List<Key> collectors, List<Key> witnesses) {
    /** An {@code sk-ssh-ed25519@openssh.com} public key as the OpenSSH blob; {@code uv} also demands the PIN flag. */
    public record Signer(String id, byte[] blob, boolean uv) {
    }

    /** An audit key: {@code keyId} as the records name it, {@code pub} the raw 32 bytes. */
    public record Key(String keyId, byte[] pub) {
    }

    public static Pins parse(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        if (o.get("schema").getAsInt() != 1) throw new IllegalArgumentException("unknown pins schema");
        List<Signer> signers = new ArrayList<>();
        for (JsonElement e : o.getAsJsonArray("signers")) {
            JsonObject s = e.getAsJsonObject();
            if (!SshSig.SK_TYPE.equals(s.get("type").getAsString())) throw new IllegalArgumentException("only sk-ssh-ed25519 signers are pinned");
            signers.add(new Signer(s.get("id").getAsString(), Base64.getDecoder().decode(s.get("key").getAsString()), s.has("uv") && s.get("uv").getAsBoolean()));
        }
        JsonObject a = o.getAsJsonObject("audit");
        return new Pins(List.copyOf(signers), a.get("stream").getAsString(), key(a.get("streamKey") != null && a.get("streamKey").isJsonObject() ? a.getAsJsonObject("streamKey") : null), keys(a.getAsJsonArray("collector")),
            keys(a.getAsJsonArray("witness")));
    }

    public static Pins parse(byte[] json) {
        return parse(new String(json, StandardCharsets.UTF_8));
    }

    private static List<Key> keys(JsonArray a) {
        List<Key> out = new ArrayList<>();
        for (JsonElement e : a) out.add(key(e.getAsJsonObject()));
        return List.copyOf(out);
    }

    /** An empty key object (the owner has not generated the key yet) is no key. */
    private static Key key(JsonObject o) {
        if (o == null || !o.has("key_id") || !o.has("pub")) return new Key("", new byte[0]);
        return new Key(o.get("key_id").getAsString(), Base64.getDecoder().decode(o.get("pub").getAsString()));
    }
}
