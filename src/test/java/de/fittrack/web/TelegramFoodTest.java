package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.Json;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.telegram.TelegramCoach;
import de.fittrack.service.telegram.TelegramService;
import de.fittrack.testsupport.FakeAnthropicServer;
import de.fittrack.testsupport.FakeTelegramServer;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static de.fittrack.testsupport.FakeAnthropicServer.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Essen per Telegram: Text oder Foto → Haiku erkennt → Tagebuch, Antwort mit offenen kcal und Knöpfen. */
class TelegramFoodTest {

    private static String base;
    private static FakeAnthropicServer claude;
    private static FakeTelegramServer bot;
    private static final AtomicLong CHAT_ID = new AtomicLong(95_000);

    @BeforeAll
    static void start() throws Exception {
        claude = new FakeAnthropicServer();
        bot = new FakeTelegramServer();
        base = TestServer.start(Map.of(
                "ANTHROPIC_API_KEY", "test-key-nicht-echt", "ANTHROPIC_BASE_URL", claude.url(),
                "TELEGRAM_BOT_TOKEN", FakeTelegramServer.TOKEN, "TELEGRAM_BASE_URL", bot.url(), "TELEGRAM_INTERVAL_SECONDS", "0"));
    }

    @AfterAll
    static void stop() {
        claude.stop();
        bot.stop();
    }

    @BeforeEach
    void reset() {
        claude.reset();
        bot.sent.clear();
        bot.edits.clear();
        bot.callbackAnswers.clear();
    }

    private record Account(TestUsers.TestUser user, long chatId) {
    }

    private static Account connected(String email, boolean ai) {
        TestUsers.TestUser u = TestUsers.create(base, email);
        if (ai) UserRepository.setAiStatus(u.id(), "approved");
        long chatId = CHAT_ID.incrementAndGet();
        String url = u.api().call("POST", "/telegram/link").data().get("url").asText();
        bot.incoming(chatId, "/start " + url.substring(url.indexOf("start=") + 6), "Alex");
        assertTrue(u.api().call("POST", "/telegram/link/check").data().get("connected").asBoolean());
        bot.sent.clear();
        return new Account(u, chatId);
    }

    private static void process() throws InterruptedException {
        TelegramService.processUpdates();
        assertTrue(TelegramCoach.awaitIdle(Duration.ofSeconds(20)), "Verarbeitung hängt");
    }

    private static List<JsonNode> entries(Account a) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode m : a.user().api().call("GET", "/nutrition/day").data().get("meals")) for (JsonNode it : m.get("items")) {
            ((com.fasterxml.jackson.databind.node.ObjectNode) it).put("mealKey", m.get("key").asText());
            out.add(it);
        }
        return out;
    }

    private static String button(JsonNode message, String prefix) {
        for (JsonNode row : message.path("reply_markup").path("inline_keyboard")) for (JsonNode b : row) {
            if (b.get("text").asText().startsWith(prefix)) return b.get("callback_data").asText();
        }
        throw new AssertionError("Kein Knopf „" + prefix + "“ in " + message);
    }

    private static String food(String intent, String meal, String dish, Object... items) {
        return Json.stringify(Json.obj("intent", intent, "meal", meal, "dish", dish, "items", Json.arrOf(items), "unmatched", Json.arrOf("Senf")));
    }

    private static byte[] jpeg(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    @Test
    void textWirdMitHaikuEingetragenUndLaesstSichAendern() throws Exception {
        Account a = connected("tgf-text@test.de", true);
        claude.reply(params -> {
            assertEquals("claude-haiku-5-5", params.get("model").asText(), "Essen läuft über Haiku");
            assertEquals("low", params.path("output_config").path("effort").asText());
            return text(food("food", "lunch", "Brötchen mit Tomaten",
                    Json.obj("text", "2 Brötchen", "foodId", "mock:broetchen", "grams", 120),
                    Json.obj("text", "Tomaten", "foodId", "mock:tomaten", "grams", 80)));
        });
        bot.incoming(a.chatId(), "2 Brötchen mit Tomaten und Senf", "Alex");
        process();
        assertEquals(1, bot.sent.size(), bot.sent.toString());
        JsonNode reply = bot.sent.get(0);
        String html = reply.get("text").asText();
        assertTrue(html.contains("Eingetragen</b> · Mittagessen"), html);
        assertTrue(html.contains("Brötchen mit Tomaten"));
        assertTrue(html.contains("Nicht erkannt: Senf"));
        assertTrue(html.contains("Heute noch offen: <b>"), html);
        List<JsonNode> logged = entries(a);
        assertEquals(2, logged.size());
        assertEquals("telegram", logged.get(0).get("source").asText());
        assertEquals("lunch", logged.get(0).get("mealKey").asText());

        // Andere Mahlzeit
        bot.tap(a.chatId(), 1, button(reply, "Abend"));
        process();
        assertTrue(bot.edits.get(0).get("text").asText().contains("Abendessen"));
        assertEquals("dinner", entries(a).get(0).get("mealKey").asText());

        // Als Favorit merken: zwei Zutaten → Lieblingsgericht
        bot.tap(a.chatId(), 1, button(reply, "⭐"));
        process();
        JsonNode favs = a.user().api().call("GET", "/nutrition/favorites").data();
        assertEquals(1, favs.get("meals").size());
        assertEquals("Brötchen mit Tomaten", favs.get("meals").get(0).get("title").asText());
        assertEquals("dinner", favs.get("meals").get(0).get("meal").asText());
        assertTrue(bot.edits.get(bot.edits.size() - 1).toString().contains("Gemerkt"));

        // Rückgängig
        bot.tap(a.chatId(), 1, button(reply, "↩️"));
        process();
        assertTrue(entries(a).isEmpty());
        assertTrue(bot.edits.get(bot.edits.size() - 1).get("text").asText().contains("Rückgängig gemacht"));
        assertFalse(bot.edits.get(bot.edits.size() - 1).has("reply_markup"), "keine Knöpfe mehr");
    }

    @Test
    void fragenGehenAnDenCoach() throws Exception {
        Account a = connected("tgf-frage@test.de", true);
        // Offensichtliche Frage: ohne Haiku direkt zum Coach
        claude.reply(params -> {
            assertFalse(params.get("model").asText().contains("haiku"));
            return text("Deine Woche war gut.");
        });
        bot.incoming(a.chatId(), "Wie war meine Trainingswoche?", "Alex");
        process();
        assertEquals(1, claude.calls.size());
        assertTrue(bot.textsTo(a.chatId()).get(0).contains("Deine Woche war gut."));

        // Sieht nach Essen aus, Haiku sagt „other“ → Coach
        claude.reset();
        bot.sent.clear();
        claude.reply(text(food("other", "unknown", "")));
        claude.reply(text("Stress kostet Erholung – heute lieber locker."));
        bot.incoming(a.chatId(), "Ich hatte heute viel Stress", "Alex");
        process();
        assertEquals(2, claude.calls.size());
        assertTrue(bot.textsTo(a.chatId()).get(0).contains("Stress kostet Erholung"), bot.textsTo(a.chatId()).toString());
        assertTrue(entries(a).isEmpty());

        // /essen erzwingt das Eintragen
        claude.reset();
        bot.sent.clear();
        claude.reply(text(food("other", "unknown", "Haferflocken", Json.obj("text", "Haferflocken", "foodId", "mock:haferflocken", "grams", 60))));
        bot.incoming(a.chatId(), "/essen Haferflocken", "Alex");
        process();
        assertEquals(1, entries(a).size());
        // /essen ohne Text: Hilfe
        bot.incoming(a.chatId(), "/essen", "Alex");
        process();
        assertTrue(bot.textsTo(a.chatId()).get(bot.textsTo(a.chatId()).size() - 1).contains("Essen eintragen"));
    }

    @Test
    void fotoWirdErkanntUndEingetragen() throws Exception {
        Account a = connected("tgf-foto@test.de", true);
        claude.reply(params -> {
            assertEquals("claude-haiku-5-5", params.get("model").asText());
            JsonNode content = params.get("messages").get(0).get("content");
            assertEquals("image", content.get(0).get("type").asText(), "Bild vor dem Text");
            assertTrue(content.get(1).get("text").asText().contains("halbe Portion"), "Bildunterschrift als Hinweis");
            return text(Json.stringify(Json.obj("isFood", true, "dish", "Reis mit Brokkoli", "confidence", "mittel",
                    "items", Json.arrOf(Json.obj("text", "Reis", "foodId", "mock:reis", "grams", 180), Json.obj("text", "Brokkoli", "foodId", "mock:brokkoli", "grams", 120)),
                    "unmatched", Json.arr())));
        });
        bot.photo(a.chatId(), "foto1", jpeg(800, 600), 800, 600, "halbe Portion zum Abendessen");
        process();
        String html = bot.textsTo(a.chatId()).get(0);
        assertTrue(html.contains("Eingetragen</b> · Abendessen"), html);
        assertTrue(html.contains("Reis mit Brokkoli"));
        assertEquals(2, entries(a).size());

        // Kein Essen auf dem Foto
        bot.sent.clear();
        claude.reply(text(Json.stringify(Json.obj("isFood", false, "dish", "", "confidence", "niedrig", "items", Json.arr(), "unmatched", Json.arr()))));
        bot.photo(a.chatId(), "foto2", jpeg(800, 600), 800, 600, null);
        process();
        assertTrue(bot.textsTo(a.chatId()).get(0).contains("kein Essen"), bot.textsTo(a.chatId()).toString());
        assertEquals(2, entries(a).size());
    }

    @Test
    void ohneKiFreigabeStichwortAbgleichUndKeineFotos() throws Exception {
        Account a = connected("tgf-ohneki@test.de", false);
        bot.incoming(a.chatId(), "200 g Haferflocken", "Alex");
        process();
        assertEquals(1, entries(a).size(), bot.textsTo(a.chatId()).toString());
        assertTrue(bot.textsTo(a.chatId()).get(0).contains("Eingetragen"));
        bot.photo(a.chatId(), "foto3", jpeg(800, 600), 800, 600, null);
        process();
        assertTrue(bot.textsTo(a.chatId()).get(1).startsWith("🔒"), bot.textsTo(a.chatId()).toString());
        assertTrue(claude.calls.isEmpty(), "keine Anfrage an Claude");
    }
}
