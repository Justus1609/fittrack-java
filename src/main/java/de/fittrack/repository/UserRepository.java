package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import de.fittrack.db.Database;
import de.fittrack.db.DbException;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.HttpError;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;

/** Nutzerkonten (Port von server/repositories/users.js, erweitert um Kalender-Abo und Zwei-Faktor-Anmeldung). */
public final class UserRepository {

    private static final String EMAIL_CTX = "users.email";
    private static final String PROFILE_CTX = "users.profile";
    private static final String TOTP_CTX = "users.totp";

    public static final List<String> AI_STATUSES = List.of("pending", "approved", "rejected", "revoked");

    private UserRepository() {
    }

    private static User map(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        String role = rs.getString("role");
        String aiStatus = rs.getString("ai_status");
        return new User(
                id,
                Crypto.unseal(EMAIL_CTX, id, rs.getString("email_enc")).asText(),
                (ObjectNode) Crypto.unseal(PROFILE_CTX, id, rs.getString("profile_enc")),
                rs.getString("password_hash"),
                rs.getString("consent_at"),
                rs.getString("created_at"),
                role == null ? "user" : role,
                aiStatus == null ? "pending" : aiStatus,
                rs.getString("ai_status_at"),
                Database.getLongOrNull(rs, "token_limit"),
                rs.getString("calendar_token_hash") != null,
                rs.getString("calendar_created_at"),
                rs.getString("totp_secret_enc"),
                rs.getInt("totp_enabled") == 1);
    }

    /**
     * Legt einen Nutzer an. Die verschlüsselten Felder werden an die Nutzer-ID gebunden,
     * die erst nach dem INSERT bekannt ist. Deshalb zwei Schritte in einer Transaktion.
     */
    public static long createUser(String email, String passwordHash, ObjectNode profile, String consentAt) {
        try {
            return Database.transaction(() -> {
                long id = Database.insert(
                        "INSERT INTO users (email_hash, email_enc, password_hash, profile_enc, consent_at) VALUES (?, '', ?, '', ?)",
                        Crypto.blindIndex(email), passwordHash, consentAt);
                Database.update("UPDATE users SET email_enc = ?, profile_enc = ? WHERE id = ?",
                        Crypto.seal(EMAIL_CTX, id, TextNode.valueOf(email)), Crypto.seal(PROFILE_CTX, id, profile), id);
                return id;
            });
        } catch (DbException e) {
            if (Database.isUniqueViolation(e)) throw HttpError.conflict("Diese E-Mail-Adresse ist bereits registriert.");
            throw e;
        }
    }

    public static User findByEmail(String email) {
        return Database.queryOne("SELECT * FROM users WHERE email_hash = ?", UserRepository::map, Crypto.blindIndex(email));
    }

    public static User findById(long id) {
        return Database.queryOne("SELECT * FROM users WHERE id = ?", UserRepository::map, id);
    }

    public static void updateProfile(long id, ObjectNode profile) {
        Database.update("UPDATE users SET profile_enc = ?, updated_at = ? WHERE id = ?",
                Crypto.seal(PROFILE_CTX, id, profile), Dates.nowIso(), id);
    }

    public static void updateEmail(long id, String email) {
        try {
            Database.update("UPDATE users SET email_hash = ?, email_enc = ?, updated_at = ? WHERE id = ?",
                    Crypto.blindIndex(email), Crypto.seal(EMAIL_CTX, id, TextNode.valueOf(email)), Dates.nowIso(), id);
        } catch (DbException e) {
            if (Database.isUniqueViolation(e)) throw HttpError.conflict("Diese E-Mail-Adresse wird bereits verwendet.");
            throw e;
        }
    }

    public static void updatePasswordHash(long id, String passwordHash) {
        Database.update("UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?", passwordHash, Dates.nowIso(), id);
    }

    /** Löscht den Nutzer. Alle abhängigen Daten werden per ON DELETE CASCADE entfernt. */
    public static void deleteUser(long id) {
        Database.update("DELETE FROM users WHERE id = ?", id);
    }

    // ------------------------------------------------------------------ Kalender-Abo

    /** Speichert den HMAC des Abo-Tokens (der Token selbst wird nur einmal angezeigt). */
    public static void setCalendarToken(long id, String tokenHash) {
        Database.update("UPDATE users SET calendar_token_hash = ?, calendar_created_at = ?, updated_at = ? WHERE id = ?",
                tokenHash, Dates.nowIso(), Dates.nowIso(), id);
    }

    public static void clearCalendarToken(long id) {
        Database.update("UPDATE users SET calendar_token_hash = NULL, calendar_created_at = NULL, updated_at = ? WHERE id = ?", Dates.nowIso(), id);
    }

    public static User findByCalendarTokenHash(String tokenHash) {
        return Database.queryOne("SELECT * FROM users WHERE calendar_token_hash = ?", UserRepository::map, tokenHash);
    }

    // ------------------------------------------------------------------ Zwei-Faktor-Anmeldung (TOTP)

    /** Legt ein neues, noch nicht bestätigtes Geheimnis ab (verschlüsselt, an den Nutzer gebunden). */
    public static void setTotpSecret(long id, byte[] secret) {
        String enc = Crypto.seal(TOTP_CTX, id, TextNode.valueOf(Base64.getEncoder().encodeToString(secret)));
        Database.update("UPDATE users SET totp_secret_enc = ?, totp_enabled = 0, updated_at = ? WHERE id = ?", enc, Dates.nowIso(), id);
    }

    public static byte[] totpSecret(User user) {
        if (user.totpSecretEnc() == null) return null;
        return Base64.getDecoder().decode(Crypto.unseal(TOTP_CTX, user.id(), user.totpSecretEnc()).asText());
    }

    public static void setTotpEnabled(long id, boolean enabled) {
        Database.update("UPDATE users SET totp_enabled = ?, updated_at = ? WHERE id = ?", enabled ? 1 : 0, Dates.nowIso(), id);
    }

    public static void clearTotp(long id) {
        Database.update("UPDATE users SET totp_secret_enc = NULL, totp_enabled = 0, updated_at = ? WHERE id = ?", Dates.nowIso(), id);
    }

    // ------------------------------------------------------------------ Admin-Funktionen

    /** Alle Nutzer für die Admin-Übersicht (ohne Gesundheitsdaten). */
    public static List<User> listUsers() {
        return Database.query("SELECT * FROM users ORDER BY created_at DESC", UserRepository::map);
    }

    public static void setAiStatus(long id, String status) {
        String now = Dates.nowIso();
        Database.update("UPDATE users SET ai_status = ?, ai_status_at = ?, updated_at = ? WHERE id = ?", status, now, now, id);
    }

    /** Eigenes Tokenlimit pro Monat; null = Standardwert aus der Konfiguration. */
    public static void setTokenLimit(long id, Long limit) {
        Database.update("UPDATE users SET token_limit = ?, updated_at = ? WHERE id = ?", limit, Dates.nowIso(), id);
    }

    public static void setRole(long id, String role) {
        Database.update("UPDATE users SET role = ?, updated_at = ? WHERE id = ?", role, Dates.nowIso(), id);
    }
}
