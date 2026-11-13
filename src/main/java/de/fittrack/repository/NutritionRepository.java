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

/** Ernährung: Tagebuch, eigene Lebensmittel, Essenspläne, Lebensmittel-Cache (Port von server/repositories/nutrition.js). */
public final class NutritionRepository {

    private NutritionRepository() {
    }

    // ------------------------------------------------------------------ Tagebuch
    private static final String LOG_CTX = "food_log";

    /** { ...data, id, date, meal } */
    private static ObjectNode mapLogEntry(ResultSet rs) throws SQLException {
        ObjectNode e = (ObjectNode) Crypto.unseal(LOG_CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        e.put("id", rs.getLong("id"));
        e.put("date", rs.getString("date"));
        e.put("meal", rs.getString("meal"));
        return e;
    }

    /** Neuer Eintrag: date und meal sind Spalten, der Rest wird verschlüsselt. */
    public static long addLogEntry(long userId, ObjectNode entry) {
        ObjectNode data = entry.deepCopy();
        String date = Json.str(data, "date");
        String meal = Json.str(data, "meal");
        data.remove(List.of("date", "meal"));
        return Database.insert("INSERT INTO food_log (user_id, date, meal, data_enc) VALUES (?, ?, ?, ?)",
                userId, date, meal, Crypto.seal(LOG_CTX, userId, data));
    }

    public static List<Long> addLogEntries(long userId, List<ObjectNode> entries) {
        return Database.transaction(() -> {
            List<Long> ids = new ArrayList<>();
            for (ObjectNode e : entries) ids.add(addLogEntry(userId, e));
            return ids;
        });
    }

    public static List<ObjectNode> listLogEntries(long userId, String from, String to) {
        return Database.query("SELECT * FROM food_log WHERE user_id = ? AND date BETWEEN ? AND ? ORDER BY date ASC, id ASC",
                NutritionRepository::mapLogEntry, userId, from, to);
    }

    /** Tage mit mindestens einem Tagebucheintrag bis einschließlich until, aufsteigend (für die Ernährungs-Serie). */
    public static List<String> loggedDays(long userId, String until) {
        return Database.query("SELECT DISTINCT date FROM food_log WHERE user_id = ? AND date <= ? ORDER BY date",
                rs -> rs.getString(1), userId, until);
    }

    public static List<ObjectNode> listLogEntries(long userId, String date) {
        return listLogEntries(userId, date, date);
    }

    public static ObjectNode getLogEntry(long userId, long id) {
        return Database.queryOne("SELECT * FROM food_log WHERE id = ? AND user_id = ?", NutritionRepository::mapLogEntry, id, userId);
    }

    /** Mahlzeit ändern (null = unverändert) und Daten zusammenführen. */
    public static boolean updateLogEntry(long userId, long id, String meal, ObjectNode dataPatch) {
        String[] row = Database.queryOne("SELECT meal, data_enc FROM food_log WHERE id = ? AND user_id = ?",
                rs -> new String[] {rs.getString("meal"), rs.getString("data_enc")}, id, userId);
        if (row == null) return false;
        ObjectNode merged = (ObjectNode) Crypto.unseal(LOG_CTX, userId, row[1]);
        if (dataPatch != null) merged.setAll(dataPatch);
        Database.update("UPDATE food_log SET meal = ?, data_enc = ? WHERE id = ?",
                meal != null ? meal : row[0], Crypto.seal(LOG_CTX, userId, merged), id);
        return true;
    }

    public static boolean deleteLogEntry(long userId, long id) {
        return Database.update("DELETE FROM food_log WHERE id = ? AND user_id = ?", id, userId) > 0;
    }

    // ------------------------------------------------------------------ Eigene Lebensmittel
    private static final String CUSTOM_CTX = "custom_foods";

    /** { ...data, id } */
    private static ObjectNode mapCustomFood(ResultSet rs) throws SQLException {
        ObjectNode f = (ObjectNode) Crypto.unseal(CUSTOM_CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        f.put("id", rs.getLong("id"));
        return f;
    }

    public static long createCustomFood(long userId, ObjectNode food) {
        return Database.insert("INSERT INTO custom_foods (user_id, data_enc) VALUES (?, ?)", userId, Crypto.seal(CUSTOM_CTX, userId, food));
    }

    public static List<ObjectNode> listCustomFoods(long userId) {
        return Database.query("SELECT * FROM custom_foods WHERE user_id = ? ORDER BY id DESC", NutritionRepository::mapCustomFood, userId);
    }

    public static ObjectNode getCustomFood(long userId, long id) {
        return Database.queryOne("SELECT * FROM custom_foods WHERE id = ? AND user_id = ?", NutritionRepository::mapCustomFood, id, userId);
    }

    public static boolean deleteCustomFood(long userId, long id) {
        return Database.update("DELETE FROM custom_foods WHERE id = ? AND user_id = ?", id, userId) > 0;
    }

    // ------------------------------------------------------------------ Essenspläne
    private static final String PLAN_CTX = "meal_plans";

    /** { ...data, id, startDate, endDate, origin, createdAt } */
    private static ObjectNode mapMealPlan(ResultSet rs) throws SQLException {
        ObjectNode p = (ObjectNode) Crypto.unseal(PLAN_CTX, rs.getLong("user_id"), rs.getString("data_enc"));
        p.put("id", rs.getLong("id"));
        p.put("startDate", rs.getString("start_date"));
        p.put("endDate", rs.getString("end_date"));
        p.put("origin", rs.getString("origin"));
        p.put("createdAt", rs.getString("created_at"));
        return p;
    }

    public static long createMealPlan(long userId, String startDate, String endDate, String origin, ObjectNode data) {
        return Database.insert("INSERT INTO meal_plans (user_id, start_date, end_date, origin, data_enc) VALUES (?, ?, ?, ?, ?)",
                userId, startDate, endDate, origin, Crypto.seal(PLAN_CTX, userId, data));
    }

    public static List<ObjectNode> listMealPlans(long userId) {
        return Database.query("SELECT * FROM meal_plans WHERE user_id = ? ORDER BY created_at DESC", NutritionRepository::mapMealPlan, userId);
    }

    /** Der zuletzt erstellte Essensplan, der diesen Tag enthält (oder null). */
    public static ObjectNode mealPlanFor(long userId, String date) {
        return Database.queryOne("""
                SELECT * FROM meal_plans WHERE user_id = ? AND start_date <= ? AND end_date >= ?
                ORDER BY created_at DESC, id DESC LIMIT 1""", NutritionRepository::mapMealPlan, userId, date, date);
    }

    public static ObjectNode getMealPlan(long userId, long id) {
        return Database.queryOne("SELECT * FROM meal_plans WHERE id = ? AND user_id = ?", NutritionRepository::mapMealPlan, id, userId);
    }

    public static boolean deleteMealPlan(long userId, long id) {
        return Database.update("DELETE FROM meal_plans WHERE id = ? AND user_id = ?", id, userId) > 0;
    }

    // ------------------------------------------------------------------ Lebensmittel-Cache (öffentliche Daten)

    public static JsonNode getCachedFood(String provider, String providerId) {
        String json = Database.queryOne("SELECT data FROM food_cache WHERE provider = ? AND provider_id = ?",
                rs -> rs.getString(1), provider, providerId);
        return json == null ? null : Json.parse(json);
    }

    public static void cacheFood(String provider, String providerId, JsonNode food) {
        Database.update("""
                INSERT INTO food_cache (provider, provider_id, data) VALUES (?, ?, ?)
                ON CONFLICT(provider, provider_id) DO UPDATE SET data = excluded.data,
                fetched_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')""", provider, providerId, Json.stringify(food));
    }
}
