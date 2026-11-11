package de.fittrack.service;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Totp;
import de.fittrack.repository.RecoveryCodeRepository;
import de.fittrack.repository.SessionRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Kontosicherheit (Erweiterungen F17/F18): Wiederherstellungscodes für „Passwort vergessen“,
 * Zwei-Faktor-Anmeldung mit TOTP und die Übersicht der angemeldeten Geräte.
 *
 * Ein Passwort-Reset verliert keine Daten: Die Verschlüsselung hängt am Master-Key des Servers,
 * nicht am Passwort des Nutzers.
 */
public final class SecurityService {

    /** Ohne leicht verwechselbare Zeichen (0/O, 1/I/L). */
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    public static final int CODE_COUNT = 8;
    private static final int CODE_LENGTH = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private SecurityService() {
    }

    // ------------------------------------------------------------------ Wiederherstellungscodes

    private static String randomCode() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < CODE_LENGTH; i++) {
            if (i == 5) sb.append('-');
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    /** "abcde-fghjk" → "ABCDEFGHJK" (Leerzeichen und Bindestriche sind egal). */
    static String normalizeCode(String code) {
        return code == null ? "" : code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    public static boolean looksLikeRecoveryCode(String code) {
        String n = normalizeCode(code);
        if (n.length() != CODE_LENGTH) return false;
        for (char c : n.toCharArray()) if (ALPHABET.indexOf(c) < 0) return false;
        return true;
    }

    /** Geheimer, deterministischer Hash (HMAC mit dem Index-Schlüssel), nie der Code selbst. */
    static String codeHash(String code) {
        return Crypto.blindIndex("recovery:" + normalizeCode(code));
    }

    /** Erzeugt acht neue Codes, ersetzt alte und liefert die Klartext-Codes genau einmal zurück. */
    public static List<String> issueRecoveryCodes(long userId) {
        List<String> codes = new ArrayList<>();
        List<String> hashes = new ArrayList<>();
        for (int i = 0; i < CODE_COUNT; i++) {
            String code = randomCode();
            codes.add(code);
            hashes.add(codeHash(code));
        }
        RecoveryCodeRepository.replaceAll(userId, hashes);
        return codes;
    }

    public static ObjectNode recoveryCodeStatus(long userId) {
        RecoveryCodeRepository.Counts c = RecoveryCodeRepository.counts(userId);
        return Json.obj("total", c.total(), "remaining", c.remaining());
    }

    /** Entwertet einen Code, wenn er gültig ist. */
    public static boolean redeemRecoveryCode(long userId, String code) {
        if (!looksLikeRecoveryCode(code)) return false;
        return RecoveryCodeRepository.consume(userId, codeHash(code));
    }

    /**
     * „Passwort vergessen“: E-Mail + unbenutzter Wiederherstellungscode → neues Passwort.
     * Alle Sitzungen werden beendet. Die Fehlermeldung verrät nicht, ob die E-Mail existiert.
     */
    public static User resetPasswordWithCode(String email, String code, String newPassword) {
        User user = UserRepository.findByEmail(email);
        boolean ok = user != null && redeemRecoveryCode(user.id(), code);
        if (!ok) {
            // Auch bei unbekannter E-Mail einen Hash berechnen (gleiche Antwortzeit)
            codeHash(code);
            throw HttpError.unauthorized("E-Mail oder Wiederherstellungscode ist ungültig.");
        }
        Database.transaction(() -> {
            UserRepository.updatePasswordHash(user.id(), Crypto.hashPassword(newPassword));
            SessionRepository.deleteAllSessions(user.id());
        });
        return UserRepository.findById(user.id());
    }

    // ------------------------------------------------------------------ Zwei-Faktor-Anmeldung (TOTP)

    public static final String ISSUER = "FitTrack";

    /** Schritt 1: neues Geheimnis anlegen (noch nicht aktiv) und für die Authenticator-App ausgeben. */
    public static ObjectNode startTotpSetup(User user) {
        byte[] secret = Totp.newSecret();
        UserRepository.setTotpSecret(user.id(), secret);
        return Json.obj("secret", Totp.base32(secret), "otpauthUrl", Totp.otpauthUrl(ISSUER, user.email(), secret),
                "issuer", ISSUER, "account", user.email(), "digits", Totp.DIGITS, "period", Totp.STEP_SECONDS);
    }

    /** Schritt 2: erster gültiger Code bestätigt die Einrichtung. */
    public static void enableTotp(User user, String code) {
        byte[] secret = UserRepository.totpSecret(user);
        if (secret == null) throw HttpError.badRequest("Bitte zuerst die Einrichtung starten.");
        if (!Totp.verify(secret, code)) {
            throw HttpError.badRequest("Der Code ist nicht gültig. Prüfe die Uhrzeit deines Geräts und versuche es mit dem nächsten Code.");
        }
        UserRepository.setTotpEnabled(user.id(), true);
    }

    public static void disableTotp(User user) {
        UserRepository.clearTotp(user.id());
    }

    /** Prüft beim Login den zweiten Faktor: TOTP-Code oder ersatzweise ein Wiederherstellungscode. */
    public static boolean verifySecondFactor(User user, String code) {
        if (!user.totpEnabled()) return true;
        if (code == null) return false;
        if (looksLikeRecoveryCode(code) && !code.trim().matches("\\d{6}")) return redeemRecoveryCode(user.id(), code);
        byte[] secret = UserRepository.totpSecret(user);
        return secret != null && Totp.verify(secret, code);
    }

    // ------------------------------------------------------------------ Übersicht

    public static ObjectNode overview(User user, String currentToken) {
        ArrayNode sessions = Json.arr();
        for (SessionRepository.SessionInfo s : SessionRepository.listSessions(user.id(), currentToken)) {
            sessions.add(Json.obj("id", s.id(), "device", s.device() != null ? s.device() : "Unbekanntes Gerät", "createdAt", s.createdAt(),
                    "lastUsedAt", s.lastUsedAt(), "expiresAt", s.expiresAt(), "current", s.current()));
        }
        return Json.obj(
                "totp", Json.obj("enabled", user.totpEnabled(), "pending", user.totpSecretEnc() != null && !user.totpEnabled()),
                "recoveryCodes", recoveryCodeStatus(user.id()),
                "sessions", sessions);
    }
}
