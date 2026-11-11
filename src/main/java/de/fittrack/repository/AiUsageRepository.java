package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Json;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** KI-Nutzung: Anfragen und verbrauchte Tokens (Port von server/repositories/aiUsage.js). */
public final class AiUsageRepository {

    private AiUsageRepository() {
    }

    /** Verbrauch eines Nutzers in einem Zeitraum. */
    public record Usage(long tokens, long requests) {
    }

    /** Anzahl der Plan-Generierungen seit einem Zeitpunkt (Tageslimit). */
    public static long countAiUsageSince(long userId, String sinceIso, List<String> kinds) {
        String placeholders = String.join(",", kinds.stream().map(k -> "?").toList());
        List<Object> params = new ArrayList<>(List.of(userId, sinceIso));
        params.addAll(kinds);
        return Database.queryLong("SELECT COUNT(*) AS n FROM ai_usage WHERE user_id = ? AND created_at >= ? AND kind IN (" + placeholders + ")",
                params.toArray());
    }

    public static long countAiUsageSince(long userId, String sinceIso) {
        return countAiUsageSince(userId, sinceIso, List.of("training_plan", "meal_plan"));
    }

    /** Speichert eine KI-Nutzung mit verbrauchten Tokens (0 bei Vorlagen ohne KI, model = null). */
    public static void recordAiUsage(long userId, String kind, String model, long inputTokens, long outputTokens) {
        Database.update("INSERT INTO ai_usage (user_id, kind, model, input_tokens, output_tokens) VALUES (?, ?, ?, ?, ?)",
                userId, kind, model, inputTokens, outputTokens);
    }

    public static long tokensUsedSince(long userId, String sinceIso) {
        return Database.queryLong("SELECT COALESCE(SUM(input_tokens + output_tokens), 0) AS n FROM ai_usage WHERE user_id = ? AND created_at >= ?",
                userId, sinceIso);
    }

    public static long totalTokensSince(String sinceIso) {
        return Database.queryLong("SELECT COALESCE(SUM(input_tokens + output_tokens), 0) AS n FROM ai_usage WHERE created_at >= ?", sinceIso);
    }

    /** Alle KI-Anfragen eines Nutzers (für den DSGVO-Export). */
    public static List<ObjectNode> listForUser(long userId) {
        return Database.query("SELECT kind, model, input_tokens, output_tokens, created_at FROM ai_usage WHERE user_id = ? ORDER BY created_at",
                rs -> Json.obj("kind", rs.getString("kind"), "model", rs.getString("model"), "inputTokens", rs.getLong("input_tokens"),
                        "outputTokens", rs.getLong("output_tokens"), "createdAt", rs.getString("created_at")), userId);
    }

    /** Verbrauch je Nutzer (für die Admin-Tabelle). */
    public static Map<Long, Usage> usageByUserSince(String sinceIso) {
        Map<Long, Usage> out = new HashMap<>();
        Database.query("""
                SELECT user_id, COALESCE(SUM(input_tokens + output_tokens), 0) AS tokens, COUNT(*) AS requests
                FROM ai_usage WHERE created_at >= ? GROUP BY user_id""",
                rs -> out.put(rs.getLong("user_id"), new Usage(rs.getLong("tokens"), rs.getLong("requests"))), sinceIso);
        return out;
    }

    /** Verbrauch je Tag und Modell (für das Diagramm im Admin-Bereich): [{ date, model, input, output, requests }] */
    public static List<ObjectNode> usageByDaySince(String sinceIso) {
        return Database.query("""
                SELECT substr(created_at, 1, 10) AS day, model, COALESCE(SUM(input_tokens), 0) AS input,
                       COALESCE(SUM(output_tokens), 0) AS output, COUNT(*) AS requests
                FROM ai_usage WHERE created_at >= ? GROUP BY day, model ORDER BY day ASC""",
                rs -> Json.obj("date", rs.getString("day"), "model", rs.getString("model"), "input", rs.getLong("input"),
                        "output", rs.getLong("output"), "requests", rs.getLong("requests")), sinceIso);
    }

    /** Verbrauch je Art der Anfrage: [{ kind, input, output, requests }] */
    public static List<ObjectNode> usageByKindSince(String sinceIso) {
        return Database.query("""
                SELECT kind, COALESCE(SUM(input_tokens), 0) AS input, COALESCE(SUM(output_tokens), 0) AS output, COUNT(*) AS requests
                FROM ai_usage WHERE created_at >= ? GROUP BY kind ORDER BY requests DESC""",
                rs -> Json.obj("kind", rs.getString("kind"), "input", rs.getLong("input"), "output", rs.getLong("output"),
                        "requests", rs.getLong("requests")), sinceIso);
    }

    /** Verbrauch je Modell (für die Kostenschätzung): [{ model, kind, input, output, requests }] */
    public static List<ObjectNode> usageByModelSince(String sinceIso) {
        return Database.query("""
                SELECT model, kind, COALESCE(SUM(input_tokens), 0) AS input, COALESCE(SUM(output_tokens), 0) AS output, COUNT(*) AS requests
                FROM ai_usage WHERE created_at >= ? AND model IS NOT NULL GROUP BY model, kind""",
                rs -> Json.obj("model", rs.getString("model"), "kind", rs.getString("kind"), "input", rs.getLong("input"),
                        "output", rs.getLong("output"), "requests", rs.getLong("requests")), sinceIso);
    }
}
