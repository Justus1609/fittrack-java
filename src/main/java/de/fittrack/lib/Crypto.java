package de.fittrack.lib;

import com.fasterxml.jackson.databind.JsonNode;
import org.bouncycastle.crypto.generators.SCrypt;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.Semaphore;

/**
 * Kryptografie des Backends (Port von server/lib/crypto.js, formatgleich zum Original).
 *
 * 1. Verschlüsselung (AES-256-GCM) für Gesundheits- und Personendaten in der Datenbank.
 *    GCM erkennt zusätzlich jede Manipulation am verschlüsselten Text.
 *    Jeder Wert wird an einen Kontext gebunden (z. B. "body_metrics:42" = Tabelle + Nutzer-ID).
 *    So lässt sich ein verschlüsselter Wert nicht unbemerkt in die Zeile eines anderen Nutzers kopieren.
 * 2. Blind Index (HMAC-SHA256): erlaubt die Suche nach der E-Mail beim Login,
 *    ohne die E-Mail im Klartext zu speichern.
 * 3. Passwort-Hashing mit scrypt: Passwörter werden nie verschlüsselt, sondern gehasht.
 *
 * Format eines verschlüsselten Werts: "v1.&lt;iv&gt;.&lt;tag&gt;.&lt;ciphertext&gt;" (Base64url ohne Auffüllung).
 */
public final class Crypto {

    private static final String FORMAT_VERSION = "v1";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64URL = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64URL_DEC = Base64.getUrlDecoder();

    // scrypt-Parameter nach OWASP-Empfehlung (N=2^17, r=8, p=1) – braucht 128 MB pro Berechnung
    private static final int SCRYPT_N = 1 << 17;
    private static final int SCRYPT_R = 8;
    private static final int SCRYPT_P = 1;
    private static final int SCRYPT_KEY_LENGTH = 64;
    /** Höchstens zwei Hash-Berechnungen gleichzeitig, damit viele Logins den Speicher nicht sprengen. */
    private static final Semaphore SCRYPT_SLOTS = new Semaphore(2, true);
    /** So lange wartet eine Anfrage höchstens auf einen freien Platz, danach 503 statt unbegrenzt zu warten. */
    static final long SCRYPT_WAIT_SECONDS = 20;

    private static volatile SecretKeySpec encryptionKey;
    private static volatile SecretKeySpec indexKey;
    private static volatile String dummyHash;

    private Crypto() {
    }

    /** Leitet aus dem Master-Key per HKDF zwei unabhängige Schlüssel ab (wie im Original). */
    public static synchronized void init(byte[] masterKey) {
        if (masterKey == null || masterKey.length != 32) throw new IllegalArgumentException("Master-Key muss 32 Byte lang sein.");
        encryptionKey = new SecretKeySpec(hkdfSha256(masterKey, "fittrack:aes-256-gcm", 32), "AES");
        indexKey = new SecretKeySpec(hkdfSha256(masterKey, "fittrack:blind-index", 32), "HmacSHA256");
        dummyHash = null;
    }

    private static SecretKeySpec encKey() {
        SecretKeySpec k = encryptionKey;
        if (k == null) throw new IllegalStateException("Crypto.init() wurde nicht aufgerufen.");
        return k;
    }

    /** HKDF nach RFC 5869 mit SHA-256 und leerem Salt (wie crypto.hkdfSync('sha256', key, Buffer.alloc(0), info, len)). */
    static byte[] hkdfSha256(byte[] ikm, String info, int length) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            // Leeres Salt = 32 Null-Bytes (HMAC füllt den Schlüssel ohnehin mit Nullen auf)
            mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
            byte[] prk = mac.doFinal(ikm);
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            byte[] infoBytes = info.getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[length];
            byte[] t = new byte[0];
            int pos = 0;
            for (int i = 1; pos < length; i++) {
                mac.update(t);
                mac.update(infoBytes);
                mac.update((byte) i);
                t = mac.doFinal();
                int n = Math.min(t.length, length - pos);
                System.arraycopy(t, 0, out, pos, n);
                pos += n;
            }
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ Verschlüsselung

    /** Verschlüsselt einen beliebigen JSON-Wert, gebunden an den Kontext. */
    public static String encrypt(JsonNode value, String context) {
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encKey(), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] plaintext = Json.MAPPER.writeValueAsBytes(value);
            byte[] sealed = cipher.doFinal(plaintext); // Geheimtext + 16 Byte Tag
            byte[] ciphertext = Arrays.copyOfRange(sealed, 0, sealed.length - TAG_BITS / 8);
            byte[] tag = Arrays.copyOfRange(sealed, sealed.length - TAG_BITS / 8, sealed.length);
            return String.join(".", FORMAT_VERSION, B64URL.encodeToString(iv), B64URL.encodeToString(tag), B64URL.encodeToString(ciphertext));
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Verschlüsselung fehlgeschlagen", e);
        }
    }

    /** Entschlüsselt einen mit encrypt() erzeugten Wert. Wirft bei falschem Kontext oder Manipulation. */
    public static JsonNode decrypt(String payload, String context) {
        String[] parts = String.valueOf(payload).split("\\.", -1);
        if (parts.length != 4 || !FORMAT_VERSION.equals(parts[0])) throw new CryptoException("Unbekanntes Verschlüsselungsformat");
        try {
            byte[] iv = B64URL_DEC.decode(parts[1]);
            byte[] tag = B64URL_DEC.decode(parts[2]);
            byte[] data = B64URL_DEC.decode(parts[3]);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encKey(), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] sealed = new byte[data.length + tag.length];
            System.arraycopy(data, 0, sealed, 0, data.length);
            System.arraycopy(tag, 0, sealed, data.length, tag.length);
            return Json.parse(cipher.doFinal(sealed));
        } catch (GeneralSecurityException | IllegalArgumentException | IOException e) {
            throw new CryptoException("Entschlüsselung fehlgeschlagen (falscher Kontext oder manipulierte Daten)");
        }
    }

    /** Kurzformen für nutzerbezogene Daten: Kontext = "&lt;tabelle&gt;:&lt;userId&gt;". */
    public static String seal(String table, long userId, JsonNode value) {
        return encrypt(value, table + ":" + userId);
    }

    public static JsonNode unseal(String table, long userId, String payload) {
        return decrypt(payload, table + ":" + userId);
    }

    /** Deterministischer, geheimer Suchschlüssel (gleiche Eingabe → gleicher Wert). */
    public static String blindIndex(String value) {
        try {
            SecretKeySpec key = indexKey;
            if (key == null) throw new IllegalStateException("Crypto.init() wurde nicht aufgerufen.");
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(String.valueOf(value).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ Passwörter

    private static byte[] scrypt(String password, byte[] salt, int n, int r, int p, int length) {
        byte[] pw = Normalizer.normalize(password, Normalizer.Form.NFKC).getBytes(StandardCharsets.UTF_8);
        boolean acquired;
        try {
            acquired = SCRYPT_SLOTS.tryAcquire(SCRYPT_WAIT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        if (!acquired) {
            Arrays.fill(pw, (byte) 0);
            throw new HttpError(503, "Der Server ist gerade ausgelastet. Bitte versuche es in ein paar Sekunden noch einmal.", null, 5L);
        }
        try {
            return SCrypt.generate(pw, salt, n, r, p, length);
        } finally {
            SCRYPT_SLOTS.release();
            Arrays.fill(pw, (byte) 0);
        }
    }

    /** Ergebnis: "scrypt$131072$8$1$&lt;salt&gt;$&lt;hash&gt;" (Base64), wie im Original. */
    public static String hashPassword(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] hash = scrypt(password, salt, SCRYPT_N, SCRYPT_R, SCRYPT_P, SCRYPT_KEY_LENGTH);
        Base64.Encoder b64 = Base64.getEncoder();
        return String.join("$", "scrypt", String.valueOf(SCRYPT_N), String.valueOf(SCRYPT_R), String.valueOf(SCRYPT_P),
                b64.encodeToString(salt), b64.encodeToString(hash));
    }

    public static boolean verifyPassword(String password, String stored) {
        String[] parts = String.valueOf(stored).split("\\$", -1);
        if (parts.length != 6 || !"scrypt".equals(parts[0])) return false;
        try {
            int n = Integer.parseInt(parts[1]);
            int r = Integer.parseInt(parts[2]);
            int p = Integer.parseInt(parts[3]);
            // Schutz vor manipulierten Parametern (Speicherbedarf = 128 × N × r Byte)
            if (n < 2 || n > (1 << 20) || Integer.bitCount(n) != 1 || r < 1 || r > 32 || p < 1 || p > 16) return false;
            byte[] salt = Base64.getDecoder().decode(parts[4]);
            byte[] expected = Base64.getDecoder().decode(parts[5]);
            if (expected.length == 0) return false;
            byte[] actual = scrypt(password, salt, n, r, p, expected.length);
            return MessageDigest.isEqual(actual, expected); // vergleicht in konstanter Zeit
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Ein fester Hash, gegen den geprüft wird, wenn es die E-Mail nicht gibt (gleiche Antwortzeit). */
    public static String dummyHash() {
        String h = dummyHash;
        if (h == null) {
            synchronized (Crypto.class) {
                if (dummyHash == null) dummyHash = hashPassword(randomToken(16));
                h = dummyHash;
            }
        }
        return h;
    }

    // ------------------------------------------------------------------ Hilfen

    public static String randomToken(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return B64URL.encodeToString(b);
    }

    public static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    /** Fehler beim Entschlüsseln (falscher Kontext, Manipulation, falscher Schlüssel). */
    public static final class CryptoException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public CryptoException(String message) {
            super(message);
        }
    }
}
