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

/** Absolvierte Trainings (Port von server/repositories/workouts.js). */
public final class WorkoutRepository {

    private static final String CTX = "workouts";

    private WorkoutRepository() {
    }

    /** { ...data, id, date, sport, source, sessionId } */
    private static ObjectNode map(ResultSet rs) throws SQLException {
        ObjectNode w = (ObjectNode) Crypto.unseal(CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        w.put("id", rs.getLong("id"));
        w.put("date", rs.getString("date"));
        w.put("sport", rs.getString("sport"));
        w.put("source", rs.getString("source"));
        Long sessionId = Database.getLongOrNull(rs, "session_id");
        if (sessionId == null) w.putNull("sessionId");
        else w.put("sessionId", sessionId);
        return w;
    }

    /**
     * Legt ein absolviertes Training an. date, sport, source, sessionId und importKey sind Spalten,
     * der Rest wird verschlüsselt. Bei doppeltem Import (gleicher importKey) → null.
     */
    public static Long createWorkout(long userId, ObjectNode workout) {
        ObjectNode data = workout.deepCopy();
        String date = Json.str(data, "date");
        String sport = Json.str(data, "sport");
        String source = Json.str(data, "source");
        JsonNode sessionNode = data.get("sessionId");
        Long sessionId = sessionNode == null || sessionNode.isNull() ? null : sessionNode.asLong();
        String importKey = Json.str(data, "importKey");
        data.remove(List.of("date", "sport", "source", "sessionId", "importKey"));
        return Database.insert("""
                INSERT OR IGNORE INTO workouts (user_id, date, sport, source, session_id, import_key, data_enc)
                VALUES (?, ?, ?, ?, ?, ?, ?)""", userId, date, sport, source, sessionId, importKey, Crypto.seal(CTX, userId, data));
    }

    public static List<ObjectNode> listWorkouts(long userId, String from, String to) {
        StringBuilder where = new StringBuilder("user_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(userId);
        if (from != null) {
            where.append(" AND date >= ?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND date <= ?");
            params.add(to);
        }
        return Database.query("SELECT * FROM workouts WHERE " + where + " ORDER BY date ASC, id ASC", WorkoutRepository::map, params.toArray());
    }

    /** Tage mit mindestens einem Training bis einschließlich until, aufsteigend (für die Trainings-Serie). */
    public static List<String> workoutDays(long userId, String until) {
        return Database.query("SELECT DISTINCT date FROM workouts WHERE user_id = ? AND date <= ? ORDER BY date",
                rs -> rs.getString(1), userId, until);
    }

    public static ObjectNode getWorkoutBySession(long userId, long sessionId) {
        return Database.queryOne("SELECT * FROM workouts WHERE user_id = ? AND session_id = ? ORDER BY id LIMIT 1", WorkoutRepository::map, userId, sessionId);
    }

    public static void linkWorkoutToSession(long userId, long workoutId, long sessionId) {
        Database.update("UPDATE workouts SET session_id = ? WHERE id = ? AND user_id = ?", sessionId, workoutId, userId);
    }

    public static boolean deleteWorkout(long userId, long id) {
        return Database.update("DELETE FROM workouts WHERE id = ? AND user_id = ?", id, userId) > 0;
    }

    /**
     * Entfernt das Training, das beim Abhaken einer Plan-Einheit entstanden ist.
     * Importierte Trainings bleiben erhalten (sie haben ja stattgefunden), werden aber vom Plan gelöst.
     */
    public static void deletePlanWorkoutForSession(long userId, long sessionId) {
        Database.update("DELETE FROM workouts WHERE user_id = ? AND session_id = ? AND source = 'plan'", userId, sessionId);
        Database.update("UPDATE workouts SET session_id = NULL WHERE user_id = ? AND session_id = ?", userId, sessionId);
    }
}
