package kr.noteblock.notevocal.dev;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SSHSIG ({@code ssh-keygen -Y sign}) verification for {@code sk-ssh-ed25519@openssh.com} keys: the armor, the pinned public key blob, the
 * namespace, user presence (and user verification when the pin asks for it), and the signature over
 * {@code SHA256(application) || flags || counter || SHA256(signed data)}.
 */
final class SshSig {
    static final String SK_TYPE = "sk-ssh-ed25519@openssh.com";
    static final String NAMESPACE = "notevocal-dev";
    private static final Pattern ARMOR = Pattern.compile("-----BEGIN SSH SIGNATURE-----\\r?\\n([A-Za-z0-9+/=\\r\\n]+?)\\r?\\n?-----END SSH SIGNATURE-----\\r?\\n?");

    private SshSig() {
    }

    /** The pinned signer that signed {@code message}, or a SIGNATURE refusal. */
    static Pins.Signer verify(String armored, byte[] message, java.util.List<Pins.Signer> signers) throws Refusal {
        try {
            return verify0(armored, message, signers);
        } catch (RuntimeException | GeneralSecurityException e) { // truncated or malformed input is a refusal, never a crash
            throw new Refusal(Refusal.Stage.SIGNATURE, "malformed signature: " + e, e);
        }
    }

    private static Pins.Signer verify0(String armored, byte[] message, java.util.List<Pins.Signer> signers) throws Refusal, GeneralSecurityException {
        Matcher m = ARMOR.matcher(armored);
        if (!m.matches()) throw fail("signature is not an armored SSHSIG");
        byte[] raw = Base64.getMimeDecoder().decode(m.group(1).replaceAll("\\s+", ""));
        Reader r = new Reader(raw);
        if (!Arrays.equals(r.take(6), "SSHSIG".getBytes(StandardCharsets.US_ASCII)) || r.u32() != 1) throw fail("not an SSHSIG v1");
        byte[] blob = r.string();
        byte[] ns = r.string();
        r.string(); // reserved
        String hashAlg = new String(r.string(), StandardCharsets.US_ASCII);
        byte[] sigBlob = r.string();
        if (!r.done()) throw fail("trailing bytes in SSHSIG");
        if (!Arrays.equals(ns, NAMESPACE.getBytes(StandardCharsets.US_ASCII))) throw fail("wrong SSHSIG namespace");
        if (!hashAlg.equals("sha256") && !hashAlg.equals("sha512")) throw fail("unsupported SSHSIG hash " + hashAlg);
        Pins.Signer signer = null;
        for (Pins.Signer s : signers) if (MessageDigest.isEqual(s.blob(), blob)) signer = s;
        if (signer == null) throw fail("signature key is not pinned");
        Reader k = new Reader(blob);
        if (!SK_TYPE.equals(new String(k.string(), StandardCharsets.US_ASCII))) throw fail("unsupported key type");
        byte[] pub = k.string();
        byte[] application = k.string();
        if (pub.length != 32 || !k.done()) throw fail("bad public key blob");
        Reader s = new Reader(sigBlob);
        if (!SK_TYPE.equals(new String(s.string(), StandardCharsets.US_ASCII))) throw fail("signature type does not match the key");
        byte[] sig = s.string();
        int flags = s.take(1)[0] & 0xff;
        byte[] counter = s.take(4);
        if (!s.done()) throw fail("trailing bytes in signature blob");
        if ((flags & 0x01) == 0) throw fail("signature lacks user presence (touch)");
        if (signer.uv() && (flags & 0x04) == 0) throw fail("signature lacks user verification (PIN)");
        MessageDigest hash = MessageDigest.getInstance(hashAlg.equals("sha512") ? "SHA-512" : "SHA-256");
        byte[] h = hash.digest(message);
        byte[] signed = concat("SSHSIG".getBytes(StandardCharsets.US_ASCII), string(NAMESPACE.getBytes(StandardCharsets.US_ASCII)), string(new byte[0]),
            string(hashAlg.getBytes(StandardCharsets.US_ASCII)), string(h));
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        byte[] data = concat(sha256.digest(application), new byte[] {(byte) flags}, counter, sha256.digest(signed));
        if (!Ed25519.verify(pub, data, sig)) throw fail("bad signature");
        return signer;
    }

    private static Refusal fail(String why) {
        return new Refusal(Refusal.Stage.SIGNATURE, why);
    }

    static byte[] string(byte[] b) {
        return ByteBuffer.allocate(4 + b.length).putInt(b.length).put(b).array();
    }

    static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        ByteBuffer out = ByteBuffer.allocate(n);
        for (byte[] p : parts) out.put(p);
        return out.array();
    }

    /** Big-endian SSH wire reader; every read is bounds checked. */
    static final class Reader {
        private final ByteBuffer b;

        Reader(byte[] data) {
            b = ByteBuffer.wrap(data);
        }

        byte[] take(int n) {
            if (n < 0 || n > b.remaining()) throw new IllegalArgumentException("truncated");
            byte[] out = new byte[n];
            b.get(out);
            return out;
        }

        long u32() {
            return b.getInt() & 0xffffffffL;
        }

        byte[] string() {
            long n = u32();
            if (n > b.remaining()) throw new IllegalArgumentException("truncated");
            return take((int) n);
        }

        boolean done() {
            return !b.hasRemaining();
        }
    }
}
