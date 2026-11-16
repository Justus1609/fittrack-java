package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Port von server/tests/api.test.js (ohne die KI-Tests, die in AiApiTest stehen) plus Filter-Tests. */
class ApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    private static ApiClient registered(String email) {
        ApiClient api = new ApiClient(base);
        ApiClient.Response res = api.call("POST", "/auth/register", AuthApiTest.registration(email));
        assertEquals(201, res.status(), res.text());
        return api;
    }

    @Test
    void ohneAnmeldungGibtEsKeineDaten() {
        ApiClient api = new ApiClient(base);
        assertEquals(401, api.call("GET", "/dashboard").status());
        assertEquals(401, api.call("GET", "/training/plans").status());
        assertEquals(401, api.call("GET", "/gibt-es-nicht").status());
    }

    @Test
    void nutzerSehenNurIhreEigenenDaten() {
        ApiClient alice = registered("alice@test.de");
        ApiClient bob = registered("bob@test.de");

        ApiClient.Response generated = alice.call("POST", "/training/plans/generate",
                Json.obj("goal", "10k", "level", "beginner", "startDate", Dates.todayIso(), "days", Json.arrOf(1, 3, 6)));
        assertEquals(200, generated.status());
        JsonNode result = generated.event("result");
        assertNotNull(result, generated.text());
        assertEquals("template", result.get("plan").get("provider").asText()); // ohne Freigabe: Vorlagen-Generator, keine KI
        assertNotNull(generated.event("progress"));
        long planId = result.get("plan").get("id").asLong();
        long sessionId = result.get("plan").get("sessions").get(0).get("id").asLong();

        assertEquals(200, alice.call("GET", "/training/plans/" + planId).status());
        assertEquals(404, bob.call("GET", "/training/plans/" + planId).status());
        assertEquals(404, bob.call("PATCH", "/training/sessions/" + sessionId, Json.obj("status", "done")).status());
        assertEquals(404, bob.call("DELETE", "/training/plans/" + planId).status());
        assertEquals(404, bob.call("GET", "/training/plans/" + planId + "/calendar.ics").status());
        assertEquals(0, bob.call("GET", "/training/plans").data().get("plans").size());

        // Alice darf ihre Einheit abhaken → Training wird angelegt
        ApiClient.Response done = alice.call("PATCH", "/training/sessions/" + sessionId, Json.obj("status", "done"));
        assertEquals(200, done.status(), done.text());
        assertEquals("done", done.data().get("session").get("status").asText());
        assertEquals(1, alice.call("GET", "/training/workouts").data().get("workouts").size());
        assertEquals(0, bob.call("GET", "/training/workouts").data().get("workouts").size());

        // Kalenderdatei
        ApiClient.Response ics = alice.call("GET", "/training/plans/" + planId + "/calendar.ics?time=18:30");
        assertEquals(200, ics.status());
        assertTrue(ics.headers().firstValue("content-type").orElse("").startsWith("text/calendar"));
        assertTrue(ics.text().startsWith("BEGIN:VCALENDAR\r\n"));
        assertEquals(400, alice.call("GET", "/training/plans/" + planId + "/calendar.ics?time=25:00").status());
    }

    @Test
    void ernaehrungstagebuchServerBerechnetNaehrwerteKcalBatteryEntlaedtSich() {
        ApiClient api = registered("food@test.de");
        String date = Dates.todayIso();
        JsonNode before = api.call("GET", "/nutrition/day?date=" + date).data();
        assertEquals(0, before.get("battery").get("intake").asInt());

        ApiClient.Response added = api.call("POST", "/nutrition/log",
                Json.obj("date", date, "meal", "breakfast", "foodRef", "mock:haferflocken", "grams", 100, "kcal", 1));
        assertEquals(201, added.status(), added.text());
        JsonNode after = api.call("GET", "/nutrition/day?date=" + date).data();
        assertEquals(372, after.get("totals").get("kcal").asInt()); // Wert aus der Datenbank, nicht aus der Anfrage
        assertEquals(after.get("targets").get("kcal").asInt() - 372, after.get("battery").get("remaining").asInt());

        JsonNode week = api.call("GET", "/nutrition/week?start=" + date).data();
        assertEquals(7, week.get("days").size());
        assertEquals(1, week.get("summary").get("loggedDays").asInt());
    }

    @Test
    void fremdeWebsitesKoennenKeineDatenAendern() {
        ApiClient api = registered("csrf@test.de");
        ObjectNode metric = Json.obj("date", Dates.todayIso(), "type", "weight", "value", 60);
        assertEquals(403, api.call("POST", "/metrics", metric, Map.of("Origin", "https://boese.example")).status());
        assertEquals(415, api.call("POST", "/metrics", "date=x", Map.of("Content-Type", "application/x-www-form-urlencoded")).status());
        String host = base.replaceFirst("^http://", "").replaceFirst("/.*$", "");
        assertEquals(201, api.call("POST", "/metrics", metric, Map.of("Origin", "http://" + host)).status());
    }

    @Test
    void inDerDatenbankStehenKeineKlartextGesundheitsdaten() {
        ApiClient api = new ApiClient(base);
        api.call("POST", "/auth/register", AuthApiTest.registration("klartext2@test.de").put("name", "Erkennbarer Name"));
        api.call("POST", "/metrics", Json.obj("date", Dates.todayIso(), "type", "resting_hr", "value", 51));
        String dump = String.join("\n", Database.query("SELECT email_enc || profile_enc FROM users", rs -> rs.getString(1)))
                + String.join("\n", Database.query("SELECT value_enc FROM body_metrics", rs -> rs.getString(1)));
        assertFalse(dump.contains("Erkennbarer Name"));
        assertFalse(dump.contains("klartext2@test.de"));
        assertFalse(dump.contains("1994-06-01"));
    }

    @Test
    void kontoLoeschenEntferntAlleDaten() {
        ApiClient api = new ApiClient(base);
        ApiClient.Response reg = api.call("POST", "/auth/register", AuthApiTest.registration("weg@test.de"));
        long userId = reg.data().get("user").get("id").asLong();
        api.call("POST", "/metrics", Json.obj("date", Dates.todayIso(), "type", "resting_hr", "value", 55));
        assertEquals(401, api.call("POST", "/profile/delete", Json.obj("password", "falsch")).status());
        assertEquals(200, api.call("POST", "/profile/delete", Json.obj("password", "sicher12345")).status());
        assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM body_metrics WHERE user_id = ?", userId));
        assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM sessions WHERE user_id = ?", userId));
        assertEquals(401, api.call("GET", "/dashboard").status());
    }

    @Test
    void dashboardUndAuswertungenLiefernDaten() {
        ApiClient api = registered("dash@test.de");
        api.call("POST", "/metrics", Json.obj("date", Dates.todayIso(), "type", "resting_hr", "value", 52));
        JsonNode dash = api.call("GET", "/dashboard").data();
        assertEquals("Testperson", dash.get("user").get("name").asText());
        assertEquals(17, dash.get("layout").size(), "Standard-Dashboard inkl. Trinken, Tages-Check-in und Connect");
        assertEquals(0, dash.get("checkin").get("total").asInt(), "ohne Fragen nichts zu beantworten");
        assertTrue(dash.get("fitnessAge").get("available").asBoolean());
        assertEquals("Schätzung aus Ruhepuls", dash.get("fitnessAge").get("source").asText());
        assertEquals(7, dash.get("energy").get("history").size());
        assertEquals(14, api.call("GET", "/analytics/energy").data().get("history").size());
        assertEquals(400, api.call("GET", "/analytics/body?days=3").status());
        assertEquals(64, api.call("GET", "/analytics/body").data().get("weightKg").asInt());
    }

    @Test
    void profilExportUndDashboardLayout() {
        ApiClient api = registered("profil@test.de");
        ApiClient.Response updated = api.call("PUT", "/profile", Json.obj("name", "Neuer Name", "nutritionGoal", "gain"));
        assertEquals("Neuer Name", updated.data().get("user").get("profile").get("name").asText());
        assertEquals("light", updated.data().get("user").get("profile").get("activityLevel").asText());

        ApiClient.Response layout = api.call("PUT", "/profile/dashboard",
                Json.obj("layout", Json.arrOf(Json.obj("id", "energy", "size", "s"), Json.obj("id", "kcal", "size", "m"))));
        assertEquals(200, layout.status(), layout.text());
        assertEquals(2, api.call("GET", "/profile/dashboard").data().get("layout").size());
        assertEquals(400, api.call("PUT", "/profile/dashboard",
                Json.obj("layout", Json.arrOf(Json.obj("id", "energy", "size", "s"), Json.obj("id", "energy", "size", "m")))).status());

        ApiClient.Response export = api.call("GET", "/profile/export");
        assertTrue(export.headers().firstValue("content-disposition").orElse("").contains("fittrack-export.json"));
        assertEquals("profil@test.de", export.data().get("account").get("email").asText());
        assertEquals(1, export.data().get("bodyMetrics").size());

        assertEquals(401, api.call("PUT", "/profile/password", Json.obj("currentPassword", "falsch", "newPassword", "neues12345")).status());
        assertEquals(200, api.call("PUT", "/profile/password", Json.obj("currentPassword", "sicher12345", "newPassword", "neues12345")).status());
        assertEquals(200, new ApiClient(base).call("POST", "/auth/login", Json.obj("email", "profil@test.de", "password", "neues12345")).status());
    }

    @Test
    void essensplanMitVorlagenGeneratorUndUebernahmeInsTagebuch() {
        ApiClient api = registered("essen@test.de");
        ApiClient.Response res = api.call("POST", "/nutrition/meal-plans/generate",
                Json.obj("startDate", Dates.todayIso(), "diet", "vegetarian", "mealsPerDay", 4, "exclude", Json.arrOf("nuts")));
        JsonNode result = res.event("result");
        assertNotNull(result, res.text());
        JsonNode plan = result.get("plan");
        assertEquals("template", plan.get("provider").asText());
        assertEquals(7, plan.get("days").size());
        assertFalse(plan.get("days").get(0).get("meals").get(0).get("items").get(0).has("food"), "Hilfsdaten werden nicht gespeichert");

        ApiClient.Response applied = api.call("POST", "/nutrition/meal-plans/" + plan.get("id").asLong() + "/apply",
                Json.obj("date", plan.get("days").get(0).get("date").asText(), "mealIndex", 0));
        assertEquals(201, applied.status(), applied.text());
        assertTrue(applied.data().get("added").asInt() > 0);
        assertEquals(1, api.call("GET", "/nutrition/meal-plans").data().get("plans").size());
        assertFalse(api.call("GET", "/nutrition/meal-plans").data().get("plans").get(0).has("days"));
    }

    @Test
    void appleHealthImportOhneDuplikate() {
        ApiClient api = registered("health@test.de");
        String today = Dates.todayIso();
        ObjectNode payload = Json.obj(
                "metrics", Json.arrOf(Json.obj("date", today, "type", "steps", "value", 8123.4), Json.obj("date", today, "type", "x", "value", 1)),
                "workouts", Json.arrOf(Json.obj("date", today, "sport", "run", "durationMin", 42.4, "start", today + "T07:00:00", "kcal", 400.6)));
        JsonNode first = api.call("POST", "/health/import", payload).data().get("result");
        assertEquals(1, first.get("metrics").get("inserted").asInt());
        assertEquals(1, first.get("metrics").get("invalid").asInt());
        assertEquals(1, first.get("workouts").get("inserted").asInt());
        JsonNode second = api.call("POST", "/health/import", payload).data().get("result");
        assertEquals(1, second.get("metrics").get("updated").asInt());
        assertEquals(1, second.get("workouts").get("duplicates").asInt());
        JsonNode workout = api.call("GET", "/training/workouts").data().get("workouts").get(0);
        assertEquals(42, workout.get("durationMin").asInt());
        assertEquals(401, workout.get("kcal").asInt());
        assertEquals(8123, api.call("GET", "/metrics?type=steps").data().get("metrics").get(0).get("value").asInt());
    }

    @Test
    void sicherheitsHeaderUndCacheControl() {
        ApiClient.Response res = new ApiClient(base).call("GET", "/health");
        String csp = res.headers().firstValue("content-security-policy").orElse("");
        assertTrue(csp.contains("script-src 'self'"), csp);
        assertTrue(csp.contains("worker-src 'self'"), csp);
        assertFalse(csp.contains("upgrade-insecure-requests"));
        assertEquals("nosniff", res.headers().firstValue("x-content-type-options").orElse(""));
        assertEquals("SAMEORIGIN", res.headers().firstValue("x-frame-options").orElse(""));
        assertEquals("no-referrer", res.headers().firstValue("referrer-policy").orElse(""));
        assertEquals("no-store", res.headers().firstValue("cache-control").orElse(""));
    }

    @Test
    void unbekannteEndpunkteNachAnmeldung404() {
        ApiClient api = registered("unbekannt@test.de");
        ApiClient.Response res = api.call("GET", "/gibt-es-nicht");
        assertEquals(404, res.status());
        assertEquals("Unbekannter API-Endpunkt.", res.data().get("error").asText());
        assertEquals(403, api.call("GET", "/admin/overview").status());
    }

    @Test
    void validierungsMeldungenWieImOriginal() {
        ApiClient api = registered("validierung@test.de");
        List<Object[]> cases = List.of(
                new Object[] {"POST", "/metrics", Json.obj("date", Dates.todayIso(), "type", "weight", "value", 20), "Gewicht muss zwischen 25 und 350 liegen."},
                new Object[] {"POST", "/metrics", Json.obj("date", "2026-02-30", "type", "weight", "value", 70), "Datum ist kein gültiges Datum (JJJJ-MM-TT)."},
                new Object[] {"POST", "/training/plans/generate", Json.obj("goal", "10k", "level", "beginner", "startDate", Dates.todayIso(), "days", Json.arrOf(1, 2)),
                        "Bitte wähle 3 bis 6 Trainingstage (mindestens ein Ruhetag pro Woche)."},
                new Object[] {"POST", "/nutrition/log", Json.obj("date", Dates.todayIso(), "meal", "brunch"), "Mahlzeit hat einen ungültigen Wert."});
        for (Object[] c : cases) {
            ApiClient.Response res = api.call((String) c[0], (String) c[1], c[2]);
            assertEquals(400, res.status(), res.text());
            assertEquals(c[3], res.data().get("error").asText());
        }
        // Komma als Dezimaltrenner wird akzeptiert
        assertEquals(201, api.call("POST", "/metrics", Json.obj("date", Dates.todayIso(), "type", "weight", "value", "71,5")).status());
    }
}
