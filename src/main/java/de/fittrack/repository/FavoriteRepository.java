package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/** Favoriten (Lebensmittel und Mahlzeiten). Inhalt verschlüsselt, im Klartext nur Art und Zeitpunkt. */
public final class FavoriteRepository {

    private static final String CTX = "food_favorites";

    private FavoriteRepository() {
    }

    /** { ...data, id, kind, createdAt } */
    private static ObjectNode map(ResultSet rs) throws SQLException {
        ObjectNode f = (ObjectNode) Crypto.unseal(CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        f.put("id", rs.getLong("id"));
        f.put("kind", rs.getString("kind"));
        f.put("createdAt", rs.getString("created_at"));
        return f;
    }

    public static List<ObjectNode> list(long userId) {
        return Database.query("SELECT * FROM food_favorites WHERE user_id = ? ORDER BY created_at, id", FavoriteRepository::map, userId);
    }

    public static ObjectNode get(long userId, long id) {
        return Database.queryOne("SELECT * FROM food_favorites WHERE id = ? AND user_id = ?", FavoriteRepository::map, id, userId);
    }

    public static long count(long userId, String kind) {
        return Database.queryLong("SELECT COUNT(*) FROM food_favorites WHERE user_id = ? AND kind = ?", userId, kind);
    }

    public static long add(long userId, String kind, ObjectNode data) {
        return Database.insert("INSERT INTO food_favorites (user_id, kind, data_enc) VALUES (?, ?, ?)", userId, kind, Crypto.seal(CTX, userId, data));
    }

    public static boolean update(long userId, long id, ObjectNode data) {
        return Database.update("UPDATE food_favorites SET data_enc = ? WHERE id = ? AND user_id = ?", Crypto.seal(CTX, userId, data), id, userId) > 0;
    }

    public static boolean delete(long userId, long id) {
        return Database.update("DELETE FROM food_favorites WHERE id = ? AND user_id = ?", id, userId) > 0;
    }
}
