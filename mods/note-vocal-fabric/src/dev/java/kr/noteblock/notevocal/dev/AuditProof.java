package kr.noteblock.notevocal.dev;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * {@code manifest.proof.json}: the signed audit record of the release, its RFC 9162 inclusion in a collector checkpoint, and the witness's cosignature
 * of that checkpoint (docs/devchannel.md). The hashed text of every object travels as a JSON string ({@code body_jcs}); nothing is re-canonicalised.
 */
final class AuditProof {
    private static final long RECORD_SKEW_MS = 600_000, CKPT_FUTURE_MS = 120_000;
    private static final String CTX_RECORD = "mcvps-audit/1/record", CTX_CKPT = "mcvps-audit/1/checkpoint", CTX_COSIG = "mcvps-audit/1/cosig";

    private AuditProof() {
    }

    /** Verifies the proof for {@code manifestRaw}/{@code manifest}; every failure is a PROOF refusal. */
    static void verify(byte[] proofRaw, byte[] manifestRaw, Manifest manifest, Pins pins, long nowMs) throws Refusal {
        try {
            verify0(proofRaw, manifestRaw, manifest, pins, nowMs);
        } catch (Refusal r) {
            throw r;
        } catch (RuntimeException | NoSuchAlgorithmException e) { // malformed proof input is a refusal, never a crash
            throw new Refusal(Refusal.Stage.PROOF, "malformed proof: " + e, e);
        }
    }

    private static void verify0(byte[] proofRaw, byte[] manifestRaw, Manifest manifest, Pins pins, long nowMs) throws Refusal, NoSuchAlgorithmException {
        JsonObject p = JsonParser.parseString(new String(proofRaw, StandardCharsets.UTF_8)).getAsJsonObject();
        if (Manifest.integer(p.get("schema")) != 1) throw fail("unknown proof schema");
        JsonObject recordObj = p.getAsJsonObject("record"), ckptObj = p.getAsJsonObject("checkpoint"), cosigObj = p.getAsJsonObject("cosig"),
            inclusion = p.getAsJsonObject("inclusion");
        String recordText = recordObj.get("body_jcs").getAsString(), ckptText = ckptObj.get("body_jcs").getAsString(), cosigText = cosigObj.get("body_jcs").getAsString();
        JsonObject rec = JsonParser.parseString(recordText).getAsJsonObject(), ck = JsonParser.parseString(ckptText).getAsJsonObject(),
            cs = JsonParser.parseString(cosigText).getAsJsonObject();
        List<byte[]> path = new ArrayList<>();
        for (JsonElement e : inclusion.getAsJsonArray("path")) path.add(HexFormat.of().parseHex(e.getAsString()));
        String msha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(manifestRaw));
        if (!p.get("manifest_sha256").getAsString().equals(msha)) throw fail("proof is for another manifest");
        Pins.Key sk = pins.streamKey();
        if (sk.pub().length != 32) throw fail("no audit stream key is pinned yet");
        if (!pins.stream().equals(str(rec, "stream")) || !"release".equals(str(rec, "event")) || !sk.keyId().equals(str(rec, "key_id")))
            throw fail("proof record is not a devrelease release record of the pinned key");
        JsonObject d = rec.getAsJsonObject("data");
        if (!"notevocal-dev".equals(str(d, "channel")) || Manifest.integer(d.get("manifest_seq")) != manifest.seq() || !msha.equals(str(d, "manifest_sha256")))
            throw fail("proof record does not name this manifest");
        long recTs = Manifest.integer(rec.get("ts"));
        if (Math.abs(recTs - manifest.issuedMs()) > RECORD_SKEW_MS) throw fail("audit record time is far from the manifest's issue time");
        byte[] rh = checkSig(sk.pub(), CTX_RECORD, recordText, recordObj.get("sig").getAsString(), "record");
        long index = Manifest.integer(inclusion.get("index")), size = Manifest.integer(inclusion.get("size"));
        byte[] root = root(index, size, rh, path);
        if (root == null) throw fail("inclusion path does not fit");
        byte[] ch = checkSig(pinned(pins.collectors(), str(ck, "key_id")), CTX_CKPT, ckptText, ckptObj.get("sig").getAsString(), "checkpoint");
        JsonObject entry = null;
        for (JsonElement e : ck.getAsJsonArray("streams")) {
            JsonObject s = e.getAsJsonObject();
            if (str(rec, "stream").equals(str(s, "stream")) && str(rec, "boot").equals(str(s, "boot"))) entry = s;
        }
        long recSeq = Manifest.integer(rec.get("seq"));
        if (entry == null) throw fail("checkpoint does not contain the record");
        long from = Manifest.integer(entry.get("from")), to = Manifest.integer(entry.get("to"));
        if (recSeq < from || recSeq > to || to - from + 1 != size || recSeq - from != index || !HexFormat.of().formatHex(root).equals(str(entry, "root")))
            throw fail("checkpoint does not contain the record");
        long ckTs = Manifest.integer(ck.get("ts"));
        if (ckTs < recTs || ckTs > nowMs + CKPT_FUTURE_MS) throw fail("checkpoint time is implausible");
        if (!"cosig".equals(str(cs, "obj")) || Manifest.integer(cs.get("ckpt")) != Manifest.integer(ck.get("id"))
            || !HexFormat.of().formatHex(ch).equals(str(cs, "ckpt_hash"))) throw fail("cosignature is for another checkpoint");
        checkSig(pinned(pins.witnesses(), str(cs, "key_id")), CTX_COSIG, cosigText, cosigObj.get("sig").getAsString(), "witness cosignature");
        if (Manifest.integer(cs.get("ts")) < ckTs) throw fail("cosignature predates the checkpoint");
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }

    private static byte[] pinned(List<Pins.Key> keys, String keyId) throws Refusal {
        for (Pins.Key k : keys) if (k.keyId().equals(keyId) && k.pub().length == 32) return k.pub();
        throw fail("key " + keyId + " is not pinned");
    }

    /** Ed25519 over {@code ctx || 0 || SHA-256(text)}; returns that hash. */
    private static byte[] checkSig(byte[] pub, String ctx, String text, String sigB64, String what) throws Refusal, NoSuchAlgorithmException {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        byte[] sig = Base64.getDecoder().decode(sigB64);
        if (!Ed25519.verify(pub, SshSig.concat(ctx.getBytes(StandardCharsets.US_ASCII), new byte[] {0}, h), sig)) throw fail("bad " + what + " signature");
        return h;
    }

    /** RFC 9162 section 2.1.3.2: the tree root a leaf of {@code index} in a tree of {@code size} leaves proves, or null when the path does not fit. */
    static byte[] root(long index, long size, byte[] recordHash, List<byte[]> path) throws NoSuchAlgorithmException {
        if (index < 0 || index >= size) return null;
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        long fn = index, sn = size - 1;
        sha.update((byte) 0);
        byte[] r = sha.digest(recordHash);
        for (byte[] p : path) {
            if (sn == 0) return null;
            sha.update((byte) 1);
            if ((fn & 1) == 1 || fn == sn) {
                sha.update(p);
                sha.update(r);
                r = sha.digest();
                if ((fn & 1) == 0) {
                    while ((fn & 1) == 0 && fn != 0) {
                        fn >>= 1;
                        sn >>= 1;
                    }
                }
            } else {
                sha.update(r);
                sha.update(p);
                r = sha.digest();
            }
            fn >>= 1;
            sn >>= 1;
        }
        return sn == 0 ? r : null;
    }

    private static Refusal fail(String why) {
        return new Refusal(Refusal.Stage.PROOF, why);
    }
}
