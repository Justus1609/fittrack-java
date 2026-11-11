package de.fittrack.lib;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Port von server/tests/crypto.test.js plus Kompatibilität mit dem Node-Original. */
class CryptoTest {

    /** Mit dem Original (server/lib/crypto.js) und einem festen Test-Schlüssel erzeugt. */
    private static JsonNode vectors;

    @BeforeAll
    static void init() throws Exception {
        try (InputStream in = CryptoTest.class.getResourceAsStream("/node-crypto-vectors.json")) {
            vectors = Json.MAPPER.readTree(in);
        }
        Crypto.init(Base64.getDecoder().decode(vectors.get("masterKey").asText()));
    }

    @Test
    void verschluesselungHinUndZurueckErgibtDenOriginalwert() {
        ObjectNode value = Json.obj("weight", 78.4, "note", "Ümläute & Sonderzeichen ✓");
        String enc = Crypto.encrypt(value, "body_metrics:1");
        assertTrue(enc.startsWith("v1."));
        assertFalse(enc.contains("78.4"));
        assertEquals(value, Crypto.decrypt(enc, "body_metrics:1"));
    }

    @Test
    void gleicherWertErgibtJedesMalAnderenGeheimtext() {
        assertNotEquals(Crypto.encrypt(IntNode.valueOf(42), "x:1"), Crypto.encrypt(IntNode.valueOf(42), "x:1"));
    }

    @Test
    void falscherKontextWirdErkannt() {
        String enc = Crypto.encrypt(IntNode.valueOf(42), "body_metrics:1");
        assertThrows(Crypto.CryptoException.class, () -> Crypto.decrypt(enc, "body_metrics:2"));
    }

    @Test
    void manipulationAmGeheimtextWirdErkannt() {
        String enc = Crypto.encrypt(TextNode.valueOf("geheim"), "users.email:1");
        String[] parts = enc.split("\\.");
        byte[] data = Base64.getUrlDecoder().decode(parts[3]);
        data[0] ^= (byte) 0xff;
        parts[3] = Base64.getUrlEncoder().withoutPadding().encodeToString(data);
        assertThrows(Crypto.CryptoException.class, () -> Crypto.decrypt(String.join(".", parts), "users.email:1"));
    }

    @Test
    void blindIndexIstDeterministischUndVerraetDieEmailNicht() {
        assertEquals(Crypto.blindIndex("a@b.de"), Crypto.blindIndex("a@b.de"));
        assertNotEquals(Crypto.blindIndex("a@b.de"), Crypto.blindIndex("c@b.de"));
        assertFalse(Crypto.blindIndex("a@b.de").contains("a@b"));
    }

    @Test
    void passwortHashRichtigesPasswortPasstFalschesNicht() {
        String hash = Crypto.hashPassword("sicheresPasswort1");
        assertTrue(hash.matches("^scrypt\\$131072\\$8\\$1\\$.*"), hash);
        assertTrue(Crypto.verifyPassword("sicheresPasswort1", hash));
        assertFalse(Crypto.verifyPassword("falsch", hash));
    }

    // ------------------------------------------------------------------ Kompatibilität mit dem Node-Original

    @Test
    void entschluesseltWerteAusDemNodeOriginal() {
        JsonNode decrypted = Crypto.decrypt(vectors.get("encrypted").asText(), vectors.get("context").asText());
        assertEquals(vectors.get("value"), decrypted);
    }

    @Test
    void blindIndexUndSha256WieImNodeOriginal() {
        assertEquals(vectors.get("emailIndex").asText(), Crypto.blindIndex("a@b.de"));
        assertEquals(vectors.get("sha256").asText(), Crypto.sha256Hex("token-123"));
    }

    @Test
    void prueftPasswortHashesAusDemNodeOriginal() {
        String hash = vectors.get("passwordHash").asText();
        assertTrue(Crypto.verifyPassword(vectors.get("password").asText(), hash));
        assertFalse(Crypto.verifyPassword("falsch", hash));
    }
}
