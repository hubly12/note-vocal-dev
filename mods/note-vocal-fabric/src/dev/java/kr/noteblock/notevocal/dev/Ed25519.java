package kr.noteblock.notevocal.dev;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.EdECPoint;
import java.security.spec.EdECPublicKeySpec;
import java.security.spec.NamedParameterSpec;

/** Pure Ed25519 verification with the JDK's provider from the 32-byte public keys the pins and OpenSSH blobs carry. */
final class Ed25519 {
    private Ed25519() {
    }

    static PublicKey publicKey(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 32) throw new GeneralSecurityException("an Ed25519 public key is 32 bytes");
        byte[] be = new byte[32];
        for (int i = 0; i < 32; i++) be[i] = raw[31 - i];
        boolean xOdd = (be[0] & 0x80) != 0;
        be[0] &= 0x7f;
        return KeyFactory.getInstance("Ed25519").generatePublic(new EdECPublicKeySpec(NamedParameterSpec.ED25519, new EdECPoint(xOdd, new BigInteger(1, be))));
    }

    /** True only for a valid signature; any malformed input is simply false. */
    static boolean verify(byte[] pub32, byte[] message, byte[] sig) {
        if (sig.length != 64) return false;
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(publicKey(pub32));
            s.update(message);
            return s.verify(sig);
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }
}
