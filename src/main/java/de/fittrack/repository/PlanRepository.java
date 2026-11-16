package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Trainingspläne und ihre Einheiten (Port von server/repositories/plans.js). */
public final class PlanRepository {

    private static final String PLAN_CTX = "training_plans";
    private static final String SESSION_CTX = "plan_sessions";

    private PlanRepository() {
    }

    /** Rohdaten einer Plan-Zeile (für Prüfungen und Aktualisierungen). */
    public record PlanRow(long id, long userId, String goalType, String origin, String status, String startDate, String endDate,
                          String eventDate, String dataEnc, String createdAt) {
    }

    private static PlanRow row(ResultSet rs) throws SQLException {
        return new PlanRow(rs.getLong("id"), rs.getLong("user_id"), rs.getString("goal_type"), rs.getString("origin"),
                rs.getString("status"), rs.getString("start_date"), rs.getString("end_date"), rs.getString("event_date"),
                rs.getString("data_enc"), rs.getString("created_at"));
    }

    /** { id, goalType, origin, status, startDate, endDate, eventDate, createdAt, ...data } */
    private static ObjectNode mapPlan(PlanRow row) {
        ObjectNode p = Json.obj();
        p.put("id", row.id());
        p.put("goalType", row.goalType());
        p.put("origin", row.origin());
        p.put("status", row.status());
        p.put("startDate", row.startDate());
        p.put("endDate", row.endDate());
        p.put("eventDate", row.eventDate());
        p.put("createdAt", row.createdAt());
        p.setAll((ObjectNode) Crypto.unseal(PLAN_CTX, row.userId(), row.dataEnc()));
        return p;
    }

    /** { ...data, id, planId, date, sport, status } */
    private static ObjectNode mapSession(ResultSet rs) throws SQLException {
        ObjectNode s = (ObjectNode) Crypto.unseal(SESSION_CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        s.put("id", rs.getLong("id"));
        s.put("planId", rs.getLong("plan_id"));
        s.put("date", rs.getString("date"));
        s.put("sport", rs.getString("sport"));
        s.put("status", rs.getString("status"));
        return s;
    }

    /** Neue Einheit: date, sport, status werden zu Spalten, der Rest wird verschlüsselt. */
    private static long insertSession(long planId, long userId, ObjectNode session) {
        ObjectNode data = session.deepCopy();
        String date = Json.str(data, "date");
        String sport = Json.str(data, "sport");
        String status = Json.str(data, "status");
        data.remove(List.of("date", "sport", "status"));
        return Database.insert("INSERT INTO plan_sessions (plan_id, user_id, date, sport, status, data_enc) VALUES (?, ?, ?, ?, ?, ?)",
                planId, userId, date, sport, status == null ? "planned" : status, Crypto.seal(SESSION_CTX, userId, data));
    }

    /** Legt Plan und alle Einheiten in einer Transaktion an. */
    public static long createPlan(long userId, String goalType, String origin, String startDate, String endDate, String eventDate,
                                  ObjectNode data, List<ObjectNode> sessions) {
        return Database.transaction(() -> {
            long planId = Database.insert("""
                    INSERT INTO training_plans (user_id, goal_type, origin, status, start_date, end_date, event_date, data_enc)
                    VALUES (?, ?, ?, 'active', ?, ?, ?, ?)""",
                    userId, goalType, origin, startDate, endDate, eventDate, Crypto.seal(PLAN_CTX, userId, data));
            for (ObjectNode s : sessions) insertSession(planId, userId, s);
            return planId;
        });
    }

    public static List<ObjectNode> listPlans(long userId) {
        return Database.query("""
                SELECT p.*,
                  (SELECT COUNT(*) FROM plan_sessions s WHERE s.plan_id = p.id) AS session_count,
                  (SELECT COUNT(*) FROM plan_sessions s WHERE s.plan_id = p.id AND s.status = 'done') AS done_count
                FROM training_plans p WHERE p.user_id = ? ORDER BY p.status ASC, p.start_date DESC""",
                rs -> {
                    ObjectNode p = mapPlan(row(rs));
                    p.put("sessionCount", rs.getLong("session_count"));
                    p.put("doneCount", rs.getLong("done_count"));
                    return p;
                }, userId);
    }

    public static PlanRow getPlanRow(long userId, long planId) {
        return Database.queryOne("SELECT * FROM training_plans WHERE id = ? AND user_id = ?", PlanRepository::row, planId, userId);
    }

    public static ObjectNode getPlan(long userId, long planId) {
        PlanRow row = getPlanRow(userId, planId);
        if (row == null) return null;
        List<ObjectNode> sessions = Database.query("SELECT * FROM plan_sessions WHERE plan_id = ? ORDER BY date ASC, id ASC",
                PlanRepository::mapSession, planId);
        ObjectNode plan = mapPlan(row);
        plan.set("sessions", Json.arr(sessions));
        return plan;
    }

    /** Status und Inhalte ändern (dataPatch wird mit den gespeicherten Daten zusammengeführt). */
    public static boolean updatePlan(long userId, long planId, String status, ObjectNode dataPatch) {
        // Lesen → zusammenführen → schreiben in einer Transaktion (sonst überschreiben sich parallele Änderungen)
        return Database.transaction(() -> updatePlanInTransaction(userId, planId, status, dataPatch));
    }

    private static boolean updatePlanInTransaction(long userId, long planId, String status, ObjectNode dataPatch) {
        PlanRow row = getPlanRow(userId, planId);
        if (row == null) return false;
        ObjectNode current = (ObjectNode) Crypto.unseal(PLAN_CTX, userId, row.dataEnc());
        if (dataPatch != null) current.setAll(dataPatch);
        Database.update("""
                UPDATE training_plans SET status = ?, data_enc = ?, start_date = ?, end_date = ?, event_date = ?, updated_at = ?
                WHERE id = ? AND user_id = ?""",
                status != null ? status : row.status(), Crypto.seal(PLAN_CTX, userId, current), row.startDate(), row.endDate(),
                row.eventDate(), Dates.nowIso(), planId, userId);
        return true;
    }

    public static boolean deletePlan(long userId, long planId) {
        return Database.update("DELETE FROM training_plans WHERE id = ? AND user_id = ?", planId, userId) > 0;
    }

    /** Hält Start- und Enddatum des Plans passend zu seinen Einheiten. */
    private static void syncPlanRange(long userId, long planId) {
        String[] range = Database.queryOne("SELECT MIN(date) AS first, MAX(date) AS last FROM plan_sessions WHERE plan_id = ?",
                rs -> new String[] {rs.getString("first"), rs.getString("last")}, planId);
        if (range == null || range[0] == null) return;
        PlanRow row = getPlanRow(userId, planId);
        String start = range[0].compareTo(row.startDate()) < 0 ? range[0] : row.startDate();
        String end = range[1].compareTo(row.endDate()) > 0 ? range[1] : row.endDate();
        Database.update("UPDATE training_plans SET start_date = ?, end_date = ?, updated_at = ? WHERE id = ?", start, end, Dates.nowIso(), planId);
    }

    public static long addSession(long userId, long planId, ObjectNode session) {
        return Database.transaction(() -> {
            long id = insertSession(planId, userId, session);
            syncPlanRange(userId, planId);
            return id;
        });
    }

    /** Mehrere Einheiten auf einmal anlegen (z. B. beim Neuplanen), in einer Transaktion. */
    public static int addSessions(long userId, long planId, List<ObjectNode> sessions) {
        return Database.transaction(() -> {
            for (ObjectNode s : sessions) insertSession(planId, userId, s);
            if (!sessions.isEmpty()) syncPlanRange(userId, planId);
            return sessions.size();
        });
    }

    /** Entfernt alle noch offenen Einheiten ab einem Datum (erledigte und ausgelassene bleiben). */
    public static int deletePlannedSessionsFrom(long userId, long planId, String fromDate) {
        return Database.update("DELETE FROM plan_sessions WHERE user_id = ? AND plan_id = ? AND date >= ? AND status = 'planned'",
                userId, planId, fromDate);
    }

    public static ObjectNode getSession(long userId, long sessionId) {
        return Database.queryOne("SELECT * FROM plan_sessions WHERE id = ? AND user_id = ?", PlanRepository::mapSession, sessionId, userId);
    }

    private record SessionRow(long planId, String date, String sport, String status, String dataEnc) {
    }

    /**
     * Ändert eine Einheit. date, sport und status sind Spalten (null = unverändert),
     * alle übrigen Felder des Patches werden mit den verschlüsselten Daten zusammengeführt.
     */
    public static ObjectNode updateSession(long userId, long sessionId, ObjectNode patch) {
        return Database.transaction(() -> updateSessionInTransaction(userId, sessionId, patch));
    }

    private static ObjectNode updateSessionInTransaction(long userId, long sessionId, ObjectNode patch) {
        SessionRow row = Database.queryOne("SELECT * FROM plan_sessions WHERE id = ? AND user_id = ?",
                rs -> new SessionRow(rs.getLong("plan_id"), rs.getString("date"), rs.getString("sport"), rs.getString("status"),
                        rs.getString("data_enc")), sessionId, userId);
        if (row == null) return null;
        ObjectNode dataPatch = patch.deepCopy();
        String date = Json.str(dataPatch, "date");
        String sport = Json.str(dataPatch, "sport");
        String status = Json.str(dataPatch, "status");
        dataPatch.remove(List.of("date", "sport", "status"));
        ObjectNode data = (ObjectNode) Crypto.unseal(SESSION_CTX, userId, row.dataEnc());
        data.setAll(dataPatch);
        Database.update("UPDATE plan_sessions SET date = ?, sport = ?, status = ?, data_enc = ?, updated_at = ? WHERE id = ?",
                date != null ? date : row.date(), sport != null ? sport : row.sport(), status != null ? status : row.status(),
                Crypto.seal(SESSION_CTX, userId, data), Dates.nowIso(), sessionId);
        if (date != null && !date.isEmpty()) syncPlanRange(userId, row.planId());
        return getSession(userId, sessionId);
    }

    /** Zeitraum eines Plans ändern (z. B. „Gemeinsame Trainings“, wenn ein Termin darüber hinaus geht). */
    public static void setRange(long userId, long planId, String startDate, String endDate) {
        Database.update("UPDATE training_plans SET start_date = ?, end_date = ?, updated_at = ? WHERE id = ? AND user_id = ?",
                startDate, endDate, de.fittrack.domain.Dates.nowIso(), planId, userId);
    }

    public static boolean deleteSession(long userId, long sessionId) {
        return Database.update("DELETE FROM plan_sessions WHERE id = ? AND user_id = ?", sessionId, userId) > 0;
    }

    /** Einheiten aller aktiven Pläne in einem Zeitraum (für Dashboard, Kalender, Energielevel). */
    public static List<ObjectNode> sessionsInRange(long userId, String from, String to) {
        return Database.query("""
                SELECT s.* FROM plan_sessions s
                JOIN training_plans p ON p.id = s.plan_id
                WHERE s.user_id = ? AND p.status = 'active' AND s.date BETWEEN ? AND ?
                ORDER BY s.date ASC, s.id ASC""", PlanRepository::mapSession, userId, from, to);
    }

    /** Offene Einheit eines aktiven Plans an einem Tag und in einer Sportart (für den Import-Abgleich). */
    public static ObjectNode findOpenSession(long userId, String date, List<String> sports) {
        String placeholders = String.join(",", sports.stream().map(s -> "?").toList());
        List<Object> params = new ArrayList<>(List.of(userId, date));
        params.addAll(sports);
        String sql = "SELECT s.* FROM plan_sessions s JOIN training_plans p ON p.id = s.plan_id"
                + " WHERE s.user_id = ? AND p.status = 'active' AND s.date = ? AND s.status = 'planned'"
                + " AND s.sport IN (" + placeholders + ") ORDER BY s.id LIMIT 1";
        return Database.queryOne(sql, PlanRepository::mapSession, params.toArray());
    }
}
