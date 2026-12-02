package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * Tagesfragen (Insights) und ihre Antworten. Frage und Antwort liegen verschlüsselt,
 * im Klartext stehen nur IDs, Reihenfolge, aktiv/pausiert und das Datum.
 */
public final class CheckinRepository {

    private static final String Q_CTX = "checkin_questions";
    private static final String A_CTX = "checkin_answers";

    private CheckinRepository() {
    }

    /** Eine Antwort: Frage, Tag und Wert (Ja = 1, Nein = 0, sonst der Skalenwert). */
    public record Answer(long questionId, String date, double value) {
    }

    /** { ...data, id, position, active } */
    private static ObjectNode mapQuestion(ResultSet rs) throws SQLException {
        ObjectNode q = (ObjectNode) Crypto.unseal(Q_CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        q.put("id", rs.getLong("id"));
        q.put("position", rs.getInt("position"));
        q.put("active", rs.getInt("active") == 1);
        return q;
    }

    public static List<ObjectNode> questions(long userId) {
        return Database.query("SELECT * FROM checkin_questions WHERE user_id = ? ORDER BY position, id", CheckinRepository::mapQuestion, userId);
    }

    public static ObjectNode question(long userId, long id) {
        return Database.queryOne("SELECT * FROM checkin_questions WHERE id = ? AND user_id = ?", CheckinRepository::mapQuestion, id, userId);
    }

    public static long countQuestions(long userId) {
        return Database.queryLong("SELECT COUNT(*) FROM checkin_questions WHERE user_id = ?", userId);
    }

    public static long addQuestion(long userId, ObjectNode data) {
        long position = Database.queryLong("SELECT COALESCE(MAX(position), -1) + 1 FROM checkin_questions WHERE user_id = ?", userId);
        return Database.insert("INSERT INTO checkin_questions (user_id, position, data_enc) VALUES (?, ?, ?)",
                userId, position, Crypto.seal(Q_CTX, userId, data));
    }

    public static boolean updateQuestion(long userId, long id, ObjectNode data) {
        return Database.update("UPDATE checkin_questions SET data_enc = ? WHERE id = ? AND user_id = ?",
                Crypto.seal(Q_CTX, userId, data), id, userId) > 0;
    }

    public static boolean setActive(long userId, long id, boolean active) {
        return Database.update("UPDATE checkin_questions SET active = ? WHERE id = ? AND user_id = ?", active ? 1 : 0, id, userId) > 0;
    }

    /** Neue Reihenfolge; IDs, die nicht dem Nutzer gehören, ändern nichts. */
    public static void reorder(long userId, List<Long> ids) {
        Database.transaction(() -> {
            for (int i = 0; i < ids.size(); i++) {
                Database.update("UPDATE checkin_questions SET position = ? WHERE id = ? AND user_id = ?", i, ids.get(i), userId);
            }
        });
    }

    /** Löscht die Frage samt aller Antworten (ON DELETE CASCADE). */
    public static boolean deleteQuestion(long userId, long id) {
        return Database.update("DELETE FROM checkin_questions WHERE id = ? AND user_id = ?", id, userId) > 0;
    }

    // ------------------------------------------------------------------ Antworten

    private static Answer mapAnswer(ResultSet rs) throws SQLException {
        double value = Crypto.unseal(A_CTX, rs.getLong("user_id"), rs.getString("value_enc")).path("v").asDouble();
        return new Answer(rs.getLong("question_id"), rs.getString("date"), value);
    }

    public static List<Answer> answers(long userId, String from, String to) {
        return Database.query("SELECT * FROM checkin_answers WHERE user_id = ? AND date BETWEEN ? AND ? ORDER BY date, question_id",
                CheckinRepository::mapAnswer, userId, from, to);
    }

    /** Speichert oder ersetzt die Antwort einer Frage für einen Tag. */
    public static void saveAnswer(long userId, long questionId, String date, double value) {
        Database.update("INSERT INTO checkin_answers (user_id, question_id, date, value_enc) VALUES (?, ?, ?, ?) "
                        + "ON CONFLICT (user_id, question_id, date) DO UPDATE SET value_enc = excluded.value_enc, "
                        + "updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')",
                userId, questionId, date, Crypto.seal(A_CTX, userId, Json.obj("v", value)));
    }

    public static void deleteAnswer(long userId, long questionId, String date) {
        Database.update("DELETE FROM checkin_answers WHERE user_id = ? AND question_id = ? AND date = ?", userId, questionId, date);
    }

    /** Alles löschen (Beispieldaten zurücksetzen). */
    public static int deleteAll(long userId) {
        return Database.update("DELETE FROM checkin_questions WHERE user_id = ?", userId);
    }
}
