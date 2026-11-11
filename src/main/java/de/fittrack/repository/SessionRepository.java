package de.fittrack.repository;

import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Login-Sitzungen (Port von server/repositories/sessions.js, erweitert um Gerät und letzte Nutzung).
 *
 * Der Browser bekommt ein zufälliges Token im Cookie, in der Datenbank steht nur dessen
 * SHA-256-Hash. Ein Datenbank-Leak liefert also keine gültigen Cookies.
 */
public final class SessionRepository {

    /** Letzte Nutzung höchstens alle 5 Minuten schreiben (sonst ein UPDATE pro Anfrage). */
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(5);

    private SessionRepository() {
    }

    public record NewSession(String token, String expiresAt) {
        @Override
        public String toString() {
            return "NewSession{expiresAt=" + expiresAt + "}"; // Token nie loggen
        }
    }

    /** Eine Sitzung in der Geräteübersicht (id = Anfang des Hashes, daraus lässt sich kein Token ableiten). */
    public record SessionInfo(String id, String device, String createdAt, String lastUsedAt, String expiresAt, boolean current) {
    }

    public static NewSession createSession(long userId, int days) {
        return createSession(userId, days, null);
    }

    public static NewSession createSession(long userId, int days, String device) {
        String token = Crypto.randomToken(32);
        String now = Dates.nowIso();
        String expiresAt = Dates.iso(Instant.now().plus(Duration.ofDays(days)));
        Database.update("INSERT INTO sessions (token_hash, user_id, device, last_used_at, expires_at) VALUES (?, ?, ?, ?, ?)",
                Crypto.sha256Hex(token), userId, device, now, expiresAt);
        return new NewSession(token, expiresAt);
    }

    /** Öffentliche Kennung einer Sitzung (für die Geräteübersicht). */
    public static String publicId(String token) {
        return Crypto.sha256Hex(token).substring(0, 12);
    }

    /** Nutzer-ID zum Token oder null (abgelaufene Sitzungen werden dabei gelöscht, die letzte Nutzung vermerkt). */
    public static Long findSessionUserId(String token) {
        if (token == null || token.isEmpty()) return null;
        String hash = Crypto.sha256Hex(token);
        String[] row = Database.queryOne("SELECT user_id, expires_at, last_used_at FROM sessions WHERE token_hash = ?",
                rs -> new String[] {rs.getString("user_id"), rs.getString("expires_at"), rs.getString("last_used_at")}, hash);
        if (row == null) return null;
        String now = Dates.nowIso();
        if (row[1].compareTo(now) <= 0) {
            deleteSession(token);
            return null;
        }
        String threshold = Dates.iso(Instant.now().minus(TOUCH_INTERVAL));
        if (row[2] == null || row[2].compareTo(threshold) < 0) {
            Database.update("UPDATE sessions SET last_used_at = ? WHERE token_hash = ?", now, hash);
        }
        return Long.parseLong(row[0]);
    }

    public static void deleteSession(String token) {
        Database.update("DELETE FROM sessions WHERE token_hash = ?", Crypto.sha256Hex(token));
    }

    /** Meldet alle anderen Geräte ab (z. B. nach einer Passwortänderung). */
    public static void deleteOtherSessions(long userId, String keepToken) {
        Database.update("DELETE FROM sessions WHERE user_id = ? AND token_hash != ?", userId, Crypto.sha256Hex(keepToken));
    }

    /** Meldet alle Geräte ab (z. B. nach dem Zurücksetzen des Passworts). */
    public static int deleteAllSessions(long userId) {
        return Database.update("DELETE FROM sessions WHERE user_id = ?", userId);
    }

    /** Alle aktiven Sitzungen eines Nutzers, die aktuelle zuerst. */
    public static List<SessionInfo> listSessions(long userId, String currentToken) {
        String currentId = currentToken == null ? "" : publicId(currentToken);
        List<SessionInfo> list = Database.query(
                "SELECT token_hash, device, created_at, last_used_at, expires_at FROM sessions WHERE user_id = ? AND expires_at > ? ORDER BY last_used_at DESC, created_at DESC",
                rs -> {
                    String id = rs.getString("token_hash").substring(0, 12);
                    return new SessionInfo(id, rs.getString("device"), rs.getString("created_at"), rs.getString("last_used_at"),
                            rs.getString("expires_at"), id.equals(currentId));
                }, userId, Dates.nowIso());
        list.sort((a, b) -> Boolean.compare(b.current(), a.current()));
        return list;
    }

    /** Beendet eine Sitzung über ihre öffentliche Kennung. */
    public static boolean revokeSession(long userId, String id) {
        if (id == null || !id.matches("[0-9a-f]{12}")) return false;
        return Database.update("DELETE FROM sessions WHERE user_id = ? AND substr(token_hash, 1, 12) = ?", userId, id) > 0;
    }

    public static int purgeExpiredSessions() {
        return Database.update("DELETE FROM sessions WHERE expires_at <= ?", Dates.nowIso());
    }
}
