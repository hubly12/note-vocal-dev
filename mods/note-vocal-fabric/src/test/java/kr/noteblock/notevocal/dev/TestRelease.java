package kr.noteblock.notevocal.dev;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.EdECPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * Builds signed releases for tests with software keys: an {@code sk-ssh-ed25519} SSHSIG (what a security key produces, flags chosen by the test),
 * and the audit proof (record, two-leaf Merkle tree, checkpoint, cosignature). The keys are generated per run and never leave the test.
 */
final class TestRelease {
    final KeyPair signer, backup, stream, collector, witness;
    static final String APP = "ssh:notevocal-dev";

    TestRelease() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("Ed25519");
        signer = g.generateKeyPair();
        backup = g.generateKeyPair();
        stream = g.generateKeyPair();
        collector = g.generateKeyPair();
        witness = g.generateKeyPair();
    }

    static byte[] raw(KeyPair k) {
        EdECPublicKey p = (EdECPublicKey) k.getPublic();
        byte[] be = p.getPoint().getY().toByteArray(), out = new byte[32];
        for (int i = 0; i < be.length && i < 32; i++) out[i] = be[be.length - 1 - i];
        if (p.getPoint().isXOdd()) out[31] |= (byte) 0x80;
        return out;
    }

    static byte[] blob(KeyPair k) {
        return SshSig.concat(SshSig.string(SshSig.SK_TYPE.getBytes(StandardCharsets.US_ASCII)), SshSig.string(raw(k)), SshSig.string(APP.getBytes(StandardCharsets.US_ASCII)));
    }

    static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    static String keyId(String principal, byte[] pub) {
        return principal + ":" + HexFormat.of().formatHex(sha256(pub)).substring(0, 16);
    }

    Pins pins() {
        JsonObject o = new JsonObject();
        o.addProperty("schema", 1);
        JsonArray signers = new JsonArray();
        for (var e : List.of(java.util.Map.entry("primary", signer), java.util.Map.entry("backup", backup))) {
            JsonObject s = new JsonObject();
            s.addProperty("id", e.getKey());
            s.addProperty("type", SshSig.SK_TYPE);
            s.addProperty("key", b64(blob(e.getValue())));
            s.addProperty("uv", true);
            signers.add(s);
        }
        o.add("signers", signers);
        JsonObject audit = new JsonObject();
        audit.addProperty("stream", "devrelease");
        audit.add("streamKey", key("devrelease", stream));
        JsonArray c = new JsonArray(), w = new JsonArray();
        c.add(key("collector", collector));
        w.add(key("witness-rpi1", witness));
        audit.add("collector", c);
        audit.add("witness", w);
        o.add("audit", audit);
        return Pins.parse(o.toString());
    }

    private static JsonObject key(String principal, KeyPair k) {
        JsonObject o = new JsonObject();
        o.addProperty("key_id", keyId(principal, raw(k)));
        o.addProperty("pub", b64(raw(k)));
        return o;
    }

    /** Knobs of one release. */
    static final class Spec {
        int seq = 1;
        long issuedMs = 1_797_000_000_000L;
        int validDays = 30;
        List<String> allow = List.of(PLAYER);
        /** How the tester list is written: PLAIN (allow, the 0.2.1 form), HASHED (allow_hashed), BOTH or NEITHER (both refused). */
        Allow form = Allow.PLAIN;
        String salt = "00112233445566778899aabbccddeeff";
        /** HASHED: hash the list with this other salt than the one the manifest states (so nobody matches). */
        String hashSalt;
        List<Integer> revoked = List.of();
        List<String> mc = List.of("26.3", "26.4");
        String loaderMin = "0.1.0";
        String version = "0.5.0-dev.1";
        byte[] jar = new byte[] {1};
        boolean requiresRestart;
        int flags = 0x05;
        String namespace = "notevocal-dev";
        /** {@code module.source} as the manifest carries it (a JSON object text), or null; {@code unknownFields} adds fields this loader has never heard of. */
        String source;
        boolean unknownFields;
        KeyPair signWith;
        /** The signed native of this platform: its bytes (null: the release has no natives), and what the manifest says about them (a wrong value is a test of the refusal). */
        byte[] nativeBytes;
        String nativeVersion = "0.1.1";
        int nativeAbi = 1;
        long nativeSize = -1;
        String nativeSha;
    }

    enum Allow { PLAIN, HASHED, BOTH, NEITHER }

    static JsonObject hashedList(List<String> uuids, String statedSalt, String hashSalt) {
        JsonObject h = new JsonObject();
        h.addProperty("salt", statedSalt);
        JsonArray sums = new JsonArray();
        uuids.stream().map(u -> Manifest.Hashed.hash(hashSalt == null ? statedSalt : hashSalt, u)).sorted().forEach(sums::add);
        h.add("sha256", sums);
        return h;
    }

    static final String PLAYER = "11111111-2222-4333-8444-555555555555";

    Release.Files release(Spec s) throws Exception {
        JsonObject m = new JsonObject();
        m.addProperty("schema", 1);
        m.addProperty("channel", "notevocal-dev");
        m.addProperty("seq", s.seq);
        m.addProperty("issued", iso(s.issuedMs));
        m.addProperty("expires", iso(s.issuedMs + s.validDays * 86_400_000L));
        JsonObject loader = new JsonObject();
        loader.addProperty("min", s.loaderMin);
        m.add("loader", loader);
        m.add("mc", array(s.mc));
        JsonObject mod = new JsonObject();
        mod.addProperty("version", s.version);
        mod.addProperty("url", "notevocal-module-" + s.version + ".jar");
        mod.addProperty("sha256", Release.sha256(s.jar));
        mod.addProperty("size", s.jar.length);
        mod.addProperty("requiresRestart", s.requiresRestart);
        if (s.source != null) mod.add("source", com.google.gson.JsonParser.parseString(s.source));
        if (s.unknownFields) {
            mod.addProperty("futureModuleField", 7);
            m.addProperty("futureTopField", "x");
            JsonObject extra = new JsonObject();
            extra.addProperty("a", 1);
            m.add("futureObject", extra);
        }
        m.add("module", mod);
        if (s.nativeBytes != null) {
            JsonObject n = new JsonObject(), files = new JsonObject(), f = new JsonObject();
            n.addProperty("version", s.nativeVersion);
            n.addProperty("abi", s.nativeAbi);
            f.addProperty("url", "note_vocal-" + s.nativeVersion + ".bin");
            f.addProperty("size", s.nativeSize >= 0 ? s.nativeSize : s.nativeBytes.length);
            f.addProperty("sha256", s.nativeSha != null ? s.nativeSha : Release.sha256(s.nativeBytes));
            files.add(kr.noteblock.notevocal.audio.NativeLoader.platformKey(), f);
            n.add("files", files);
            m.add("natives", n);
        }
        if (s.form == Allow.PLAIN || s.form == Allow.BOTH) m.add("allow", array(s.allow));
        if (s.form == Allow.HASHED || s.form == Allow.BOTH) m.add("allow_hashed", hashedList(s.allow, s.salt, s.hashSalt));
        JsonArray rev = new JsonArray();
        s.revoked.forEach(rev::add);
        m.add("revoked", rev);
        m.add("notes", array(List.of("테스트")));
        byte[] manifest = (m.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        String msha = Release.sha256(manifest);
        long ts = s.issuedMs;
        String boot = "01a2658b-f200-7a3d-bccd-94dc2483216c";
        byte[] genesisHash = sha256(("genesis" + s.seq).getBytes(StandardCharsets.UTF_8));
        JsonObject rec = new JsonObject();
        rec.addProperty("stream", "devrelease");
        rec.addProperty("event", "release");
        rec.addProperty("key_id", keyId("devrelease", raw(stream)));
        rec.addProperty("boot", boot);
        rec.addProperty("seq", 1);
        rec.addProperty("ts", ts);
        JsonObject data = new JsonObject();
        data.addProperty("channel", "notevocal-dev");
        data.addProperty("manifest_seq", s.seq);
        data.addProperty("manifest_sha256", msha);
        rec.add("data", data);
        String recText = rec.toString();
        byte[] rh = sha256(recText.getBytes(StandardCharsets.UTF_8));
        byte[] left = sha256(SshSig.concat(new byte[] {0}, genesisHash)), right = sha256(SshSig.concat(new byte[] {0}, rh));
        byte[] root = sha256(SshSig.concat(new byte[] {1}, left, right));
        JsonObject ck = new JsonObject();
        ck.addProperty("id", 1000 + s.seq);
        ck.addProperty("key_id", keyId("collector", raw(collector)));
        ck.addProperty("ts", ts + 40_000);
        JsonArray streams = new JsonArray();
        JsonObject entry = new JsonObject();
        entry.addProperty("stream", "devrelease");
        entry.addProperty("boot", boot);
        entry.addProperty("from", 0);
        entry.addProperty("to", 1);
        entry.addProperty("root", HexFormat.of().formatHex(root));
        streams.add(entry);
        ck.add("streams", streams);
        String ckText = ck.toString();
        byte[] ch = sha256(ckText.getBytes(StandardCharsets.UTF_8));
        JsonObject cs = new JsonObject();
        cs.addProperty("obj", "cosig");
        cs.addProperty("ckpt", 1000 + s.seq);
        cs.addProperty("ckpt_hash", HexFormat.of().formatHex(ch));
        cs.addProperty("key_id", keyId("witness-rpi1", raw(witness)));
        cs.addProperty("ts", ts + 41_500);
        String csText = cs.toString();
        JsonObject proof = new JsonObject();
        proof.addProperty("schema", 1);
        proof.addProperty("manifest_sha256", msha);
        proof.add("record", signed(recText, stream, "mcvps-audit/1/record"));
        JsonObject inc = new JsonObject();
        inc.addProperty("index", 1);
        inc.addProperty("size", 2);
        JsonArray path = new JsonArray();
        path.add(HexFormat.of().formatHex(left));
        inc.add("path", path);
        proof.add("inclusion", inc);
        proof.add("checkpoint", signed(ckText, collector, "mcvps-audit/1/checkpoint"));
        proof.add("cosig", signed(csText, witness, "mcvps-audit/1/cosig"));
        String sig = sshsig(s.signWith == null ? signer : s.signWith, manifest, s.flags, s.namespace);
        return new Release.Files(manifest, sig, proof.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static JsonArray array(List<String> l) {
        JsonArray a = new JsonArray();
        l.forEach(a::add);
        return a;
    }

    private static JsonObject signed(String text, KeyPair k, String ctx) throws Exception {
        JsonObject o = new JsonObject();
        o.addProperty("body_jcs", text);
        byte[] msg = SshSig.concat(ctx.getBytes(StandardCharsets.US_ASCII), new byte[] {0}, sha256(text.getBytes(StandardCharsets.UTF_8)));
        o.addProperty("sig", b64(sign(k, msg)));
        return o;
    }

    static byte[] sign(KeyPair k, byte[] msg) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(k.getPrivate());
        s.update(msg);
        return s.sign();
    }

    static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String iso(long ms) {
        return Instant.ofEpochMilli(ms / 1000 * 1000).toString().replaceAll("\\.\\d+Z$", "Z");
    }

    /** What {@code ssh-keygen -Y sign -n notevocal-dev} writes for an sk-ed25519 key, with the given flags. */
    static String sshsig(KeyPair k, byte[] message, int flags, String namespace) throws Exception {
        byte[] ns = namespace.getBytes(StandardCharsets.US_ASCII), alg = "sha512".getBytes(StandardCharsets.US_ASCII);
        byte[] h = MessageDigest.getInstance("SHA-512").digest(message);
        byte[] signed = SshSig.concat("SSHSIG".getBytes(StandardCharsets.US_ASCII), SshSig.string(ns), SshSig.string(new byte[0]), SshSig.string(alg), SshSig.string(h));
        byte[] counter = ByteBuffer.allocate(4).putInt(7).array();
        byte[] data = SshSig.concat(sha256(APP.getBytes(StandardCharsets.US_ASCII)), new byte[] {(byte) flags}, counter, sha256(signed));
        byte[] sigBlob = SshSig.concat(SshSig.string(SshSig.SK_TYPE.getBytes(StandardCharsets.US_ASCII)), SshSig.string(sign(k, data)), new byte[] {(byte) flags}, counter);
        byte[] body = SshSig.concat("SSHSIG".getBytes(StandardCharsets.US_ASCII), ByteBuffer.allocate(4).putInt(1).array(), SshSig.string(blob(k)), SshSig.string(ns),
            SshSig.string(new byte[0]), SshSig.string(alg), SshSig.string(sigBlob));
        String b = Base64.getEncoder().encodeToString(body);
        StringBuilder out = new StringBuilder("-----BEGIN SSH SIGNATURE-----\n");
        for (int i = 0; i < b.length(); i += 70) out.append(b, i, Math.min(b.length(), i + 70)).append('\n');
        return out.append("-----END SSH SIGNATURE-----\n").toString();
    }

    static BigInteger unused() {
        return BigInteger.ZERO;
    }
}
