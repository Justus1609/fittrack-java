package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Json;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.telegram.TelegramCoach;
import de.fittrack.service.telegram.TelegramMessages;
import de.fittrack.service.telegram.TelegramService;
import de.fittrack.testsupport.FakeAnthropicServer;
import de.fittrack.testsupport.FakeTelegramServer;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static de.fittrack.testsupport.FakeAnthropicServer.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Fragen an den KI-Coach über Telegram – gegen eine nachgebaute Claude API und eine nachgebaute Bot-API. */
class TelegramCoachTest {

    private static String base;
    private static FakeAnthropicServer claude;
    private static FakeTelegramServer bot;
    private static final AtomicLong CHAT_ID = new AtomicLong(80_000);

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
        bot.actions.clear();
    }

    /** Neues Konto, über den Link mit einem eigenen Chat verbunden. */
    private static long connected(String email, boolean approved) {
        TestUsers.TestUser u = TestUsers.create(base, email);
        if (approved) UserRepository.setAiStatus(u.id(), "approved");
        long chatId = CHAT_ID.incrementAndGet();
        String url = u.api().call("POST", "/telegram/link").data().get("url").asText();
        bot.incoming(chatId, "/start " + url.substring(url.indexOf("start=") + 6), "Alex");
        assertTrue(u.api().call("POST", "/telegram/link/check").data().get("connected").asBoolean());
        bot.sent.clear();
        return chatId;
    }

    private static void ask(long chatId, String question) throws InterruptedException {
        bot.incoming(chatId, question, "Alex");
        TelegramService.processUpdates();
        assertTrue(TelegramCoach.awaitIdle(Duration.ofSeconds(20)), "Coach antwortet nicht");
    }

    private static List<String> userTexts(JsonNode params) {
        List<String> out = new ArrayList<>();
        for (JsonNode m : params.get("messages")) {
            if (m.get("content").isTextual()) out.add(m.get("role").asText() + ":" + m.get("content").asText());
        }
        return out;
    }

    @Test
    void frageWirdVomCoachMitDenEigenenDatenBeantwortet() throws Exception {
        long chat = connected("tgc-frage@test.de", true);
        claude.reply(params -> {
            String system = params.get("system").isTextual() ? params.get("system").asText() : Json.stringify(params.get("system"));
            assertTrue(system.contains("über Telegram"), "Hinweis auf Telegram im System-Prompt");
            for (JsonNode tool : params.get("tools")) assertFalse(tool.get("name").asText().equals("propose_action"), "keine Vorschlagskarten");
            assertTrue(params.get("tools").size() > 3, "Lesende Werkzeuge bleiben");
            return text("Diese Woche hast du **3 Einheiten** geschafft.\n- Laufen: 2×\n- Kraft: 1×\nWeiter so <3");
        });
        ask(chat, "Wie war meine Trainingswoche?");
        List<String> texts = bot.textsTo(chat);
        assertEquals(1, texts.size(), texts.toString());
        String answer = texts.get(0);
        assertTrue(answer.contains("<b>3 Einheiten</b>"), answer);
        assertTrue(answer.contains("• Laufen: 2×\n• Kraft: 1×"), answer);
        assertTrue(answer.contains("Weiter so &lt;3"), "Text wird maskiert: " + answer);
        assertEquals("HTML", bot.sent.get(0).get("parse_mode").asText());
        assertFalse(bot.actions.isEmpty(), "„schreibt …“ wird angezeigt");
        assertEquals("typing", bot.actions.get(0).get("action").asText());
        assertEquals("Wie war meine Trainingswoche?", userTexts(claude.calls.get(0)).get(0).substring(5));
        // Verbrauch zählt wie im Coach der App
        long userId = Database.queryLong("SELECT user_id FROM telegram_settings ORDER BY updated_at DESC LIMIT 1");
        assertTrue(Database.queryLong("SELECT COUNT(*) FROM ai_usage WHERE user_id = ? AND kind = 'chat'", userId) >= 1);
    }

    @Test
    void folgefragenKennenDasGespraechUndNeuBeginntVonVorn() throws Exception {
        long chat = connected("tgc-verlauf@test.de", true);
        claude.reply(text("Gestern hast du 2.100 kcal gegessen."));
        claude.reply(text("Davon waren 120 g Eiweiß."));
        claude.reply(text("Hallo!"));
        ask(chat, "Wie viel habe ich gestern gegessen?");
        ask(chat, "Und wie viel Eiweiß?");
        List<String> second = userTexts(claude.calls.get(1));
        assertEquals(List.of("user:Wie viel habe ich gestern gegessen?", "assistant:Gestern hast du 2.100 kcal gegessen.", "user:Und wie viel Eiweiß?"), second);

        bot.incoming(chat, "/neu", "Alex");
        TelegramService.processUpdates();
        assertTrue(bot.textsTo(chat).get(2).contains("Neues Gespräch"));
        ask(chat, "Hi");
        assertEquals(List.of("user:Hi"), userTexts(claude.calls.get(2)));
    }

    @Test
    void ohneFreigabeKeineKiUndFehlerWerdenVerstaendlichGemeldet() throws Exception {
        long pending = connected("tgc-ohne@test.de", false);
        ask(pending, "Wie geht es meinem Training?");
        assertTrue(bot.textsTo(pending).get(0).contains("wartet noch auf die Freigabe"), bot.textsTo(pending).toString());
        assertTrue(claude.calls.isEmpty(), "keine Anfrage an Claude");

        long chat = connected("tgc-fehler@test.de", true);
        claude.reply(FakeAnthropicServer.error(500, "kaputt"));
        claude.reply(FakeAnthropicServer.error(500, "kaputt"));
        claude.reply(FakeAnthropicServer.error(500, "kaputt"));
        ask(chat, "Frage");
        assertTrue(bot.textsTo(chat).get(0).startsWith("⚠️"), bot.textsTo(chat).toString());
    }

    @Test
    void befehleUndFremdeChats() throws Exception {
        long chat = connected("tgc-befehle@test.de", true);
        bot.incoming(chat, "/hilfe", "Alex");
        bot.incoming(chat, "/unbekannt", "Alex");
        bot.incoming(777_001, "Wie war mein Training?", "Fremd");
        TelegramService.processUpdates();
        assertTrue(bot.textsTo(chat).get(0).contains("Schreib mir einfach deine Frage"));
        assertTrue(bot.textsTo(chat).get(1).contains("/neu"), "unbekannter Befehl → Hilfe");
        assertTrue(bot.textsTo(777_001).get(0).contains("verbinde zuerst"));
        assertTrue(TelegramCoach.awaitIdle(Duration.ofSeconds(5)));
        assertTrue(claude.calls.isEmpty(), "Fremde erreichen die KI nicht");
    }

    @Test
    void antwortformatFuerTelegram() {
        assertEquals("<b>80 kg</b> &amp; mehr", TelegramMessages.coachAnswer("**80 kg** & mehr"));
        assertEquals("• eins\n• zwei", TelegramMessages.coachAnswer("- eins\n* zwei"));
        String longText = "x".repeat(5000);
        assertTrue(TelegramMessages.coachAnswer(longText).length() < 4096);
        assertTrue(TelegramMessages.coachAnswer("  ").contains("keine Antwort"));
    }
}
