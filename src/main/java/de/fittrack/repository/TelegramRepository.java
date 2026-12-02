package de.fittrack.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * Telegram-Einstellungen eines Nutzers (eingeschaltet, Uhrzeiten, verbundener Chat) und das Protokoll der
 * verschickten Nachrichten. Die Chat-ID liegt verschlüsselt in der Datenbank; für die Zuordnung eingehender
 * Nachrichten gibt es zusätzlich ihren HMAC (wie bei der E-Mail-Adresse).
 */
public final class TelegramRepository {

    private static final String CHAT_CTX = "telegram_settings";

    private TelegramRepository() {
    }

    /**
     * @param times         Uhrzeit ("HH:MM") je Mahlzeit; null = zu dieser Mahlzeit keine Nachricht
     * @param chatId        verbundener Chat oder null
     * @param chatName      Name des Telegram-Kontos, wie er bei der Verbindung gemeldet wurde
     * @param linkExpiresAt bis wann ein offener Verbindungscode gilt (oder null)
     * @param lastError     letzte Ablehnung durch Telegram (oder null)
     * @param checkinEnabled abends an den Tages-Check-in erinnern
     * @param checkinTime   Uhrzeit dieser Erinnerung ("HH:MM")
     */
    public record Settings(long userId, boolean enabled, ObjectNode times, Long chatId, String chatName, String connectedAt,
                           String linkExpiresAt, String lastError, boolean checkinEnabled, String checkinTime) {

        public boolean connected() {
            return chatId != null;
        }
    }

    /** Vorschlag für die Check-in-Erinnerung: abends, wenn der Tag gelaufen ist. */
    public static final String DEFAULT_CHECKIN_TIME = "21:30";

    /** Übliche Essenszeiten als Vorschlag, solange der Nutzer nichts eingestellt hat. */
    public static ObjectNode defaultTimes() {
        return Json.obj("breakfast", "07:30", "lunch", "12:30", "dinner", "19:00", "snack", "15:30");
    }

    private static Settings map(ResultSet rs) throws SQLException {
        long userId = rs.getLong("user_id");
        JsonNode chat = rs.getString("chat_enc") == null ? null : Crypto.unseal(CHAT_CTX, userId, rs.getString("chat_enc"));
        JsonNode times;
        try {
            times = Json.parse(rs.getString("times"));
        } catch (IllegalArgumentException e) {
            times = null;
        }
        return new Settings(
                userId,
                rs.getInt("enabled") == 1,
                times instanceof ObjectNode o ? o : defaultTimes(),
                chat == null ? null : chat.get("id").asLong(),
                chat == null ? null : Json.str(chat, "name"),
                chat == null ? null : Json.str(chat, "connectedAt"),
                rs.getString("link_expires_at"),
                rs.getString("last_error"),
                rs.getInt("checkin_enabled") == 1,
                rs.getString("checkin_time") == null ? DEFAULT_CHECKIN_TIME : rs.getString("checkin_time"));
    }

    /** Einstellungen des Nutzers; ohne gespeicherte Einstellungen: ausgeschaltet, nicht verbunden, übliche Zeiten. */
    public static Settings find(long userId) {
        Settings s = Database.queryOne("SELECT * FROM telegram_settings WHERE user_id = ?", TelegramRepository::map, userId);
        return s != null ? s : new Settings(userId, false, defaultTimes(), null, null, null, null, null, false, DEFAULT_CHECKIN_TIME);
    }

    private static void ensureRow(long userId) {
        Database.update("INSERT OR IGNORE INTO telegram_settings (user_id, times) VALUES (?, ?)", userId, Json.stringify(defaultTimes()));
    }

    public static void save(long userId, boolean enabled, ObjectNode times) {
        ensureRow(userId);
        Database.update("UPDATE telegram_settings SET enabled = ?, times = ?, updated_at = ? WHERE user_id = ?",
                enabled ? 1 : 0, Json.stringify(times), Dates.nowIso(), userId);
    }

    /** Erinnerung an den Tages-Check-in ein/aus und ihre Uhrzeit. */
    public static void saveCheckin(long userId, boolean enabled, String time) {
        ensureRow(userId);
        Database.update("UPDATE telegram_settings SET checkin_enabled = ?, checkin_time = ?, updated_at = ? WHERE user_id = ?",
                enabled ? 1 : 0, time, Dates.nowIso(), userId);
    }

    /** Alle, die an den Check-in erinnert werden wollen: eingeschaltet und verbunden. */
    public static List<Settings> listCheckinReminders() {
        return Database.query("SELECT * FROM telegram_settings WHERE checkin_enabled = 1 AND chat_enc IS NOT NULL", TelegramRepository::map);
    }

    /** /stop: Essensplan und Check-in-Erinnerung aus. */
    public static void stopAll(long userId) {
        Database.update("UPDATE telegram_settings SET enabled = 0, checkin_enabled = 0, updated_at = ? WHERE user_id = ?", Dates.nowIso(), userId);
    }

    public static void setEnabled(long userId, boolean enabled) {
        Database.update("UPDATE telegram_settings SET enabled = ?, updated_at = ? WHERE user_id = ?", enabled ? 1 : 0, Dates.nowIso(), userId);
    }

    /** Merkt sich die letzte Ablehnung durch Telegram (null löscht sie). */
    public static void setLastError(long userId, String message) {
        Database.update("UPDATE telegram_settings SET last_error = ?, updated_at = ? WHERE user_id = ?", message, Dates.nowIso(), userId);
    }

    // ------------------------------------------------------------------ Verbinden

    /** Legt den HMAC eines neuen Verbindungscodes ab (ein früherer Code wird damit ungültig). */
    public static void setLinkCode(long userId, String codeHash, String expiresAt) {
        ensureRow(userId);
        Database.update("UPDATE telegram_settings SET link_code_hash = ?, link_expires_at = ?, updated_at = ? WHERE user_id = ?",
                codeHash, expiresAt, Dates.nowIso(), userId);
    }

    /** Nutzer, zu dem ein noch gültiger Verbindungscode gehört (oder null). */
    public static Long userForLinkCode(String codeHash) {
        return Database.queryOne("SELECT user_id FROM telegram_settings WHERE link_code_hash = ? AND link_expires_at > ?",
                rs -> rs.getLong(1), codeHash, Dates.nowIso());
    }

    /** Verbindet den Chat mit dem Nutzer; der Verbindungscode ist damit verbraucht. */
    public static void connect(long userId, long chatId, String chatName, String chatHash) {
        ensureRow(userId);
        String sealed = Crypto.seal(CHAT_CTX, userId, Json.obj("id", chatId, "name", chatName, "connectedAt", Dates.nowIso()));
        Database.update("""
                UPDATE telegram_settings SET chat_enc = ?, chat_hash = ?, link_code_hash = NULL, link_expires_at = NULL,
                       last_error = NULL, updated_at = ? WHERE user_id = ?""", sealed, chatHash, Dates.nowIso(), userId);
    }

    /** Trennt die Verbindung und schaltet die Nachrichten aus. */
    public static void disconnect(long userId) {
        Database.update("""
                UPDATE telegram_settings SET chat_enc = NULL, chat_hash = NULL, link_code_hash = NULL, link_expires_at = NULL,
                       enabled = 0, checkin_enabled = 0, last_error = NULL, updated_at = ? WHERE user_id = ?""", Dates.nowIso(), userId);
    }

    /** Nutzer, die mit diesem Chat verbunden sind (für Befehle und Fragen aus Telegram), zuletzt geänderte zuletzt. */
    public static List<Long> usersForChat(String chatHash) {
        return Database.query("SELECT user_id FROM telegram_settings WHERE chat_hash = ? ORDER BY updated_at, user_id", rs -> rs.getLong(1), chatHash);
    }

    /** Alle, die gerade Nachrichten bekommen sollen: eingeschaltet und verbunden. */
    public static List<Settings> listActive() {
        return Database.query("SELECT * FROM telegram_settings WHERE enabled = 1 AND chat_enc IS NOT NULL", TelegramRepository::map);
    }

    // ------------------------------------------------------------------ Verschickte Nachrichten

    /**
     * Reserviert die Nachricht für diesen Tag und diese Mahlzeit. Liefert false, wenn sie schon verschickt
     * (oder gerade von einem anderen Thread reserviert) wurde – so geht nie etwas doppelt hinaus.
     */
    public static boolean claim(long userId, String date, String meal) {
        return Database.update("INSERT OR IGNORE INTO telegram_deliveries (user_id, date, meal, sent_at) VALUES (?, ?, ?, ?)",
                userId, date, meal, Dates.nowIso()) > 0;
    }

    /** Gibt eine Reservierung wieder frei, wenn das Senden gescheitert ist (dann folgt ein neuer Versuch). */
    public static void release(long userId, String date, String meal) {
        Database.update("DELETE FROM telegram_deliveries WHERE user_id = ? AND date = ? AND meal = ?", userId, date, meal);
    }

    /** Wurde seit diesem Tag (einschließlich) schon eine Nachricht dieser Art verschickt? */
    public static boolean deliveredSince(long userId, String meal, String fromDate) {
        return Database.queryLong("SELECT COUNT(*) FROM telegram_deliveries WHERE user_id = ? AND meal = ? AND date >= ?", userId, meal, fromDate) > 0;
    }

    /** Altes Protokoll löschen (gebraucht wird es nur für den laufenden Tag und den Wochen-Hinweis). */
    public static void purgeDeliveriesBefore(String date) {
        Database.update("DELETE FROM telegram_deliveries WHERE date < ?", date);
    }
}
