package de.fittrack.lib;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Zeitbasierte Einmalpasswörter nach RFC 6238 (TOTP) mit HMAC-SHA1, 30 Sekunden, 6 Stellen –
 * das Format, das Google Authenticator, Authy, 1Password usw. verstehen.
 *
 * Geprüft wird der aktuelle Zeitschritt sowie je einer davor und danach (Uhren gehen selten exakt gleich).
 */
public final class Totp {

    public static final int STEP_SECONDS = 30;
    public static final int DIGITS = 6;
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private Totp() {
    }

    /** Neues Geheimnis mit 160 Bit (Empfehlung aus RFC 4226 für SHA-1). */
    public static byte[] newSecret() {
        return Crypto.randomBytes(20);
    }

    /** Base32 ohne Auffüllzeichen (so steht es in Authenticator-Apps und im otpauth-Link). */
    public static String base32(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                sb.append(BASE32.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) sb.append(BASE32.charAt((buffer << (5 - bits)) & 31));
        return sb.toString();
    }

    public static byte[] fromBase32(String text) {
        String s = text.replace(" ", "").replace("=", "").toUpperCase(Locale.ROOT);
        byte[] out = new byte[s.length() * 5 / 8];
        int buffer = 0;
        int bits = 0;
        int pos = 0;
        for (char c : s.toCharArray()) {
            int v = BASE32.indexOf(c);
            if (v < 0) throw new IllegalArgumentException("Ungültiges Base32-Zeichen");
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out[pos++] = (byte) ((buffer >> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        return out;
    }

    /** HOTP-Wert für einen Zähler (RFC 4226, dynamische Kürzung). */
    public static String code(byte[] secret, long counter) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] msg = new byte[8];
            for (int i = 7; i >= 0; i--) {
                msg[i] = (byte) (counter & 0xff);
                counter >>>= 8;
            }
            byte[] hash = mac.doFinal(msg);
            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24) | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8) | (hash[offset + 3] & 0xff);
            int otp = binary % 1_000_000;
            return String.format(Locale.ROOT, "%06d", otp);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Code zu einem Zeitpunkt (Sekunden seit 1970). */
    public static String codeAt(byte[] secret, long epochSeconds) {
        return code(secret, Math.floorDiv(epochSeconds, STEP_SECONDS));
    }

    /** Prüft einen eingegebenen Code gegen den aktuellen Zeitschritt ±1. */
    public static boolean verify(byte[] secret, String input, long epochSeconds) {
        if (input == null) return false;
        String digits = input.replace(" ", "").trim();
        if (!digits.matches("\\d{" + DIGITS + "}")) return false;
        long step = Math.floorDiv(epochSeconds, STEP_SECONDS);
        boolean ok = false;
        for (long delta = -1; delta <= 1; delta++) {
            // Alle drei Vergleiche ausführen (keine Rückschlüsse über die Laufzeit)
            if (MessageDigest.isEqual(code(secret, step + delta).getBytes(StandardCharsets.US_ASCII), digits.getBytes(StandardCharsets.US_ASCII))) ok = true;
        }
        return ok;
    }

    public static boolean verify(byte[] secret, String input) {
        return verify(secret, input, System.currentTimeMillis() / 1000);
    }

    /** Link für den QR-Code, den Authenticator-Apps einlesen. */
    public static String otpauthUrl(String issuer, String account, byte[] secret) {
        String iss = URLEncoder.encode(issuer, StandardCharsets.UTF_8).replace("+", "%20");
        String acc = URLEncoder.encode(account, StandardCharsets.UTF_8).replace("+", "%20");
        return "otpauth://totp/" + iss + ":" + acc + "?secret=" + base32(secret) + "&issuer=" + iss
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + STEP_SECONDS;
    }
}
