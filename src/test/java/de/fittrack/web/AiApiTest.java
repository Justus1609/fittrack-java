package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.Json;
import de.fittrack.repository.UserRepository;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KI-Freigabe, Admin-Bereich und Demo-Coach ohne API-Key (Teil von server/tests/api.test.js). */
class AiApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    @Test
    void neueNutzerWartenAufKiFreigabeCoachGesperrt() {
        ApiClient api = new ApiClient(base);
        api.call("POST", "/auth/register", AuthApiTest.registration("neu@test.de"));
        JsonNode status = api.call("GET", "/ai/status").data();
        assertEquals("pending", status.get("status").asText());
        assertFalse(status.get("canUseAi").asBoolean());
        assertEquals("locked", status.get("mode").asText());
        assertEquals("template", status.get("generator").get("provider").asText());
        ApiClient.Response chat = api.call("POST", "/ai/chat", Json.obj("messages", Json.arrOf(Json.obj("role", "user", "content", "Wie ist mein Gewicht?"))));
        assertEquals(403, chat.status());
        assertEquals("Dein KI-Zugang wartet noch auf die Freigabe durch einen Admin.", chat.data().get("error").asText());
    }

    @Test
    void adminBereichNurFuerAdminsFreigabeSchaltetDenCoachFrei() {
        ApiClient admin = new ApiClient(base);
        ApiClient user = new ApiClient(base);
        long adminId = admin.call("POST", "/auth/register", AuthApiTest.registration("chef@test.de")).data().get("user").get("id").asLong();
        long userId = user.call("POST", "/auth/register", AuthApiTest.registration("kunde@test.de")).data().get("user").get("id").asLong();

        assertEquals(403, user.call("GET", "/admin/overview").status());
        UserRepository.setRole(adminId, "admin");

        ApiClient.Response overview = admin.call("GET", "/admin/overview");
        assertEquals(200, overview.status(), overview.text());
        JsonNode row = null;
        for (JsonNode u : overview.data().get("users")) if (u.get("id").asLong() == userId) row = u;
        assertNotNull(row);
        assertEquals("pending", row.get("aiStatus").asText());
        assertEquals("kunde@test.de", row.get("email").asText());
        assertFalse(row.has("profile")); // keine Gesundheitsdaten im Admin-Bereich
        assertFalse(overview.data().get("ai").get("configured").asBoolean());
        assertEquals("USDA FoodData Central", overview.data().get("food").get("usda").get("label").asText());

        assertEquals(403, user.call("PATCH", "/admin/users/" + userId, Json.obj("aiStatus", "approved")).status());
        assertEquals(400, admin.call("PATCH", "/admin/users/" + adminId, Json.obj("aiStatus", "approved")).status());
        assertEquals(200, admin.call("PATCH", "/admin/users/" + userId, Json.obj("aiStatus", "approved", "tokenLimit", 50000)).status());
        JsonNode status = user.call("GET", "/ai/status").data();
        assertTrue(status.get("canUseAi").asBoolean());
        assertEquals("demo", status.get("mode").asText()); // in den Tests ist kein API-Key gesetzt
        assertEquals(50000, status.get("tokens").get("limit").asInt());
    }

    @Test
    void demoCoachOhneApiKeyBeantwortetFragenAusDenEigenenDaten() {
        ApiClient api = new ApiClient(base);
        long id = api.call("POST", "/auth/register", AuthApiTest.registration("coach@test.de").put("weightKg", 71.4)).data().get("user").get("id").asLong();
        UserRepository.setAiStatus(id, "approved");
        ApiClient.Response res = api.call("POST", "/ai/chat", Json.obj("messages", Json.arrOf(
                Json.obj("role", "user", "content", "Wie hat sich mein Gewicht entwickelt?"))));
        assertEquals(200, res.status());
        assertEquals("start", res.data().get(0).get("type").asText());
        assertEquals("demo", res.data().get(0).get("mode").asText());
        assertNotNull(res.event("status"));
        StringBuilder answer = new StringBuilder();
        for (JsonNode e : res.data()) if ("delta".equals(e.path("type").asText())) answer.append(e.get("text").asText());
        assertTrue(answer.toString().contains("71,4 kg"), answer.toString());
        assertEquals("done", res.data().get(res.data().size() - 1).get("type").asText());
    }

    @Test
    void chatVerlaufWirdGeprueft() {
        ApiClient api = new ApiClient(base);
        long id = api.call("POST", "/auth/register", AuthApiTest.registration("verlauf@test.de")).data().get("user").get("id").asLong();
        UserRepository.setAiStatus(id, "approved");
        ApiClient.Response res = api.call("POST", "/ai/chat", Json.obj("messages", Json.arrOf(Json.obj("role", "assistant", "content", "Hallo"))));
        assertEquals(400, res.status());
        assertEquals("Die letzte Nachricht muss eine Frage sein.", res.data().get("error").asText());
    }
}
