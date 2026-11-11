package de.fittrack.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Körpermesswerte (Port von server/repositories/metrics.js). */
public final class MetricRepository {

    private static final String CTX = "body_metrics";

    private MetricRepository() {
    }

    private static ObjectNode map(ResultSet rs) throws SQLException {
        ObjectNode m = Json.obj();
        m.put("id", rs.getLong("id"));
        m.put("date", rs.getString("date"));
        m.put("type", rs.getString("type"));
        m.put("source", rs.getString("source"));
        m.set("value", Crypto.unseal(CTX, rs.getLong("user_id"), rs.getString("value_enc")));
        return m;
    }

    /**
     * Speichert einen Messwert pro Typ und Tag (vorhandene Werte werden ersetzt).
     * Beim Import überschreiben importierte Werte keine manuellen Einträge.
     * Lesen und Schreiben laufen in einer Transaktion: Zwei gleichzeitige Anfragen können sonst beide
     * „nicht vorhanden“ sehen, und die zweite scheitert an der UNIQUE-Bedingung.
     *
     * @return "inserted", "updated" oder "skipped"
     */
    public static String upsertMetric(long userId, String date, String type, JsonNode value, String source, boolean keepManual) {
        return Database.transaction(() -> upsertInTransaction(userId, date, type, value, source, keepManual));
    }

    private static String upsertInTransaction(long userId, String date, String type, JsonNode value, String source, boolean keepManual) {
        String[] existing = Database.queryOne("SELECT id, source FROM body_metrics WHERE user_id = ? AND type = ? AND date = ?",
                rs -> new String[] {rs.getString("id"), rs.getString("source")}, userId, type, date);
        String valueEnc = Crypto.seal(CTX, userId, value);
        if (existing == null) {
            Database.update("INSERT INTO body_metrics (user_id, date, type, source, value_enc) VALUES (?, ?, ?, ?, ?)",
                    userId, date, type, source, valueEnc);
            return "inserted";
        }
        if (keepManual && "manual".equals(existing[1]) && !"manual".equals(source)) return "skipped";
        Database.update("UPDATE body_metrics SET value_enc = ?, source = ? WHERE id = ?", valueEnc, source, Long.parseLong(existing[0]));
        return "updated";
    }

    public static String upsertMetric(long userId, String date, String type, double value, String source) {
        return upsertMetric(userId, date, type, Json.num(value), source, false);
    }

    /** Liste von Messwerten, aufsteigend nach Datum. Alle Filter optional (null). */
    public static List<ObjectNode> listMetrics(long userId, String type, String from, String to) {
        StringBuilder where = new StringBuilder("user_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(userId);
        if (type != null) {
            where.append(" AND type = ?");
            params.add(type);
        }
        if (from != null) {
            where.append(" AND date >= ?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND date <= ?");
            params.add(to);
        }
        return Database.query("SELECT * FROM body_metrics WHERE " + where + " ORDER BY date ASC, type ASC",
                MetricRepository::map, params.toArray());
    }

    public static List<ObjectNode> listMetrics(long userId) {
        return listMetrics(userId, null, null, null);
    }

    /** Letzter Wert eines Typs an oder vor einem Datum (onOrBefore = null: insgesamt). */
    public static ObjectNode latestMetric(long userId, String type, String onOrBefore) {
        if (onOrBefore != null) {
            return Database.queryOne(
                    "SELECT * FROM body_metrics WHERE user_id = ? AND type = ? AND date <= ? ORDER BY date DESC LIMIT 1",
                    MetricRepository::map, userId, type, onOrBefore);
        }
        return Database.queryOne("SELECT * FROM body_metrics WHERE user_id = ? AND type = ? ORDER BY date DESC LIMIT 1",
                MetricRepository::map, userId, type);
    }

    public static boolean deleteMetric(long userId, long id) {
        return Database.update("DELETE FROM body_metrics WHERE id = ? AND user_id = ?", id, userId) > 0;
    }
}
