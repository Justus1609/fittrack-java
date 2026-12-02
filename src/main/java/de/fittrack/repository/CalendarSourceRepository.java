package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/** Verbundene Kalender (Abo-Link oder hochgeladene Datei) und die Trainingszeiten eines Nutzers. */
public final class CalendarSourceRepository {

    private static final String CTX = "calendar_sources";

    private CalendarSourceRepository() {
    }

    /** { ...data (name, url | ics), id, kind, lastSyncAt, lastError, createdAt } */
    private static ObjectNode map(ResultSet rs) throws SQLException {
        ObjectNode s = (ObjectNode) Crypto.unseal(CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        s.put("id", rs.getLong("id"));
        s.put("kind", rs.getString("kind"));
        s.put("lastSyncAt", rs.getString("last_sync_at"));
        s.put("lastError", rs.getString("last_error"));
        s.put("createdAt", rs.getString("created_at"));
        return s;
    }

    public static List<ObjectNode> list(long userId) {
        return Database.query("SELECT * FROM calendar_sources WHERE user_id = ? ORDER BY id", CalendarSourceRepository::map, userId);
    }

    public static long add(long userId, String kind, ObjectNode data) {
        return Database.insert("INSERT INTO calendar_sources (user_id, kind, data_enc) VALUES (?, ?, ?)", userId, kind, Crypto.seal(CTX, userId, data));
    }

    public static boolean delete(long userId, long id) {
        return Database.update("DELETE FROM calendar_sources WHERE id = ? AND user_id = ?", id, userId) > 0;
    }

    public static void setSync(long id, String error) {
        if (error == null) Database.update("UPDATE calendar_sources SET last_sync_at = ?, last_error = NULL WHERE id = ?", Dates.nowIso(), id);
        else Database.update("UPDATE calendar_sources SET last_error = ? WHERE id = ?", error, id);
    }

    public static long count(long userId) {
        return Database.queryLong("SELECT COUNT(*) FROM calendar_sources WHERE user_id = ?", userId);
    }

    /** [frühestens, spätestens] als „HH:MM“. */
    public static String[] window(long userId) {
        String[] w = Database.queryOne("SELECT window_start, window_end FROM calendar_settings WHERE user_id = ?",
                rs -> new String[] {rs.getString(1), rs.getString(2)}, userId);
        return w != null ? w : new String[] {"06:00", "21:30"};
    }

    public static void setWindow(long userId, String start, String end) {
        Database.update("INSERT INTO calendar_settings (user_id, window_start, window_end) VALUES (?, ?, ?) "
                + "ON CONFLICT (user_id) DO UPDATE SET window_start = excluded.window_start, window_end = excluded.window_end, updated_at = ?",
                userId, start, end, Dates.nowIso());
    }
}
