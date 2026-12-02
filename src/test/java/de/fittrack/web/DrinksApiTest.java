package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.service.ai.ChatTools;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Trinken und Koffein: Tagesziel nach Gewicht und Training, Koffein-Hinweis am Abend, Grenze von 400 mg. */
class DrinksApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    private static JsonNode add(TestUsers.TestUser u, Object... fields) {
        ApiClient.Response res = u.api().call("POST", "/nutrition/drinks", Json.obj(fields));
        assertEquals(201, res.status(), res.text());
        return res.data();
    }

    private static boolean hasHint(JsonNode day, String level) {
        for (JsonNode h : day.get("hints")) if (level.equals(h.get("level").asText())) return true;
        return false;
    }

    @Test
    void zielMengenUndKoffein() {
        TestUsers.TestUser u = TestUsers.create(base, "trinken@test.de");
        String today = Dates.todayIso();
        JsonNode empty = u.api().call("GET", "/nutrition/drinks?date=" + today).data();
        // 64 kg × 30 ml = 1.920 ml, auf 50 ml gerundet
        assertEquals(1900, empty.get("goalMl").asLong());
        assertEquals(0, empty.get("totalMl").asLong());
        assertEquals(8, empty.get("kinds").size());
        assertEquals(400, empty.get("caffeineLimitMg").asInt());

        JsonNode water = add(u, "date", today, "kind", "water");
        assertEquals(250, water.get("totalMl").asLong(), "übliche Portion");
        assertTrue(water.get("entries").get(0).get("time").asText().matches("\\d\\d:\\d\\d"), "heute ohne Uhrzeit: jetzt");
        add(u, "date", today, "kind", "water", "ml", 500, "time", "10:00");
        JsonNode coffee = add(u, "date", today, "kind", "coffee", "time", "08:00");
        assertEquals(90, coffee.get("caffeineMg").asInt(), "Kaffee 200 ml ≈ 90 mg");
        assertEquals(950, coffee.get("totalMl").asLong(), "Kaffee zählt zur Flüssigkeit");
        assertFalse(hasHint(coffee, "warning"), "Kaffee am Morgen: kein Hinweis");

        // Kaffee am Abend: Hinweis mit Restmenge zur Schlafenszeit (Halbwertszeit 5 h)
        JsonNode evening = add(u, "date", today, "kind", "coffee", "time", "18:00");
        assertTrue(hasHint(evening, "warning"), evening.toString());
        // 90 × 0,5^(15/5) + 90 × 0,5^(5/5) = 11,25 + 45
        assertEquals(56, evening.get("caffeineAtBedtimeMg").asLong());
        assertEquals("23:00", evening.get("bedtime").asText());
        JsonNode entries = evening.get("entries");
        for (int i = 1; i < entries.size(); i++) {
            assertTrue(entries.get(i - 1).get("time").asText().compareTo(entries.get(i).get("time").asText()) <= 0, "nach Uhrzeit sortiert");
        }
        assertTrue(entries.toString().contains("\"label\":\"Kaffee\""));

        // Eigene Menge: Koffein wird mitskaliert, Angabe überschreibt
        JsonNode espresso = add(u, "date", today, "kind", "espresso", "ml", 80, "time", "09:00");
        assertEquals(180 + 160, espresso.get("caffeineMg").asInt());
        JsonNode own = add(u, "date", today, "kind", "other", "ml", 330, "caffeineMg", 0, "time", "12:00");
        JsonNode ownEntry = null;
        for (JsonNode e : own.get("entries")) if (e.get("ml").asInt() == 330) ownEntry = e;
        assertEquals(0, ownEntry.get("caffeineMg").asInt(), "eigene Angabe 0 mg gilt (unabhängig von der Uhrzeit des Testlaufs)");

        JsonNode tooMuch = add(u, "date", today, "kind", "energy", "ml", 500, "time", "11:00");
        assertEquals(500, tooMuch.get("caffeineMg").asInt());
        assertTrue(hasHint(tooMuch, "critical"), "über 400 mg");
        assertTrue(tooMuch.get("percent").asInt() >= 100);
        assertTrue(hasHint(tooMuch, "good"), "Tagesziel erreicht");

        // Dashboard, Coach und Export sehen die Getränke
        JsonNode dash = u.api().call("GET", "/dashboard?date=" + today).data().get("drinks");
        assertEquals(tooMuch.get("totalMl").asLong(), dash.get("totalMl").asLong());
        assertFalse(dash.has("entries"), "Widget ohne Einzeleinträge");
        JsonNode coach = ChatTools.executeChatTool(u.id(), "get_nutrition_day", Json.obj(), today).get("drinks");
        assertEquals(500, coach.get("caffeineMg").asInt());
        assertTrue(coach.get("entries").toString().contains("08:00 Kaffee 200 ml (90 mg Koffein)"), coach.toString());
        JsonNode export = u.api().call("GET", "/profile/export").data();
        assertEquals(tooMuch.get("entries").size(), export.get("drinks").size());
    }

    @Test
    void trainingErhoehtDasZiel() {
        TestUsers.TestUser u = TestUsers.create(base, "trinken-training@test.de");
        String today = Dates.todayIso();
        assertEquals(201, u.api().call("POST", "/training/workouts", Json.obj("date", today, "sport", "run", "durationMin", 90)).status());
        JsonNode day = u.api().call("GET", "/nutrition/drinks?date=" + today).data();
        assertEquals(750, day.get("goal").get("trainingMl").asLong(), "0,5 l je Trainingsstunde");
        assertEquals(1900 + 750, day.get("goalMl").asLong());
    }

    @Test
    void loeschenUndPruefungen() {
        TestUsers.TestUser u = TestUsers.create(base, "trinken-loeschen@test.de");
        TestUsers.TestUser other = TestUsers.create(base, "trinken-fremd@test.de");
        String today = Dates.todayIso();
        long id = add(u, "date", today, "kind", "tea", "time", "07:15").get("addedId").asLong();
        assertEquals(404, other.api().call("DELETE", "/nutrition/drinks/" + id).status(), "fremde Einträge bleiben");
        assertEquals(0, other.api().call("GET", "/nutrition/drinks?date=" + today).data().get("entries").size());
        assertEquals(200, u.api().call("DELETE", "/nutrition/drinks/" + id).status());
        assertEquals(0, u.api().call("GET", "/nutrition/drinks?date=" + today).data().get("totalMl").asLong());

        assertEquals(400, u.api().call("POST", "/nutrition/drinks", Json.obj("date", today, "kind", "bier")).status());
        assertEquals(400, u.api().call("POST", "/nutrition/drinks", Json.obj("date", today, "kind", "water", "ml", 5)).status());
        assertEquals(400, u.api().call("POST", "/nutrition/drinks", Json.obj("date", today, "kind", "water", "time", "25:00")).status());
        assertEquals(400, u.api().call("POST", "/nutrition/drinks", Json.obj("date", Dates.addDays(today, 1), "kind", "water")).status());
        assertEquals(400, u.api().call("POST", "/nutrition/drinks", Json.obj("date", Dates.addDays(today, -61), "kind", "water")).status());
        // Rückwirkend ohne Uhrzeit: zählt zur Menge, nicht zum Koffein am Abend
        JsonNode past = add(u, "date", Dates.addDays(today, -1), "kind", "coffee");
        assertTrue(past.get("entries").get(0).get("time").isNull());
        assertEquals(0, past.get("caffeineAtBedtimeMg").asLong());
        assertEquals(401, new ApiClient(base).call("GET", "/nutrition/drinks?date=" + today).status());
    }
}
