package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;

/** Von der KI formulierte Tages-Kurzmeldungen (verschlüsselt, ein Eintrag pro Nutzer und Tag). */
public final class BriefingRepository {

    private static final String CTX = "daily_briefings";

    private BriefingRepository() {
    }

    public static ObjectNode get(long userId, String date) {
        String enc = Database.queryOne("SELECT data_enc FROM daily_briefings WHERE user_id = ? AND date = ?", rs -> rs.getString(1), userId, date);
        return enc == null ? null : (ObjectNode) Crypto.unseal(CTX, userId, enc);
    }

    public static void save(long userId, String date, ObjectNode data) {
        Database.update("""
                INSERT INTO daily_briefings (user_id, date, data_enc) VALUES (?, ?, ?)
                ON CONFLICT(user_id, date) DO UPDATE SET data_enc = excluded.data_enc,
                created_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')""", userId, date, Crypto.seal(CTX, userId, data));
    }

    /** Alle gespeicherten Kurzmeldungen (für den DSGVO-Export). */
    public static java.util.List<ObjectNode> listForUser(long userId) {
        return Database.query("SELECT date, data_enc FROM daily_briefings WHERE user_id = ? ORDER BY date", rs -> {
            ObjectNode o = de.fittrack.lib.Json.obj("date", rs.getString("date"));
            o.setAll((ObjectNode) Crypto.unseal(CTX, userId, rs.getString("data_enc")));
            return o;
        }, userId);
    }

    public static void deleteForUser(long userId) {
        Database.update("DELETE FROM daily_briefings WHERE user_id = ?", userId);
    }
}
