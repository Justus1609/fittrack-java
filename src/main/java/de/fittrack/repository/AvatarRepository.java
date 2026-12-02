package de.fittrack.repository;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hochgeladenes Profilbild und freigeschaltete Avatar-Objekte.
 * Die Avatar-Einstellungen selbst (Hautfarbe, Frisur, …) stehen im Profil des Nutzers.
 */
public final class AvatarRepository {

    private static final String PHOTO_CTX = "profile_photos";

    private AvatarRepository() {
    }

    /**
     * @param type      MIME-Typ (image/jpeg oder image/png)
     * @param updatedAt Zeitpunkt des Hochladens – dient im Frontend auch als Versionsnummer der Bildadresse
     */
    public record Photo(String type, byte[] bytes, String updatedAt) {
    }

    // ------------------------------------------------------------------ Profilbild

    /** Speichert das Bild verschlüsselt (ersetzt ein vorhandenes) und liefert den Zeitpunkt. */
    public static String savePhoto(long userId, String type, byte[] bytes) {
        String now = Dates.nowIso();
        String sealed = Crypto.seal(PHOTO_CTX, userId, Json.obj("type", type, "data", Base64.getEncoder().encodeToString(bytes)));
        Database.update("""
                INSERT INTO profile_photos (user_id, data_enc, updated_at) VALUES (?, ?, ?)
                ON CONFLICT(user_id) DO UPDATE SET data_enc = excluded.data_enc, updated_at = excluded.updated_at""",
                userId, sealed, now);
        return now;
    }

    public static Photo findPhoto(long userId) {
        return Database.queryOne("SELECT data_enc, updated_at FROM profile_photos WHERE user_id = ?", rs -> {
            JsonNode data = Crypto.unseal(PHOTO_CTX, userId, rs.getString("data_enc"));
            return new Photo(data.get("type").asText(), Base64.getDecoder().decode(data.get("data").asText()), rs.getString("updated_at"));
        }, userId);
    }

    public static boolean deletePhoto(long userId) {
        return Database.update("DELETE FROM profile_photos WHERE user_id = ?", userId) > 0;
    }

    // ------------------------------------------------------------------ Freigeschaltete Objekte

    /** Objekt-Schlüssel → Zeitpunkt der Freischaltung, älteste zuerst. */
    public static Map<String, String> unlocks(long userId) {
        Map<String, String> out = new LinkedHashMap<>();
        List<String[]> rows = Database.query("SELECT item_id, unlocked_at FROM avatar_unlocks WHERE user_id = ? ORDER BY unlocked_at, item_id",
                rs -> new String[] {rs.getString(1), rs.getString(2)}, userId);
        for (String[] row : rows) out.put(row[0], row[1]);
        return out;
    }

    /** Schaltet ein Objekt frei. Liefert false, wenn es schon freigeschaltet war. */
    public static boolean unlock(long userId, String itemId) {
        return Database.insert("INSERT OR IGNORE INTO avatar_unlocks (user_id, item_id, unlocked_at) VALUES (?, ?, ?)",
                userId, itemId, Dates.nowIso()) != null;
    }

    public static void clearUnlocks(long userId) {
        Database.update("DELETE FROM avatar_unlocks WHERE user_id = ?", userId);
    }
}
