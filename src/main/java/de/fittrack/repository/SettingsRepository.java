package de.fittrack.repository;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;

/** Dashboard-Layout pro Nutzer (Port von server/repositories/settings.js, keine sensiblen Daten). */
public final class SettingsRepository {

    private SettingsRepository() {
    }

    public static JsonNode getDashboardLayout(long userId) {
        String json = Database.queryOne("SELECT dashboard FROM user_settings WHERE user_id = ?", rs -> rs.getString(1), userId);
        if (json == null) return Constants.DEFAULT_DASHBOARD.deepCopy();
        try {
            return Json.parse(json);
        } catch (IllegalArgumentException e) {
            return Constants.DEFAULT_DASHBOARD.deepCopy();
        }
    }

    public static void saveDashboardLayout(long userId, JsonNode layout) {
        Database.update("""
                INSERT INTO user_settings (user_id, dashboard, updated_at) VALUES (?, ?, ?)
                ON CONFLICT(user_id) DO UPDATE SET dashboard = excluded.dashboard, updated_at = excluded.updated_at""",
                userId, Json.stringify(layout), Dates.nowIso());
    }
}
