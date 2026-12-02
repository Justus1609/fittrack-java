package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.PlanRepository;
import de.fittrack.service.telegram.TelegramService;
import de.fittrack.testsupport.FakeTelegramServer;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Einladungen zu gemeinsamen Trainings per Telegram: Nachricht mit Knöpfen, Zusage per Tipp, Rückmeldung. */
class ConnectTelegramTest {

    private static String base;
    private static FakeTelegramServer bot;
    private static final AtomicLong CHAT_ID = new AtomicLong(97_000);

    @BeforeAll
    static void start() throws Exception {
        bot = new FakeTelegramServer();
        base = TestServer.start(Map.of("TELEGRAM_BOT_TOKEN", FakeTelegramServer.TOKEN, "TELEGRAM_BASE_URL", bot.url(), "TELEGRAM_INTERVAL_SECONDS", "0"));
    }

    @AfterAll
    static void stop() {
        bot.stop();
    }

    private static long link(TestUsers.TestUser u) {
        long chatId = CHAT_ID.incrementAndGet();
        String url = u.api().call("POST", "/telegram/link").data().get("url").asText();
        bot.incoming(chatId, "/start " + url.substring(url.indexOf("start=") + 6), "Alex");
        assertTrue(u.api().call("POST", "/telegram/link/check").data().get("connected").asBoolean());
        return chatId;
    }

    @Test
    void einladungPerTelegramZusagen() {
        TestUsers.TestUser a = TestUsers.create(base, "ctg-a@test.de");
        TestUsers.TestUser b = TestUsers.create(base, "ctg-b@test.de");
        long chatA = link(a);
        long chatB = link(b);
        bot.sent.clear();
        String code = a.api().call("POST", "/connect/invite").data().get("code").asText();
        b.api().call("POST", "/connect/invite/" + code + "/accept", Json.obj());
        assertTrue(bot.textsTo(chatA).get(0).contains("hat deine Einladung angenommen"));

        long friendship = a.api().call("GET", "/connect").data().get("friends").get(0).get("id").asLong();
        String date = Dates.addDays(Dates.todayIso(), 2);
        long id = a.api().call("POST", "/connect/joint", Json.obj("friendshipId", friendship, "date", date, "time", "10:00", "sport", "bike",
                "durationMin", 90, "intensity", "mittel", "title", "Ausfahrt <Rhein>")).data().get("joint").get("id").asLong();
        JsonNode invite = null;
        for (JsonNode m : bot.sent) if (m.get("chat_id").asLong() == chatB) invite = m;
        assertTrue(invite.get("text").asText().contains("lädt dich zum Training ein"));
        assertTrue(invite.get("text").asText().contains("Ausfahrt &lt;Rhein&gt;"), "maskiert");
        String accept = invite.get("reply_markup").get("inline_keyboard").get(0).get(0).get("callback_data").asText();
        assertEquals("jt:a:" + id, accept);

        bot.tap(chatB, 7, accept);
        TelegramService.processUpdates();
        assertEquals(1, PlanRepository.sessionsInRange(b.id(), date, date).size());
        assertEquals(1, PlanRepository.sessionsInRange(a.id(), date, date).size());
        assertTrue(bot.edits.get(bot.edits.size() - 1).get("text").asText().contains("Zugesagt"));
        assertTrue(bot.textsTo(chatA).get(bot.textsTo(chatA).size() - 1).contains("hat zugesagt"));

        // Zweiter Tipp: schon beantwortet
        bot.tap(chatB, 7, accept);
        TelegramService.processUpdates();
        assertTrue(bot.callbackAnswers.get(bot.callbackAnswers.size() - 1).get("text").asText().contains("schon geantwortet"));
    }
}
