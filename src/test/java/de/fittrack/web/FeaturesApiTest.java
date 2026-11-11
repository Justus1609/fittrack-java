package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.UserRepository;
import de.fittrack.repository.WorkoutRepository;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Erweiterungen ohne KI-Key: Barcode, Freitext, Einkaufsliste, Auswertungen, Neuplanung, Coach-Vorschläge, Beispieldaten. */
class FeaturesApiTest {

    private static String base;
    private static HttpServer off;
    private static final AtomicInteger OFF_CALLS = new AtomicInteger();

    /** Nachgebautes Open Food Facts: kennt genau einen Barcode. */
    @BeforeAll
    static void start() throws IOException {
        off = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        off.createContext("/api/v2/product/", exchange -> {
            OFF_CALLS.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            boolean known = path.endsWith("/4000417025005.json");
            String body = known
                    ? "{\"status\":1,\"product\":{\"product_name_de\":\"Haferkekse\",\"brands\":\"Testmarke\",\"serving_quantity\":25,"
                    + "\"serving_size\":\"2 Kekse (25 g)\",\"nutriments\":{\"energy-kcal_100g\":452,\"proteins_100g\":7.1,"
                    + "\"carbohydrates_100g\":63,\"fat_100g\":18.2,\"fiber_100g\":5}}}"
                    : "{\"status\":0}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(known ? 200 : 404, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        off.start();
        base = TestServer.start(Map.of("OFF_BASE_URL", "http://127.0.0.1:" + off.getAddress().getPort()));
    }

    @AfterAll
    static void stop() {
        off.stop(0);
    }

    private static List<JsonNode> list(JsonNode node) {
        List<JsonNode> out = new ArrayList<>();
        node.forEach(out::add);
        return out;
    }

    @Test
    void barcodeLiefertProduktAusOpenFoodFactsUndSpeichertEsZwischen() {
        TestUsers.TestUser u = TestUsers.create(base, "barcode@test.de");
        ApiClient.Response res = u.api().call("GET", "/nutrition/foods/barcode/4000417025005");
        assertEquals(200, res.status(), res.text());
        JsonNode food = res.data().get("food");
        assertEquals("off:4000417025005", food.get("ref").asText());
        assertEquals("Haferkekse (Testmarke)", food.get("name").asText());
        assertEquals(452, food.get("per100").get("kcal").asInt());
        assertEquals(25, food.get("portions").get(0).get("grams").asInt());
        int calls = OFF_CALLS.get();
        // Zweiter Abruf und Tagebucheintrag kommen aus food_cache
        assertEquals(200, u.api().call("GET", "/nutrition/foods/barcode/4000417025005").status());
        assertEquals(201, u.api().call("POST", "/nutrition/log", Json.obj("date", Dates.todayIso(), "meal", "snack",
                "foodRef", "off:4000417025005", "grams", 50)).status());
        assertEquals(calls, OFF_CALLS.get());
        assertEquals(226, u.api().call("GET", "/nutrition/day").data().get("totals").get("kcal").asInt());

        assertEquals(404, u.api().call("GET", "/nutrition/foods/barcode/4000000000000").status());
        assertEquals(400, u.api().call("GET", "/nutrition/foods/barcode/abc").status());
    }

    @Test
    void zuletztVerwendetZeigtHaeufigsteLebensmittelMitLetzterMenge() {
        TestUsers.TestUser u = TestUsers.create(base, "recent@test.de");
        String today = Dates.todayIso();
        for (int i = 0; i < 3; i++) {
            u.api().call("POST", "/nutrition/log", Json.obj("date", Dates.addDays(today, -i), "meal", "breakfast", "foodRef", "mock:haferflocken", "grams", 60 + i * 10));
        }
        u.api().call("POST", "/nutrition/log", Json.obj("date", today, "meal", "snack", "foodRef", "mock:banane", "grams", 120));
        List<JsonNode> foods = list(u.api().call("GET", "/nutrition/foods/recent").data().get("foods"));
        assertEquals(2, foods.size());
        assertEquals("mock:haferflocken", foods.get(0).get("ref").asText());
        assertEquals(3, foods.get(0).get("usage").get("count").asInt());
        assertEquals("Wie zuletzt", foods.get(0).get("portions").get(0).get("label").asText());
        assertEquals(60, foods.get(0).get("portions").get(0).get("grams").asInt());
    }

    @Test
    void freitextOhneKiOrdnetLebensmittelUndMengenZu() {
        TestUsers.TestUser u = TestUsers.create(base, "freitext@test.de");
        ApiClient.Response res = u.api().call("POST", "/nutrition/parse",
                Json.obj("text", "Zwei Eier, eine Scheibe Vollkornbrot und 200 g Skyr, dazu ein Einhorn"));
        assertEquals(200, res.status(), res.text());
        assertEquals("keywords", res.data().get("source").asText());
        List<JsonNode> items = list(res.data().get("items"));
        assertEquals(3, items.size(), res.text());
        assertEquals("mock:ei", items.get(0).get("foodRef").asText());
        assertEquals(110, items.get(0).get("grams").asInt());
        assertEquals("mock:vollkornbrot", items.get(1).get("foodRef").asText());
        assertEquals(50, items.get(1).get("grams").asInt());
        assertEquals("mock:skyr", items.get(2).get("foodRef").asText());
        assertEquals(200, items.get(2).get("grams").asInt());
        assertTrue(items.get(2).get("kcal").asInt() > 0, "Nährwerte rechnet der Server");
        assertEquals("dazu ein Einhorn", res.data().get("unmatched").get(0).asText());
        // Gespeichert wird erst nach Bestätigung
        assertEquals(0, u.api().call("GET", "/nutrition/day").data().get("totals").get("kcal").asInt());
        assertEquals(400, u.api().call("POST", "/nutrition/parse", Json.obj("text", "x")).status());
    }

    @Test
    void einkaufslisteFasstZutatenNachKategorieZusammen() {
        TestUsers.TestUser u = TestUsers.create(base, "einkauf@test.de");
        ApiClient.Response gen = u.api().call("POST", "/nutrition/meal-plans/generate", Json.obj("startDate", Dates.todayIso(), "diet", "vegetarian"));
        long planId = gen.event("result").get("plan").get("id").asLong();
        JsonNode list = u.api().call("GET", "/nutrition/meal-plans/" + planId + "/shopping-list").data();
        assertEquals(7, list.get("days").asInt());
        assertTrue(list.get("itemCount").asInt() > 5);
        List<String> categories = new ArrayList<>();
        double total = 0;
        for (JsonNode g : list.get("groups")) {
            categories.add(g.get("category").asText());
            for (JsonNode it : g.get("items")) {
                assertTrue(it.get("grams").asInt() % 5 == 0, "gerundete Mengen");
                total += it.get("grams").asDouble();
            }
        }
        assertFalse(categories.contains("Fleisch"), "vegetarischer Plan");
        if (categories.contains("Obst") && categories.contains("Getränke")) {
            assertTrue(categories.indexOf("Obst") < categories.indexOf("Getränke"), "Frisches zuerst");
        }
        // Summe der Liste ≥ Summe des Plans (aufgerundet)
        double planned = 0;
        for (JsonNode d : u.api().call("GET", "/nutrition/meal-plans/" + planId).data().get("plan").get("days")) {
            for (JsonNode m : d.get("meals")) for (JsonNode it : m.get("items")) planned += it.get("grams").asDouble();
        }
        assertTrue(total >= planned);
        JsonNode oneDay = u.api().call("GET", "/nutrition/meal-plans/" + planId + "/shopping-list?from=" + Dates.todayIso() + "&to=" + Dates.todayIso()).data();
        assertEquals(1, oneDay.get("days").asInt());
        assertEquals(404, u.api().call("GET", "/nutrition/meal-plans/999999/shopping-list").status());
    }

    @Test
    void auswertungenZonenTrainingslastPrognosenUndDashboard() {
        TestUsers.TestUser u = TestUsers.create(base, "analysen@test.de");
        String today = Dates.todayIso();
        u.api().call("POST", "/metrics", Json.obj("date", today, "type", "resting_hr", "value", 50));
        // Pulszonen nach Karvonen (Alter aus 1990-05-05)
        JsonNode zones = u.api().call("GET", "/analytics/zones").data();
        assertEquals("karvonen", zones.get("method").asText());
        assertEquals(5, zones.get("zones").size());
        JsonNode z2 = zones.get("zones").get(1);
        assertTrue(z2.get("from").asInt() > 50 && z2.get("to").asInt() < zones.get("hrMax").asInt());

        // Läufe der letzten Wochen → Trainingslast und Zielzeit-Prognose
        for (int i = 1; i <= 20; i += 2) {
            WorkoutRepository.createWorkout(u.id(), Json.obj("date", Dates.addDays(today, -i), "sport", "run", "source", "manual",
                    "title", "Lauf", "durationMin", 30, "distanceKm", 5.5, "intensity", "mittel"));
        }
        JsonNode load = u.api().call("GET", "/analytics/load?days=28").data();
        assertEquals(28, load.get("series").size());
        assertNotNull(load.get("ratio").numberValue());
        JsonNode race = u.api().call("GET", "/analytics/race-prediction?goal=10k").data();
        assertTrue(race.get("available").asBoolean());
        assertTrue(race.get("formatted").asText().endsWith("min"), race.toString());
        assertEquals(400, u.api().call("GET", "/analytics/race-prediction?goal=quatsch").status());
        assertFalse(u.api().call("GET", "/analytics/race-prediction?goal=tri_sprint").data().get("available").asBoolean());

        // Gewicht: ohne Zielgewicht nur Trend, mit Zielgewicht Datum
        for (int i = 0; i < 4; i++) u.api().call("POST", "/metrics", Json.obj("date", Dates.addDays(today, -i * 4), "type", "weight", "value", 66 - i * 0.4));
        JsonNode forecast = u.api().call("GET", "/analytics/weight-forecast").data();
        assertTrue(forecast.get("available").asBoolean());
        assertEquals("no_target", forecast.get("status").asText());
        u.api().call("PUT", "/profile", Json.obj("targetWeightKg", 70));
        forecast = u.api().call("GET", "/analytics/weight-forecast").data();
        assertEquals("on_track", forecast.get("status").asText(), forecast.toString());
        assertTrue(Dates.isIsoDate(forecast.get("etaDate").asText()));

        JsonNode insights = u.api().call("GET", "/analytics/insights").data();
        assertTrue(insights.has("insights"));

        // Dashboard enthält Kurzmeldung, Trainingslast und Prognose
        JsonNode dash = u.api().call("GET", "/dashboard").data();
        assertEquals("rules", dash.get("briefing").get("source").asText());
        assertFalse(dash.get("briefing").get("text").asText().isEmpty());
        assertFalse(dash.get("briefing").get("aiAvailable").asBoolean());
        assertEquals(28, dash.get("load").get("series").size());
        assertEquals("on_track", dash.get("body").get("weightForecast").get("status").asText());
        // Ohne KI-Freigabe gibt es keine KI-Kurzmeldung
        assertEquals(403, u.api().call("POST", "/ai/briefing", Json.obj()).status());
    }

    @Test
    void neuplanungErsetztNurOffeneEinheitenUndBehaeltErledigte() {
        TestUsers.TestUser u = TestUsers.create(base, "replan@test.de");
        String today = Dates.todayIso();
        // Plan, der vor drei Wochen begonnen hat (Montag), Wettkampf in zehn Wochen
        String start = Dates.addDays(Dates.startOfWeek(today), -21);
        String event = Dates.addDays(Dates.startOfWeek(today), 7 * 10 + 6);
        long planId;
        try {
            planId = de.fittrack.service.TrainingService.generatePlan(u.id(), new de.fittrack.service.TrainingService.GenerateInput(
                    "10k", "intermediate", start, event, null, List.of(1, 3, 5, 6)), p -> { }, new de.fittrack.service.ai.StreamSignal(), true)
                    .get("id").asLong();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        JsonNode plan = u.api().call("GET", "/training/plans/" + planId).data().get("plan");
        // Erste Woche erledigt, danach nichts mehr (krank)
        long done = 0;
        for (JsonNode s : plan.get("sessions")) {
            if (s.get("date").asText().compareTo(Dates.addDays(start, 7)) < 0) {
                u.api().call("PATCH", "/training/sessions/" + s.get("id").asLong(), Json.obj("status", "done"));
                done++;
            }
        }
        ApiClient.Response res = u.api().call("POST", "/training/plans/" + planId + "/replan", Json.obj());
        assertEquals(200, res.status(), res.text());
        JsonNode result = res.event("result");
        assertNotNull(result, res.text());
        JsonNode replanned = result.get("plan");
        assertEquals("beginner", replanned.get("params").get("level").asText(), "viele Ausfälle → eine Stufe leichter");
        assertEquals(1, replanned.get("replans").size());
        long doneAfter = 0;
        String firstNew = null;
        for (JsonNode s : replanned.get("sessions")) {
            if ("done".equals(s.get("status").asText())) doneAfter++;
            if ("planned".equals(s.get("status").asText()) && s.get("date").asText().compareTo(today) >= 0
                    && (firstNew == null || s.get("date").asText().compareTo(firstNew) < 0)) firstNew = s.get("date").asText();
        }
        assertEquals(done, doneAfter, "erledigte Einheiten bleiben");
        assertTrue(firstNew.compareTo(de.fittrack.service.ai.TrainingGenerator.planStartMonday(today)) >= 0);
        assertEquals(event, replanned.get("eventDate").asText());
        // Wochennummern laufen weiter
        JsonNode lastWeek = replanned.get("weeks").get(replanned.get("weeks").size() - 1);
        assertTrue(lastWeek.get("week").asInt() > 10);

        // Eigene (manuelle) Pläne lassen sich nicht automatisch anpassen
        long manual = u.api().call("POST", "/training/plans", Json.obj("title", "Eigener Plan", "startDate", today, "endDate", Dates.addDays(today, 60)))
                .data().get("plan").get("id").asLong();
        assertEquals(400, u.api().call("POST", "/training/plans/" + manual + "/replan", Json.obj()).status());
    }

    @Test
    void coachSchlaegtImDemoModusVorUndAendertErstNachBestaetigung() {
        TestUsers.TestUser u = TestUsers.create(base, "vorschlag@test.de");
        UserRepository.setAiStatus(u.id(), "approved");
        String today = Dates.todayIso();
        ApiClient.Response gen = u.api().call("POST", "/training/plans/generate", Json.obj("goal", "10k", "level", "beginner",
                "startDate", today, "days", Json.arrOf(0, 1, 2, 3, 4, 5), "weeks", 6));
        assertEquals(200, gen.status());
        ApiClient.Response chat = u.api().call("POST", "/ai/chat", Json.obj("today", today,
                "messages", Json.arrOf(Json.obj("role", "user", "content", "Kann ich mein nächstes Training um einen Tag verschieben?"))));
        JsonNode proposal = chat.event("proposal");
        assertNotNull(proposal, chat.text());
        JsonNode card = proposal.get("proposal");
        assertEquals("move_session", card.get("action").asText());
        JsonNode request = card.get("request");
        assertEquals("PATCH", request.get("method").asText());
        long sessionId = Long.parseLong(request.get("path").asText().replace("/training/sessions/", ""));
        // Noch nichts geändert: Die Einheit liegt weiter am alten Tag
        String before = Database.queryOne("SELECT date FROM plan_sessions WHERE id = ?", rs -> rs.getString(1), sessionId);
        assertFalse(before.equals(request.get("body").get("date").asText()));
        // Bestätigen = normale API mit normaler Prüfung
        ApiClient.Response applied = u.api().call(request.get("method").asText(), request.get("path").asText(), request.get("body"));
        assertEquals(200, applied.status(), applied.text());
        assertEquals(request.get("body").get("date").asText(), applied.data().get("session").get("date").asText());

        // Gewicht per Nachricht → Vorschlag zum Eintragen
        ApiClient.Response weight = u.api().call("POST", "/ai/chat", Json.obj("today", today,
                "messages", Json.arrOf(Json.obj("role", "user", "content", "Ich wiege heute 63,2 kg, trag das bitte ein"))));
        JsonNode w = weight.event("proposal").get("proposal");
        assertEquals("POST", w.get("request").get("method").asText());
        assertEquals(63.2, w.get("request").get("body").get("value").asDouble());
    }

    @Test
    void beispieldatenPerKnopfLadenErsetzenUndZuruecksetzen() {
        TestUsers.TestUser u = TestUsers.create(base, "demo-knopf@test.de");
        assertFalse(u.api().call("GET", "/profile/demo-data").data().get("hasData").asBoolean());
        ApiClient.Response seeded = u.api().call("POST", "/profile/demo-data", Json.obj());
        assertEquals(201, seeded.status(), seeded.text());
        assertTrue(seeded.data().get("metrics").asInt() > 500);
        assertTrue(u.api().call("GET", "/profile/demo-data").data().get("hasData").asBoolean());
        // Kein Verbrauch und kein Tageslimit durch Beispieldaten
        assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM ai_usage WHERE user_id = ?", u.id()));
        assertEquals(409, u.api().call("POST", "/profile/demo-data", Json.obj()).status());
        assertEquals(201, u.api().call("POST", "/profile/demo-data", Json.obj("replace", true)).status());
        assertEquals(1, Database.queryLong("SELECT COUNT(*) FROM training_plans WHERE user_id = ?", u.id()));

        assertEquals(401, u.api().call("POST", "/profile/demo-data/clear", Json.obj("password", "falsch")).status());
        assertEquals(200, u.api().call("POST", "/profile/demo-data/clear", Json.obj("password", TestUsers.PASSWORD)).status());
        for (String table : List.of("body_metrics", "training_plans", "workouts", "food_log", "meal_plans")) {
            assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", u.id()), table);
        }
        assertEquals(200, u.api().call("GET", "/profile").status(), "Konto bleibt");
    }

    @Test
    void datenexportEnthaeltAlleBereiche() {
        TestUsers.TestUser u = TestUsers.create(base, "export@test.de");
        u.api().call("POST", "/profile/demo-data", Json.obj());
        JsonNode export = u.api().call("GET", "/profile/export").data();
        for (String key : List.of("account", "dashboardLayout", "bodyMetrics", "trainingPlans", "workouts", "foodLog", "customFoods",
                "mealPlans", "dailyBriefings", "aiUsage", "security")) {
            assertTrue(export.has(key), key);
        }
        assertTrue(export.get("trainingPlans").get(0).get("sessions").size() > 10);
        assertTrue(export.get("bodyMetrics").size() > 500);
        assertFalse(export.toString().contains("password"), "kein Passwort-Hash im Export");
        assertFalse(export.get("security").get("twoFactorEnabled").asBoolean());
    }

    @Test
    void healthUndAdminZeigenVersionUndSystemstatus() {
        JsonNode health = new ApiClient(base).call("GET", "/health").data();
        assertTrue(health.has("version"));
        TestUsers.TestUser admin = TestUsers.create(base, "admin-system@test.de");
        UserRepository.setRole(admin.id(), "admin");
        JsonNode overview = admin.api().call("GET", "/admin/overview").data();
        assertEquals(30, overview.get("byDay").get("days").size());
        JsonNode system = overview.get("system");
        assertTrue(system.get("databaseBytes").asLong() > 0);
        assertTrue(system.get("server").asText().contains("Tomcat"));
        assertTrue(system.get("warnings").isArray());
        assertFalse(overview.toString().contains("MASTER_KEY"));
    }
}
