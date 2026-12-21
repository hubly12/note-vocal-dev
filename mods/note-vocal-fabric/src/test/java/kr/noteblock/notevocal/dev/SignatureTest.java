package kr.noteblock.notevocal.dev;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** SSHSIG verification for sk-ed25519 keys with software keys: what is accepted and every way to be refused. */
class SignatureTest {
    private final byte[] message = "manifest bytes".getBytes(StandardCharsets.UTF_8);

    private Refusal refuse(TestRelease r, String sig, byte[] msg) {
        return assertThrows(Refusal.class, () -> SshSig.verify(sig, msg, r.pins().signers()));
    }

    @Test
    void acceptsTheSecondPinnedKeyToo() throws Exception {
        TestRelease r = new TestRelease();
        assertEquals("primary", SshSig.verify(TestRelease.sshsig(r.signer, message, 0x05, "notevocal-dev"), message, r.pins().signers()).id());
        assertEquals("backup", SshSig.verify(TestRelease.sshsig(r.backup, message, 0x05, "notevocal-dev"), message, r.pins().signers()).id());
    }

    @Test
    void refusesAWrongNamespace() throws Exception {
        TestRelease r = new TestRelease();
        Refusal x = refuse(r, TestRelease.sshsig(r.signer, message, 0x05, "file"), message);
        assertEquals(Refusal.Stage.SIGNATURE, x.stage());
    }

    @Test
    void refusesWhenUserPresenceIsMissing() throws Exception {
        TestRelease r = new TestRelease();
        refuse(r, TestRelease.sshsig(r.signer, message, 0x04, "notevocal-dev"), message); // PIN verified but nobody touched the key
        refuse(r, TestRelease.sshsig(r.signer, message, 0x00, "notevocal-dev"), message);
    }

    @Test
    void refusesWhenTheKeyIsPinnedWithUserVerificationAndTheFlagIsMissing() throws Exception {
        TestRelease r = new TestRelease();
        refuse(r, TestRelease.sshsig(r.signer, message, 0x01, "notevocal-dev"), message);
    }

    @Test
    void refusesAKeyThatIsNotPinned() throws Exception {
        TestRelease r = new TestRelease();
        refuse(r, TestRelease.sshsig(r.stream, message, 0x05, "notevocal-dev"), message);
    }

    @Test
    void refusesAnotherMessageAndGarbage() throws Exception {
        TestRelease r = new TestRelease();
        String sig = TestRelease.sshsig(r.signer, message, 0x05, "notevocal-dev");
        refuse(r, sig, "other bytes".getBytes(StandardCharsets.UTF_8));
        refuse(r, "not a signature", message);
        refuse(r, sig.substring(0, sig.length() / 2), message);
        refuse(r, sig.replace("-----END SSH SIGNATURE-----", "").replace("\n\n", "\n"), message);
    }
}
