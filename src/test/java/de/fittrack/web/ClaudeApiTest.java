package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.ai.TrainingGenerator;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.FakeAnthropicServer;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static de.fittrack.testsupport.FakeAnthropicServer.blocks;
import static de.fittrack.testsupport.FakeAnthropicServer.text;
import static de.fittrack.testsupport.FakeAnthropicServer.textBlock;
import static de.fittrack.testsupport.FakeAnthropicServer.toolUse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Port von server/tests/claude.test.js: Claude-Anbindung mit nachgebauter API (keine echten Anfragen, keine Kosten). */
class ClaudeApiTest {

    private static FakeAnthropicServer fake;
    private static String base;
    private static int counter;

    @BeforeAll
    static void start() throws Exception {
        fake = new FakeAnthropicServer();
        base = TestServer.start(Map.of("ANTHROPIC_API_KEY", "test-key-nicht-echt", "ANTHROPIC_BASE_URL", fake.url()));
    }

    @BeforeEach
    void reset() {
        fake.reset();
    }

    private record TestUser(ApiClient api, long id) {
    }

    private static TestUser newUser(boolean approved) {
        ApiClient api = new ApiClient(base);
        counter++;
        ApiClient.Response reg = api.call("POST", "/auth/register", Json.obj("name", "KI Test", "email", "ki" + counter + "@test.de",
                "password", "sicher12345", "birthDate", "1992-02-02", "sex", "male", "heightCm", 180, "weightKg", 71.4,
                "activityLevel", "light", "nutritionGoal", "maintain", "consent", true));
        long id = reg.data().get("user").get("id").asLong();
        if (approved) UserRepository.setAiStatus(id, "approved");
        return new TestUser(api, id);
    }

    private static ObjectNode planInput() {
        return Json.obj("goal", "10k", "level", "intermediate", "startDate", Dates.todayIso(), "days", Json.arrOf(1, 3, 5, 6), "weeks", 8);
    }

    private static String validPlanJson() {
        return Json.stringify(TrainingGenerator.generateTrainingPlan("10k", "intermediate", TrainingGenerator.planStartMonday(Dates.todayIso()),
                null, 8, List.of(1, 3, 5, 6)));
    }

    private static List<JsonNode> events(ApiClient.Response res, String type) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode e : res.data()) if (type.equals(e.path("type").asText())) out.add(e);
        return out;
    }

    @Test
    void claudePlanMitEffortMediumUndJsonSchemaTokensWerdenVerbucht() {
        TestUser u = newUser(true);
        fake.reply(text(validPlanJson()));
        ApiClient.Response res = u.api().call("POST", "/training/plans/generate", planInput());
        JsonNode result = res.event("result");
        assertNotNull(result, res.text());
        assertEquals("claude", result.get("plan").get("provider").asText());
        assertEquals(1, fake.calls.size());
        JsonNode params = fake.calls.get(0);
        assertEquals("claude-sonnet-5", params.get("model").asText());
        assertEquals("medium", params.get("output_config").get("effort").asText());
        assertEquals("json_schema", params.get("output_config").get("format").get("type").asText());
        assertFalse(params.has("temperature"));
        assertTrue(params.get("stream").asBoolean());
        assertTrue(params.get("max_tokens").asLong() <= 300000);
        assertTrue(events(res, "progress").stream().anyMatch(e -> e.get("message").asText().contains("Woche")));
        assertEquals(3000, Database.queryLong("SELECT SUM(input_tokens + output_tokens) FROM ai_usage WHERE user_id = ?", u.id()));
    }

    @Test
    void ungueltigerKiPlanWirdEinmalMitDenPruefmeldungenKorrigiert() {
        TestUser u = newUser(true);
        ObjectNode broken = (ObjectNode) Json.parse(validPlanJson());
        ObjectNode firstWeek = (ObjectNode) broken.get("weeks").get(0);
        JsonNode template = firstWeek.get("sessions").get(0);
        ArrayNode allDays = Json.arr();
        for (int day = 0; day <= 6; day++) allDays.add(((ObjectNode) template.deepCopy()).put("day", day));
        firstWeek.set("sessions", allDays); // Woche 1: Training an allen 7 Tagen
        fake.reply(text(Json.stringify(broken)));
        fake.reply(text(validPlanJson()));
        ApiClient.Response res = u.api().call("POST", "/training/plans/generate", planInput());
        assertEquals("claude", res.event("result").get("plan").get("provider").asText());
        assertEquals(2, fake.calls.size());
        String correction = fake.calls.get(1).get("messages").get(0).get("content").asText();
        assertTrue(correction.contains("nicht bestanden"), correction);
        assertTrue(correction.contains("Ruhetag") || correction.contains("freien Tag"), correction);
    }

    @Test
    void fehlerDerKiApiVorlagenGeneratorSpringtSichtbarEin() {
        TestUser u = newUser(true);
        fake.reply(FakeAnthropicServer.error(400, "Testfehler"));
        ApiClient.Response res = u.api().call("POST", "/training/plans/generate", planInput());
        JsonNode plan = res.event("result").get("plan");
        assertEquals("template", plan.get("provider").asText());
        assertTrue(plan.get("fallbackReason").asText().startsWith("Die KI-API hat die Anfrage abgelehnt"), plan.get("fallbackReason").asText());
        assertTrue(events(res, "progress").stream().anyMatch(e -> e.get("message").asText().contains("springt ein")));
    }

    @Test
    void ohneFreigabeWirdClaudeNieAufgerufen() {
        TestUser u = newUser(false);
        fake.reply(text(validPlanJson()));
        ApiClient.Response res = u.api().call("POST", "/training/plans/generate", planInput());
        assertEquals("template", res.event("result").get("plan").get("provider").asText());
        assertEquals(0, fake.calls.size());
    }

    @Test
    void tokenlimitZuKleinesBudgetPlanOhneKiCoachGesperrt() {
        TestUser u = newUser(true);
        UserRepository.setTokenLimit(u.id(), 2000L);
        fake.reply(text(validPlanJson()));
        ApiClient.Response plan = u.api().call("POST", "/training/plans/generate", planInput());
        JsonNode result = plan.event("result").get("plan");
        assertEquals("template", result.get("provider").asText());
        assertTrue(result.get("fallbackReason").asText().contains("Tokenlimit"));
        assertEquals(0, fake.calls.size());
        ApiClient.Response chat = u.api().call("POST", "/ai/chat", Json.obj("messages", Json.arrOf(Json.obj("role", "user", "content", "Wie geht es mir?"))));
        assertEquals(429, chat.status());
    }

    @Test
    void kiCoachToolSchleifeLiestDieEigenenDatenUndStreamtDieAntwort() {
        TestUser u = newUser(true);
        fake.reply(blocks("tool_use",
                textBlock("Ich sehe mir dein Gewicht an."),
                toolUse("toolu_1", "get_body_metrics", Json.obj("metric", "weight", "days", 30))));
        fake.reply(params -> {
            JsonNode toolResult = FakeAnthropicServer.lastMessage(params).get("content").get(0);
            assertEquals("tool_result", toolResult.get("type").asText());
            assertEquals("toolu_1", toolResult.get("tool_use_id").asText());
            assertTrue(toolResult.get("content").toString().contains("71.4"), toolResult.toString());
            // Der Verlauf enthält die vollständige Antwort der ersten Runde (Text + Tool-Aufruf)
            JsonNode assistant = params.get("messages").get(1);
            assertEquals("assistant", assistant.get("role").asText());
            return text("Dein Gewicht liegt bei **71,4 kg**.");
        });
        ApiClient.Response res = u.api().call("POST", "/ai/chat", Json.obj("today", Dates.todayIso(),
                "messages", Json.arrOf(Json.obj("role", "user", "content", "Wie viel wiege ich?"))));
        assertEquals(200, res.status());
        assertEquals("claude", res.data().get(0).get("mode").asText());
        assertTrue(events(res, "status").stream().anyMatch(e -> e.get("text").asText().contains("Körperdaten")));
        StringBuilder answer = new StringBuilder();
        for (JsonNode e : events(res, "delta")) answer.append(e.get("text").asText());
        assertEquals("Ich sehe mir dein Gewicht an.\n\nDein Gewicht liegt bei **71,4 kg**.", answer.toString(), res.text());
        JsonNode done = res.data().get(res.data().size() - 1);
        assertEquals("done", done.get("type").asText());
        assertEquals(6000, done.get("tokens").get("used").asInt()); // zwei Runden à 3.000 Tokens
        // Grenzen des Coaches stehen im System-Prompt; die Tools lesen nur – Änderungen gibt es nur als Vorschlag
        JsonNode first = fake.calls.get(0);
        assertTrue(first.get("system").asText().contains("nur bei Fragen zu diesen Daten"));
        for (JsonNode t : first.get("tools")) {
            String name = t.get("name").asText();
            assertTrue(name.startsWith("get_") || name.equals("propose_action"), name);
        }
        assertEquals("medium", first.get("output_config").get("effort").asText());
        assertEquals("ephemeral", first.get("cache_control").get("type").asText());
    }

    @Test
    void kiEssensplanNurErlaubteLebensmittelImSchemaServerRechnetUndSkaliert() {
        TestUser u = newUser(true);
        String start = Dates.todayIso();
        fake.reply(params -> {
            JsonNode foodIds = params.get("output_config").get("format").get("schema").get("properties").get("days").get("items")
                    .get("properties").get("meals").get("items").get("properties").get("items").get("items").get("properties").get("foodId").get("enum");
            List<String> ids = new ArrayList<>();
            foodIds.forEach(f -> ids.add(f.asText()));
            assertTrue(ids.contains("mock:tofu"));
            assertFalse(ids.contains("mock:haehnchenbrust"), "nicht vegan");
            assertFalse(ids.contains("mock:mandeln"), "Nüsse ausgeschlossen");
            ArrayNode days = Json.arr();
            for (int i = 0; i < 7; i++) {
                days.add(Json.obj("date", Dates.addDays(start, i), "meals", Json.arrOf(
                        Json.obj("meal", "breakfast", "title", "Haferbrei mit Banane", "items", Json.arrOf(
                                item("mock:haferflocken", 80), item("mock:banane", 120), item("mock:sojadrink", 250))),
                        Json.obj("meal", "lunch", "title", "Linsen mit Reis", "items", Json.arrOf(
                                item("mock:linsen", 200), item("mock:reis", 200), item("mock:brokkoli", 150), item("mock:olivenoel", 10))),
                        Json.obj("meal", "dinner", "title", "Tofu mit Kartoffeln", "items", Json.arrOf(
                                item("mock:tofu", 200), item("mock:kartoffeln", 300), item("mock:spinat", 100), item("mock:rapsoel", 10))))));
            }
            return text(Json.stringify(Json.obj("title", "Veganer Wochenplan", "notes", "Viel Hülsenfrüchte.", "days", days)));
        });
        ApiClient.Response res = u.api().call("POST", "/nutrition/meal-plans/generate",
                Json.obj("startDate", start, "diet", "vegan", "mealsPerDay", 3, "exclude", Json.arrOf("nuts")));
        JsonNode result = res.event("result");
        assertNotNull(result, res.text());
        JsonNode plan = result.get("plan");
        assertEquals("claude", plan.get("provider").asText());
        for (int i = 0; i < plan.get("days").size(); i++) {
            double kcal = plan.get("days").get(i).get("totals").get("kcal").asDouble();
            double target = plan.get("targets").get(i).get("kcal").asDouble();
            assertTrue(Math.abs(kcal / target - 1) <= 0.1, kcal + " statt " + target);
        }
    }

    private static ObjectNode item(String foodId, int grams) {
        return Json.obj("foodId", foodId, "grams", grams);
    }
}
