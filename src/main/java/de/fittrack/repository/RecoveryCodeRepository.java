package de.fittrack.repository;

import de.fittrack.db.Database;
import de.fittrack.domain.Dates;

import java.util.List;

/**
 * Wiederherstellungscodes für „Passwort vergessen“. In der Datenbank steht nur ein HMAC jedes Codes,
 * jeder Code gilt genau einmal. Ein Reset verliert keine Daten, weil die Verschlüsselung am Master-Key
 * hängt und nicht am Passwort.
 */
public final class RecoveryCodeRepository {

    private RecoveryCodeRepository() {
    }

    public record Counts(int total, int remaining) {
    }

    /** Ersetzt alle Codes eines Nutzers durch neue (alte werden ungültig). */
    public static void replaceAll(long userId, List<String> codeHashes) {
        Database.transaction(() -> {
            Database.update("DELETE FROM recovery_codes WHERE user_id = ?", userId);
            for (String hash : codeHashes) {
                Database.update("INSERT INTO recovery_codes (user_id, code_hash) VALUES (?, ?)", userId, hash);
            }
        });
    }

    public static Counts counts(long userId) {
        int[] c = Database.queryOne(
                "SELECT COUNT(*) AS total, SUM(CASE WHEN used_at IS NULL THEN 1 ELSE 0 END) AS remaining FROM recovery_codes WHERE user_id = ?",
                rs -> new int[] {rs.getInt("total"), rs.getInt("remaining")}, userId);
        return c == null ? new Counts(0, 0) : new Counts(c[0], c[1]);
    }

    /** Entwertet einen Code, falls er zu diesem Nutzer gehört und noch unbenutzt ist. */
    public static boolean consume(long userId, String codeHash) {
        return Database.update("UPDATE recovery_codes SET used_at = ? WHERE user_id = ? AND code_hash = ? AND used_at IS NULL",
                Dates.nowIso(), userId, codeHash) > 0;
    }
}
