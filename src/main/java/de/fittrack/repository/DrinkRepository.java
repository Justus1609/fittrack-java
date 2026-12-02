package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/** Trink-Tagebuch: Getränk, Menge, Koffein und Uhrzeit liegen verschlüsselt, nur das Datum steht im Klartext. */
public final class DrinkRepository {

    private static final String CTX = "drink_log";

    private DrinkRepository() {
    }

    /** { ...data, id, date } */
    private static ObjectNode map(ResultSet rs) throws SQLException {
        ObjectNode d = (ObjectNode) Crypto.unseal(CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        d.put("id", rs.getLong("id"));
        d.put("date", rs.getString("date"));
        return d;
    }

    public static long add(long userId, String date, ObjectNode data) {
        return Database.insert("INSERT INTO drink_log (user_id, date, data_enc) VALUES (?, ?, ?)", userId, date, Crypto.seal(CTX, userId, data));
    }

    public static List<ObjectNode> list(long userId, String from, String to) {
        return Database.query("SELECT * FROM drink_log WHERE user_id = ? AND date BETWEEN ? AND ? ORDER BY date, id",
                DrinkRepository::map, userId, from, to);
    }

    public static boolean delete(long userId, long id) {
        return Database.update("DELETE FROM drink_log WHERE id = ? AND user_id = ?", id, userId) > 0;
    }
}
