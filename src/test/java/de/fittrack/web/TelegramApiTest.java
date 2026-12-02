package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.service.MealPlanService;
import de.fittrack.service.ai.StreamSignal;
import de.fittrack.service.telegram.TelegramMessages;
import de.fittrack.service.telegram.TelegramService;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Essensplan per Telegram gegen eine nachgebaute Bot-API: verbinden per Link, Uhrzeiten, Versand zur Essenszeit
 * (genau einmal, mit Nachholfrist), /stop, blockierter Bot. Es geht keine Anfrage nach außen.
 */
class TelegramApiTest {

    private static final String TOKEN = "123456789:TEST-abcdefghijklmnopqrstuvwxyz0123456789";
    private static String base;
    private static HttpServer bot;

    /** Was der nachgebaute Bot empfangen hat bzw. ausliefern soll. */
    private static final List<JsonNode> SENT = Collections.synchronizedList(new ArrayList<>());
    private static final ConcurrentLinkedQueue<ObjectNode> UPDATES = new ConcurrentLinkedQueue<>();
    private static final AtomicLong UPDATE_ID = new AtomicLong(1000);
    private static final AtomicInteger SEND_ERROR = new AtomicInteger(0);
    private static final AtomicLong CHAT_ID = new AtomicLong(50_000);

    @BeforeAll
    static void start() throws IOException {
        bot = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        bot.createContext("/bot" + TOKEN + "/", exchange -> {
            String method = exchange.getRequestURI().getPath().substring(("/bot" + TOKEN + "/").length());
            JsonNode body = Json.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ObjectNode answer;
            int status = 200;
            switch (method) {
                case "getMe" -> answer = Json.obj("ok", true, "result", Json.obj("id", 1, "is_bot", true, "username", "FitTrackTestBot"));
                case "getUpdates" -> {
                    long offset = body.path("offset").asLong(0);
                    List<ObjectNode> pending = new ArrayList<>();
                    // Wie Telegram: Alles vor dem Offset gilt als erledigt
                    UPDATES.removeIf(u -> u.get("update_id").asLong() < offset);
                    pending.addAll(UPDATES);
                    answer = Json.obj("ok", true, "result", Json.arr(pending));
                }
                case "sendMessage" -> {
                    int error = SEND_ERROR.get();
                    if (error != 0) {
                        status = error;
                        answer = Json.obj("ok", false, "error_code", error, "description", "Forbidden: bot was blocked by the user");
                    } else {
                        SENT.add(body);
                        answer = Json.obj("ok", true, "result", Json.obj("message_id", SENT.size()));
                    }
                }
                default -> {
                    status = 404;
                    answer = Json.obj("ok", false, "error_code", 404, "description", "Not Found");
                }
            }
            byte[] bytes = Json.stringify(answer).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        bot.start();
        // Intervall 0: kein Hintergrund-Thread – die Tests lösen Abholen und Versand selbst aus
        base = TestServer.start(Map.of(
                "TELEGRAM_BOT_TOKEN", TOKEN,
                "TELEGRAM_BASE_URL", "http://127.0.0.1:" + bot.getAddress().getPort(),
                "TELEGRAM_INTERVAL_SECONDS", "0"));
    }

    @AfterAll
    static void stop() {
        bot.stop(0);
    }

    @BeforeEach
    void reset() {
        SENT.clear();
        UPDATES.clear();
        SEND_ERROR.set(0);
        // Konten früherer Tests stumm schalten: sendDue verschickt an alle, die eingeschaltet sind
        Database.update("UPDATE telegram_settings SET enabled = 0");
    }

    /** Eine Nachricht, wie Telegram sie dem Bot meldet. */
    private static void incoming(long chatId, String text, String firstName) {
        UPDATES.add(Json.obj("update_id", UPDATE_ID.incrementAndGet(), "message", Json.obj(
                "message_id", 1, "text", text,
                "from", Json.obj("id", chatId, "first_name", firstName),
                "chat", Json.obj("id", chatId, "type", "private"))));
    }

    private static List<String> textsTo(long chatId) {
        List<String> out = new ArrayList<>();
        synchronized (SENT) {
            for (JsonNode m : SENT) if (m.get("chat_id").asLong() == chatId) out.add(m.get("text").asText());
        }
        return out;
    }

    /** Verbindet ein neues Testkonto über den Link mit einem eigenen Chat und liefert die Chat-ID. */
    private static long connect(TestUsers.TestUser u, String firstName) {
        long chatId = CHAT_ID.incrementAndGet();
        String url = u.api().call("POST", "/telegram/link").data().get("url").asText();
        incoming(chatId, "/start " + url.substring(url.indexOf("start=") + 6), firstName);
        assertTrue(u.api().call("POST", "/telegram/link/check").data().get("connected").asBoolean());
        SENT.clear();
        return chatId;
    }

    private static void plan(TestUsers.TestUser u) throws Exception {
        MealPlanService.generateMealPlanForUser(u.id(), Dates.todayIso(), "all", 4, List.of(), p -> { }, new StreamSignal(), true);
    }

    private static LocalDateTime at(int dayOffset, String time) {
        return LocalDateTime.of(LocalDate.now().plusDays(dayOffset), LocalTime.parse(time));
    }

    @Test
    void ohneVerbindungLaesstSichNichtsEinschalten() {
        TestUsers.TestUser u = TestUsers.create(base, "tg-start@test.de");
        ApiClient.Response res = u.api().call("GET", "/telegram");
        assertEquals(200, res.status(), res.text());
        JsonNode s = res.data();
        assertTrue(s.get("available").asBoolean());
        assertEquals("FitTrackTestBot", s.get("botName").asText());
        assertFalse(s.get("connected").asBoolean());
        assertFalse(s.get("enabled").asBoolean());
        assertEquals("07:30", s.get("times").get("breakfast").asText());
        assertNotNull(s.get("timezone").textValue());
        assertFalse(res.text().contains(TOKEN), "der Bot-Token verlässt den Server nie");

        assertEquals(400, u.api().call("PUT", "/telegram", Json.obj("enabled", true)).status(), "erst verbinden");
        assertEquals(400, u.api().call("POST", "/telegram/test").status(), "erst verbinden");
        assertEquals(400, u.api().call("PUT", "/telegram", Json.obj("times", Json.obj("lunch", "25:00"))).status());
        assertEquals(400, u.api().call("PUT", "/telegram", Json.obj("times", Json.obj("lunch", "mittags"))).status());
        // Uhrzeiten lassen sich schon vorher festlegen
        JsonNode saved = u.api().call("PUT", "/telegram", Json.obj("times", Json.obj("lunch", "13:15", "snack", null))).data();
        assertEquals("13:15", saved.get("times").get("lunch").asText());
        assertTrue(saved.get("times").get("snack").isNull());
        assertEquals("07:30", saved.get("times").get("breakfast").asText(), "nicht gesendete Felder bleiben");
        assertEquals(401, new ApiClient(base).call("GET", "/telegram").status());
    }

    @Test
    void verbindenUeberDenLinkMitEinmalCode() {
        TestUsers.TestUser u = TestUsers.create(base, "tg-link@test.de");
        JsonNode link = u.api().call("POST", "/telegram/link").data();
        String url = link.get("url").asText();
        assertTrue(url.startsWith("https://t.me/FitTrackTestBot?start="), url);
        String code = url.substring(url.indexOf("start=") + 6);
        assertTrue(code.matches("[A-Za-z0-9_-]{16}"), code);
        // In der Datenbank liegt nur der HMAC des Codes
        String stored = Database.queryOne("SELECT link_code_hash FROM telegram_settings WHERE user_id = ?", rs -> rs.getString(1), u.id());
        assertNotEquals(code, stored);
        assertTrue(u.api().call("GET", "/telegram").data().get("linkPending").asBoolean());

        // Falscher Code: Hinweis im Chat, keine Verbindung
        incoming(7001, "/start falscherCode123", "Fremd");
        assertFalse(u.api().call("POST", "/telegram/link/check").data().get("connected").asBoolean());
        assertTrue(textsTo(7001).get(0).contains("nicht mehr gültig"));

        incoming(7002, "/start " + code, "Justus <b>");
        JsonNode status = u.api().call("POST", "/telegram/link/check").data();
        assertTrue(status.get("connected").asBoolean());
        assertEquals("Justus <b>", status.get("chatName").asText());
        assertFalse(status.get("linkPending").asBoolean());
        String welcome = textsTo(7002).get(0);
        assertTrue(welcome.contains("Verbunden mit FitTrack"), welcome);
        assertTrue(welcome.contains("Justus &lt;b&gt;"), "Namen werden maskiert: " + welcome);
        // Der Chat liegt verschlüsselt in der Datenbank
        String chat = Database.queryOne("SELECT chat_enc FROM telegram_settings WHERE user_id = ?", rs -> rs.getString(1), u.id());
        assertTrue(chat.startsWith("v1."));
        assertFalse(chat.contains("7002"));

        // Der Code gilt nur einmal
        incoming(7003, "/start " + code, "Zweiter");
        TelegramService.processUpdates();
        assertTrue(textsTo(7003).get(0).contains("nicht mehr gültig"));
        assertEquals("Justus <b>", u.api().call("GET", "/telegram").data().get("chatName").asText());

        // Einschalten geht jetzt – aber nicht ohne mindestens eine Uhrzeit
        assertEquals(400, u.api().call("PUT", "/telegram", Json.obj("enabled", true,
                "times", Json.obj("breakfast", null, "lunch", null, "dinner", null, "snack", null))).status());
        assertTrue(u.api().call("PUT", "/telegram", Json.obj("enabled", true, "times", Json.obj("lunch", "12:30"))).data().get("enabled").asBoolean());
    }

    @Test
    void mahlzeitKommtZurEssenszeitGenauEinmal() throws Exception {
        TestUsers.TestUser u = TestUsers.create(base, "tg-meal@test.de");
        long chat = connect(u, "Alex");
        plan(u);
        assertEquals(200, u.api().call("PUT", "/telegram", Json.obj("enabled", true,
                "times", Json.obj("breakfast", "07:30", "lunch", "12:30", "dinner", null, "snack", null))).status());

        assertEquals(0, TelegramService.sendDue(at(0, "07:29")), "vor der Zeit nichts");
        assertEquals(1, TelegramService.sendDue(at(0, "07:30")));
        assertEquals(0, TelegramService.sendDue(at(0, "07:31")), "nicht doppelt");
        List<String> texts = textsTo(chat);
        assertEquals(1, texts.size());
        String breakfast = texts.get(0);
        assertTrue(breakfast.contains("<b>Frühstück</b>"), breakfast);
        assertTrue(breakfast.contains(" g</b>"), "Mengen");
        assertTrue(breakfast.contains("kcal</b>"), "Kalorien");
        assertTrue(breakfast.contains("Eiweiß"));
        assertTrue(breakfast.contains("Mahlzeit 1 von 4"), breakfast);
        assertFalse(breakfast.contains("Testnachricht"));
        assertEquals("HTML", SENT.get(0).get("parse_mode").asText());
        // Das erste Lebensmittel des Frühstücks aus dem Plan steht in der Nachricht
        JsonNode day = de.fittrack.repository.NutritionRepository.mealPlanFor(u.id(), Dates.todayIso()).get("days").get(0);
        assertTrue(breakfast.contains(day.get("meals").get(0).get("items").get(0).get("name").asText().replace("&", "&amp;")));

        // Mittagessen: FitTrack lief zur Essenszeit nicht und holt bis zu 30 Minuten nach – später nicht mehr
        assertEquals(1, TelegramService.sendDue(at(0, "12:55")));
        assertTrue(textsTo(chat).get(1).contains("<b>Mittagessen</b>"));
        assertEquals(0, TelegramService.sendDue(at(0, "13:05")));
        // Abendessen und Snack haben keine Uhrzeit
        assertEquals(0, TelegramService.sendDue(at(0, "19:00")));
        assertEquals(2, textsTo(chat).size());
        // Am nächsten Tag wieder
        assertEquals(1, TelegramService.sendDue(at(1, "07:45")));

        // Wer das Frühstück verpasst hat (35 Minuten), bekommt es nicht mehr
        TestUsers.TestUser late = TestUsers.create(base, "tg-late@test.de");
        long lateChat = connect(late, "Spät");
        plan(late);
        u.api().call("PUT", "/telegram", Json.obj("enabled", false));
        late.api().call("PUT", "/telegram", Json.obj("enabled", true, "times", Json.obj("breakfast", "07:30", "lunch", null, "dinner", null, "snack", null)));
        assertEquals(0, TelegramService.sendDue(at(0, "08:05")));
        assertTrue(textsTo(lateChat).isEmpty());
    }

    @Test
    void ohneEssensplanKommtEinHinweisProWoche() {
        TestUsers.TestUser u = TestUsers.create(base, "tg-noplan@test.de");
        long chat = connect(u, "Ohne Plan");
        u.api().call("PUT", "/telegram", Json.obj("enabled", true, "times", Json.obj("breakfast", "07:30", "lunch", "12:30")));
        assertEquals(1, TelegramService.sendDue(at(0, "07:30")));
        assertTrue(textsTo(chat).get(0).contains("Kein Essensplan für heute"));
        assertEquals(0, TelegramService.sendDue(at(0, "12:30")), "nicht zu jeder Mahlzeit");
        assertEquals(0, TelegramService.sendDue(at(1, "07:30")), "nicht jeden Tag");
        assertEquals(0, TelegramService.sendDue(at(6, "07:30")));
        assertEquals(1, TelegramService.sendDue(at(7, "07:30")), "nach einer Woche wieder");
        assertEquals(2, textsTo(chat).size());
    }

    @Test
    void stopPausiertUndEinBlockierterBotSchaltetAb() throws Exception {
        TestUsers.TestUser u = TestUsers.create(base, "tg-stop@test.de");
        long chat = connect(u, "Stopper");
        plan(u);
        u.api().call("PUT", "/telegram", Json.obj("enabled", true, "times", Json.obj("breakfast", "07:30")));

        incoming(chat, "/stop", "Stopper");
        TelegramService.processUpdates();
        assertTrue(textsTo(chat).get(0).contains("pausiert"));
        JsonNode paused = u.api().call("GET", "/telegram").data();
        assertFalse(paused.get("enabled").asBoolean());
        assertTrue(paused.get("connected").asBoolean(), "verbunden bleibt man");
        assertEquals(0, TelegramService.sendDue(at(0, "07:30")));

        // Wieder einschalten; Telegram lehnt ab (Bot blockiert): abschalten statt endlos wiederholen
        u.api().call("PUT", "/telegram", Json.obj("enabled", true));
        SEND_ERROR.set(403);
        assertEquals(0, TelegramService.sendDue(at(0, "07:30")));
        JsonNode blocked = u.api().call("GET", "/telegram").data();
        assertFalse(blocked.get("enabled").asBoolean());
        assertTrue(blocked.get("lastError").asText().contains("abgelehnt"));
        assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM telegram_deliveries WHERE user_id = ?", u.id()), "nichts als verschickt vermerkt");
        assertEquals(409, u.api().call("POST", "/telegram/test").status());

        // Fremde bekommen nur den Hinweis, wie man verbindet; Nachrichten aus Gruppen bleiben ohne Wirkung
        SEND_ERROR.set(0);
        SENT.clear();
        incoming(999_001, "/stop", "Fremd");
        incoming(999_002, "Hallo Bot", "Fremd");
        UPDATES.add(Json.obj("update_id", UPDATE_ID.incrementAndGet(), "message", Json.obj("text", "/stop",
                "from", Json.obj("id", chat), "chat", Json.obj("id", chat, "type", "group"))));
        TelegramService.processUpdates();
        assertTrue(textsTo(999_001).get(0).contains("verbinde zuerst"));
        assertTrue(textsTo(999_002).get(0).contains("verbinde zuerst"));
        assertTrue(textsTo(chat).isEmpty(), "Gruppen werden übergangen");
        assertFalse(u.api().call("GET", "/telegram").data().get("enabled").asBoolean());
    }

    @Test
    void testnachrichtExportUndTrennen() throws Exception {
        TestUsers.TestUser u = TestUsers.create(base, "tg-test@test.de");
        long chat = connect(u, "Tester");
        // Ohne Plan: der Hinweis, als Test gekennzeichnet
        JsonNode first = u.api().call("POST", "/telegram/test").data();
        assertTrue(first.get("sent").asBoolean());
        assertFalse(first.get("hasPlan").asBoolean());
        assertTrue(textsTo(chat).get(0).contains("Testnachricht"));
        assertTrue(textsTo(chat).get(0).contains("Kein Essensplan"));

        plan(u);
        JsonNode second = u.api().call("POST", "/telegram/test").data();
        assertTrue(second.get("hasPlan").asBoolean());
        assertNotNull(second.get("meal").textValue());
        String text = textsTo(chat).get(1);
        assertTrue(text.contains("Testnachricht") && text.contains("kcal</b>"), text);
        // Eine Testnachricht zählt nicht als verschickte Mahlzeit
        assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM telegram_deliveries WHERE user_id = ?", u.id()));

        JsonNode export = u.api().call("GET", "/profile/export").data().get("telegram");
        assertTrue(export.get("connected").asBoolean());
        assertEquals("Tester", export.get("chatName").asText());

        JsonNode gone = u.api().call("DELETE", "/telegram/link").data();
        assertFalse(gone.get("connected").asBoolean());
        assertFalse(gone.get("enabled").asBoolean());
        assertNull(gone.get("chatName").textValue());
        assertEquals(400, u.api().call("POST", "/telegram/test").status());
    }

    @Test
    void nachrichtIstStrukturiertUndMaskiertNutzertexte() {
        ObjectNode pasta = Json.obj("meal", "dinner", "title", "Pasta <al dente> & Pesto",
                "items", Json.arrOf(
                        Json.obj("name", "Vollkornnudeln", "grams", 120, "kcal", 420),
                        Json.obj("name", "Pesto \"Genovese\" <hausgemacht>", "grams", 30.4, "kcal", 155)),
                "totals", Json.obj("kcal", 1575, "protein", 21.4, "carbs", 78.6, "fat", 18));
        ObjectNode day = Json.obj("date", "2026-11-13", "meals", Json.arrOf(Json.obj("meal", "breakfast"), Json.obj("meal", "lunch"), pasta),
                "totals", Json.obj("kcal", 2185));
        String text = TelegramMessages.meal("2026-11-13", "dinner", List.of(pasta), day, false);
        assertTrue(text.startsWith("🍽 <b>Abendessen</b>  ·  Freitag, 13. November"), text);
        assertTrue(text.contains("<b>Pasta &lt;al dente&gt; &amp; Pesto</b>"), text);
        assertTrue(text.contains("▫️ <b>120 g</b>  Vollkornnudeln  <i>420 kcal</i>"), text);
        assertTrue(text.contains("&lt;hausgemacht&gt;"));
        assertTrue(text.contains("🔥 <b>1.575 kcal</b>"), "deutsches Zahlenformat: " + text);
        assertTrue(text.contains("Eiweiß <b>21 g</b>"));
        assertTrue(text.contains("●●●  Mahlzeit 3 von 3  ·  Tagesplan 2.185 kcal"), text);
        assertTrue(text.endsWith("<i>Guten Appetit!</i>"));
        // Jedes geöffnete Tag wird geschlossen (sonst lehnt Telegram die Nachricht ab)
        for (String tag : List.of("b", "i")) {
            assertEquals(text.split("<" + tag + ">", -1).length, text.split("</" + tag + ">", -1).length, tag);
        }
        assertTrue(TelegramMessages.meal("2026-11-13", "dinner", List.of(pasta), day, true).startsWith("🧪"));
    }
}
