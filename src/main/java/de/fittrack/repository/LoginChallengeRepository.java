package de.fittrack.repository;

import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;

import java.time.Duration;
import java.time.Instant;

/**
 * Zweiter Anmeldeschritt bei aktiver Zwei-Faktor-Anmeldung: Das Passwort war richtig, der TOTP-Code
 * fehlt noch. Der Browser bekommt ein kurzlebiges Token (5 Minuten), die Datenbank nur dessen Hash.
 */
public final class LoginChallengeRepository {

    private static final Duration TTL = Duration.ofMinutes(5);

    private LoginChallengeRepository() {
    }

    public static String create(long userId) {
        String token = Crypto.randomToken(32);
        Database.update("INSERT INTO login_challenges (token_hash, user_id, expires_at) VALUES (?, ?, ?)",
                Crypto.sha256Hex(token), userId, Dates.iso(Instant.now().plus(TTL)));
        return token;
    }

    /** Nutzer-ID zu einem gültigen Token oder null (verbraucht das Token nicht). */
    public static Long peek(String token) {
        if (token == null || token.isEmpty()) return null;
        String[] row = Database.queryOne("SELECT user_id, expires_at FROM login_challenges WHERE token_hash = ?",
                rs -> new String[] {rs.getString("user_id"), rs.getString("expires_at")}, Crypto.sha256Hex(token));
        if (row == null || row[1].compareTo(Dates.nowIso()) <= 0) return null;
        return Long.parseLong(row[0]);
    }

    public static void delete(String token) {
        Database.update("DELETE FROM login_challenges WHERE token_hash = ?", Crypto.sha256Hex(token));
    }

    public static int purgeExpired() {
        return Database.update("DELETE FROM login_challenges WHERE expires_at <= ?", Dates.nowIso());
    }
}
