package kr.noteblock.notevocal.dev;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * The shared vectors of tools/devchannel (TEST-ONLY keys, produced by the reference verifier in Python): every case must end at the same stage
 * in this loader: signature, proof, manifest or module, or be accepted.
 */
class VectorsTest {
    @TestFactory
    Stream<DynamicTest> everyVectorGivesTheReferenceVerdict() throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(Path.of(System.getProperty("notevocal.vectors")), StandardCharsets.UTF_8)).getAsJsonObject();
        Pins pins = Pins.parse(root.get("pins").getAsJsonObject().toString().replace("{\"signers\"", "{\"schema\":1,\"signers\""));
        return root.getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject).map(c -> DynamicTest.dynamicTest(c.get("name").getAsString(), () -> {
            Release.Files files = new Release.Files(c.get("manifest").getAsString().getBytes(StandardCharsets.UTF_8), c.get("sig").getAsString(),
                c.get("proof").getAsString().getBytes(StandardCharsets.UTF_8));
            byte[] jar = Base64.getDecoder().decode(c.get("jar_b64").getAsString());
            Manifest.Client client = new Manifest.Client(c.get("now").getAsLong(), c.get("last_seq").getAsInt(), c.get("mc").getAsString(),
                c.get("loader_version").getAsString(), c.get("player_uuid").getAsString());
            String expect = c.get("expect").getAsString();
            try {
                Manifest m = Release.verify(files, pins, client);
                Release.checkModule(m, jar);
                assertEquals("ok", expect, "accepted, but the reference says " + expect);
            } catch (Refusal r) {
                assertEquals(expect, r.stage().name().toLowerCase(java.util.Locale.ROOT), "refused at " + r.stage() + ": " + r.getMessage());
            }
        }));
    }

    @org.junit.jupiter.api.Test
    void theVectorsCoverTheRefusalsTheContractNames() throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(Path.of(System.getProperty("notevocal.vectors")), StandardCharsets.UTF_8)).getAsJsonObject();
        var names = root.getAsJsonArray("cases").asList().stream().map(e -> e.getAsJsonObject().get("name").getAsString()).toList();
        for (String n : new String[] {"bad_namespace", "user_presence_cleared", "unpinned_signer", "expired", "not_newer_than_last_seq", "account_not_allowed", "revoked_own_seq"})
            assertTrue(names.contains(n), n);
    }
}
