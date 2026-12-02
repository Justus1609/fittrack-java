package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.service.telegram.TelegramCheckin;
import de.fittrack.service.telegram.TelegramService;
import de.fittrack.testsupport.FakeTelegramServer;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tages-Check-in per Telegram: Knöpfe statt Tippen, eine Nachricht blättert weiter, Erinnerung am Abend. */
class TelegramCheckinTest {

    private static String base;
    private static FakeTelegramServer bot;
    private static final AtomicLong CHAT_ID = new AtomicLong(90_000);

    @BeforeAll
    static void start() throws Exception {
        bot = new FakeTelegramServer();
        base = TestServer.start(Map.of("TELEGRAM_BOT_TOKEN", FakeTelegramServer.TOKEN, "TELEGRAM_BASE_URL", bot.url(), "TELEGRAM_INTERVAL_SECONDS", "0"));
    }

    @AfterAll
    static void stop() {
        bot.stop();
    }

    @BeforeEach
    void reset() {
        bot.sent.clear();
        bot.edits.clear();
        bot.callbackAnswers.clear();
        Database.update("UPDATE telegram_settings SET enabled = 0, checkin_enabled = 0");
    }

    private record Account(TestUsers.TestUser user, long chatId, long caffeine, long stress) {
    }

    /** Konto mit zwei Fragen (Koffein Ja/Nein, Stress 1–10), über den Link mit einem Chat verbunden. */
    private static Account account(String email) {
        TestUsers.TestUser u = TestUsers.create(base, email);
        long caffeine = u.api().call("POST", "/insights/questions", Json.obj("template", "caffeine")).data().get("question").get("id").asLong();
        long stress = u.api().call("POST", "/insights/questions", Json.obj("template", "stress")).data().get("question").get("id").asLong();
        long chatId = CHAT_ID.incrementAndGet();
        String url = u.api().call("POST", "/telegram/link").data().get("url").asText();
        bot.incoming(chatId, "/start " + url.substring(url.indexOf("start=") + 6), "Alex");
        assertTrue(u.api().call("POST", "/telegram/link/check").data().get("connected").asBoolean());
        bot.sent.clear();
        return new Account(u, chatId, caffeine, stress);
    }

    private static List<String> buttons(JsonNode message) {
        List<String> out = new ArrayList<>();
        for (JsonNode row : message.path("reply_markup").path("inline_keyboard")) for (JsonNode b : row) out.add(b.get("text").asText());
        return out;
    }

    private static String data(JsonNode message, String text) {
        for (JsonNode row : message.path("reply_markup").path("inline_keyboard")) {
            for (JsonNode b : row) if (b.get("text").asText().equals(text)) return b.get("callback_data").asText();
        }
        throw new AssertionError("Kein Knopf „" + text + "“ in " + message);
    }

    private static JsonNode lastEdit() {
        return bot.edits.get(bot.edits.size() - 1);
    }

    private static JsonNode answerOf(Account a, String date, long qid) {
        for (JsonNode q : a.user().api().call("GET", "/insights/checkin?date=" + date).data().get("questions")) {
            if (q.get("id").asLong() == qid) return q.get("answer");
        }
        return null;
    }

    @Test
    void checkinMitKnoepfenInEinerNachricht() {
        Account a = account("tg-checkin@test.de");
        String date = TelegramCheckin.checkinDate(LocalDateTime.now());
        bot.incoming(a.chatId(), "/checkin", "Alex");
        TelegramService.processUpdates();
        assertEquals(1, bot.sent.size());
        JsonNode first = bot.sent.get(0);
        assertTrue(first.get("text").asText().contains("Hast du heute Koffein getrunken?"), first.toString());
        assertTrue(first.get("text").asText().contains("Frage 1 von 2"));
        assertEquals(List.of("Ja", "Nein", "Überspringen"), buttons(first));
        assertTrue(data(first, "Ja").getBytes().length <= 64, "callback_data höchstens 64 Byte");

        // Ja: gespeichert, dieselbe Nachricht zeigt die Skala mit 1–5 / 6–10 und Zurück
        bot.tap(a.chatId(), 1, data(first, "Ja"));
        TelegramService.processUpdates();
        assertEquals(1, bot.sent.size(), "keine neue Nachricht, sondern bearbeitet");
        assertEquals(1, answerOf(a, date, a.caffeine()).asInt());
        JsonNode scale = lastEdit();
        assertEquals(1, scale.get("message_id").asLong());
        assertTrue(scale.get("text").asText().contains("Wie viel Stress hattest du heute?"));
        assertTrue(scale.get("text").asText().contains("1 = kaum · 10 = sehr viel"));
        assertEquals(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "‹ Zurück", "Überspringen"), buttons(scale));
        assertEquals(5, scale.get("reply_markup").get("inline_keyboard").get(0).size());
        assertEquals("Gespeichert", bot.callbackAnswers.get(0).get("text").asText());

        // Zurück: vorherige Frage mit markierter Antwort
        bot.tap(a.chatId(), 1, data(scale, "‹ Zurück"));
        TelegramService.processUpdates();
        JsonNode back = lastEdit();
        assertTrue(buttons(back).contains("✓ Ja"), buttons(back).toString());
        assertTrue(back.get("text").asText().contains("Deine Antwort: <b>Ja</b>"));
        assertTrue(buttons(back).contains("Weiter ›"), "beantwortet: Weiter statt Überspringen");

        // Weiter → Skala, 7 antippen → Zusammenfassung
        bot.tap(a.chatId(), 1, data(back, "Weiter ›"));
        TelegramService.processUpdates();
        bot.tap(a.chatId(), 1, data(lastEdit(), "7"));
        TelegramService.processUpdates();
        assertEquals(7, answerOf(a, date, a.stress()).asInt());
        JsonNode summary = lastEdit();
        assertTrue(summary.get("text").asText().contains("Check-in erledigt"), summary.toString());
        assertTrue(summary.get("text").asText().contains("2 von 2 Fragen beantwortet"));
        assertEquals(List.of("Antworten ändern"), buttons(summary));

        // Alles beantwortet: /checkin zeigt gleich die Zusammenfassung
        bot.incoming(a.chatId(), "/checkin", "Alex");
        TelegramService.processUpdates();
        assertTrue(bot.sent.get(bot.sent.size() - 1).get("text").asText().contains("Check-in erledigt"));
    }

    @Test
    void ueberspringenUndUngueltigeKnoepfe() {
        Account a = account("tg-checkin-skip@test.de");
        String date = TelegramCheckin.checkinDate(LocalDateTime.now());
        bot.incoming(a.chatId(), "/checkin", "Alex");
        TelegramService.processUpdates();
        JsonNode first = bot.sent.get(0);
        bot.tap(a.chatId(), 1, data(first, "Überspringen"));
        TelegramService.processUpdates();
        assertNull(bot.callbackAnswers.get(0).get("text"), "Überspringen ohne Einblendung");
        assertTrue(answerOf(a, date, a.caffeine()).isNull());
        bot.tap(a.chatId(), 1, data(lastEdit(), "Überspringen"));
        TelegramService.processUpdates();
        JsonNode summary = lastEdit();
        assertTrue(summary.get("text").asText().contains("0 von 2 Fragen beantwortet"), summary.toString());
        assertTrue(summary.get("text").asText().contains("/checkin nachholen"));

        // Manipulierter Knopf: Wert außerhalb der Skala wird abgelehnt, nichts gespeichert
        String compact = LocalDate.parse(date).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
        bot.tap(a.chatId(), 1, "ci:" + compact + ":" + a.stress() + ":42");
        TelegramService.processUpdates();
        assertTrue(bot.callbackAnswers.get(bot.callbackAnswers.size() - 1).get("text").asText().contains("zwischen 1 und 10"));
        assertTrue(answerOf(a, date, a.stress()).isNull());

        // Fremde Frage aus einem anderen Konto: kein Zugriff
        Account other = account("tg-checkin-fremd@test.de");
        bot.tap(a.chatId(), 1, "ci:" + compact + ":" + other.caffeine() + ":1");
        TelegramService.processUpdates();
        assertTrue(answerOf(other, date, other.caffeine()).isNull());

        // Zu alt: Hinweis statt Speichern
        String old = LocalDate.now().minusDays(30).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
        bot.tap(a.chatId(), 1, "ci:" + old + ":" + a.caffeine() + ":1");
        TelegramService.processUpdates();
        assertTrue(lastEdit().get("text").asText().contains("zu alt"));

        // Nicht verbundener Chat
        bot.tap(123, 1, "ci:" + compact + ":" + a.caffeine() + ":1");
        TelegramService.processUpdates();
        assertTrue(bot.callbackAnswers.get(bot.callbackAnswers.size() - 1).get("show_alert").asBoolean());
        assertTrue(answerOf(a, date, a.caffeine()).isNull());
    }

    @Test
    void erinnerungAmAbendNurWennNochOffen() {
        Account a = account("tg-checkin-remind@test.de");
        assertEquals(400, a.user().api().call("PUT", "/telegram", Json.obj("checkin", Json.obj("time", "25:00"))).status());
        JsonNode status = a.user().api().call("PUT", "/telegram", Json.obj("checkin", Json.obj("enabled", true, "time", "21:30"))).data();
        assertTrue(status.get("checkin").get("enabled").asBoolean());
        assertEquals("21:30", status.get("checkin").get("time").asText());
        assertEquals(2, status.get("checkin").get("questions").asInt());
        assertFalse(status.get("enabled").asBoolean(), "Essensplan bleibt davon unberührt");

        LocalDateTime evening = LocalDateTime.of(LocalDate.now(), LocalTime.of(21, 35));
        assertEquals(0, TelegramService.sendDue(LocalDateTime.of(LocalDate.now(), LocalTime.of(21, 0))), "vor der Zeit nichts");
        assertEquals(1, TelegramService.sendDue(evening));
        JsonNode reminder = bot.sent.get(0);
        assertTrue(reminder.get("text").asText().startsWith("🌙 Zeit für deinen Check-in"), reminder.toString());
        assertEquals(List.of("Ja", "Nein", "Überspringen"), buttons(reminder), "erste Frage gleich zum Antippen");
        assertEquals(0, TelegramService.sendDue(evening.plusMinutes(1)), "nur einmal am Tag");

        // Alles schon in der App beantwortet: keine Erinnerung
        Database.update("DELETE FROM telegram_deliveries WHERE user_id = ?", a.user().id());
        String today = Dates.todayIso();
        a.user().api().call("PUT", "/insights/checkin", Json.obj("date", today, "answers", Json.arrOf(
                Json.obj("questionId", a.caffeine(), "value", false), Json.obj("questionId", a.stress(), "value", 3))));
        assertEquals(0, TelegramService.sendDue(evening), "alles beantwortet");

        // /stop schaltet auch die Erinnerung aus
        bot.incoming(a.chatId(), "/stop", "Alex");
        TelegramService.processUpdates();
        assertFalse(a.user().api().call("GET", "/telegram").data().get("checkin").get("enabled").asBoolean());
    }

    @Test
    void nachMitternachtZaehltDerVortag() {
        assertEquals("2026-11-15", TelegramCheckin.checkinDate(LocalDateTime.of(2026, 11, 16, 0, 30)));
        assertEquals("2026-11-15", TelegramCheckin.checkinDate(LocalDateTime.of(2026, 11, 16, 3, 59)));
        assertEquals("2026-11-16", TelegramCheckin.checkinDate(LocalDateTime.of(2026, 11, 16, 4, 0)));
        assertEquals("2026-11-16", TelegramCheckin.checkinDate(LocalDateTime.of(2026, 11, 16, 21, 30)));
    }

    @Test
    void ohneFragenEinHinweis() {
        TestUsers.TestUser u = TestUsers.create(base, "tg-checkin-leer@test.de");
        long chatId = CHAT_ID.incrementAndGet();
        String url = u.api().call("POST", "/telegram/link").data().get("url").asText();
        bot.incoming(chatId, "/start " + url.substring(url.indexOf("start=") + 6), "Alex");
        u.api().call("POST", "/telegram/link/check");
        bot.sent.clear();
        bot.incoming(chatId, "/checkin", "Alex");
        TelegramService.processUpdates();
        assertTrue(bot.textsTo(chatId).get(0).contains("noch keine Fragen"));
        // Hilfe nennt den Befehl
        bot.incoming(chatId, "/hilfe", "Alex");
        TelegramService.processUpdates();
        assertTrue(bot.textsTo(chatId).get(1).contains("/checkin"));
    }
}
