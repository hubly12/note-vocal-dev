package kr.noteblock.notevocal.dev;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** The whole check of a published release, in the order the contract fixes: signature, proof, manifest rules, then the module bytes. */
public final class Release {
    private Release() {
    }

    /** The signed pieces as fetched from the origin. */
    public record Files(byte[] manifest, String signature, byte[] proof) {
    }

    /** Checks signature, proof and manifest rules; no manifest field is read before the signature passes. */
    public static Manifest verify(Files files, Pins pins, Manifest.Client client) throws Refusal {
        SshSig.verify(files.signature(), files.manifest(), pins.signers());
        Manifest m = Manifest.parse(files.manifest());
        AuditProof.verify(files.proof(), files.manifest(), m, pins, client.nowMs());
        m.check(client);
        return m;
    }

    /** The downloaded module bytes against the manifest's size and sha256. */
    public static void checkModule(Manifest m, byte[] jar) throws Refusal {
        if (jar.length != m.module().size() || !sha256(jar).equals(m.module().sha256()))
            throw new Refusal(Refusal.Stage.MODULE, "module size or sha256 differs from the manifest");
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }
}
