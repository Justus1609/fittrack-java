package de.fittrack.lib;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TOTP (F18) mit den Testvektoren aus RFC 6238, Anhang B (SHA-1, letzte sechs Stellen). */
class TotpTest {

    private static final byte[] SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void rfc6238Testvektoren() {
        assertEquals("287082", Totp.codeAt(SECRET, 59));
        assertEquals("081804", Totp.codeAt(SECRET, 1111111109));
        assertEquals("050471", Totp.codeAt(SECRET, 1111111111));
        assertEquals("005924", Totp.codeAt(SECRET, 1234567890));
        assertEquals("279037", Totp.codeAt(SECRET, 2000000000));
    }

    @Test
    void pruefungErlaubtEinenZeitschrittAbweichung() {
        long now = 1_700_000_000L;
        String previous = Totp.codeAt(SECRET, now - 30);
        assertTrue(Totp.verify(SECRET, previous, now));
        assertTrue(Totp.verify(SECRET, Totp.codeAt(SECRET, now + 30), now));
        assertFalse(Totp.verify(SECRET, Totp.codeAt(SECRET, now - 90), now));
        assertFalse(Totp.verify(SECRET, "12345", now));
        assertFalse(Totp.verify(SECRET, null, now));
    }

    @Test
    void base32HinUndZurueck() {
        byte[] secret = Totp.newSecret();
        assertEquals(20, secret.length);
        assertArrayEquals(secret, Totp.fromBase32(Totp.base32(secret)));
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Totp.base32(SECRET));
        assertTrue(Totp.otpauthUrl("FitTrack", "a b@test.de", SECRET).contains("FitTrack:a%20b%40test.de?secret=GEZD"));
    }

    @Test
    void geraeteAusUserAgent() {
        assertEquals("Chrome · macOS", Devices.describe("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Safari/537.36"));
        assertEquals("Firefox · Windows", Devices.describe("Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"));
        assertEquals("Edge · Windows", Devices.describe("Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/140.0 Safari/537.36 Edg/140.0"));
        assertEquals("Unbekanntes Gerät", Devices.describe(null));
    }
}
