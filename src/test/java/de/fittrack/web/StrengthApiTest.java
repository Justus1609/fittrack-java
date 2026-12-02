package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.service.StrengthService;
import de.fittrack.service.ai.ChatTools;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Krafttraining: Übungen mit Sätzen speichern, „letztes Mal“ und Fortschritt je Übung (geschätztes 1RM). */
class StrengthApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    private static ObjectNode sets(int count, int reps, double kg) {
        ArrayNode list = Json.arr();
        for (int i = 0; i < count; i++) list.add(Json.obj("reps", reps, "weightKg", kg));
        return Json.obj("sets", list);
    }

    private static ObjectNode exercise(String name, int count, int reps, double kg) {
        ObjectNode e = sets(count, reps, kg);
        e.put("name", name);
        return e;
    }

    private static ApiClient.Response logStrength(TestUsers.TestUser u, String date, ObjectNode... exercises) {
        return u.api().call("POST", "/training/workouts", Json.obj("date", date, "sport", "strength", "durationMin", 60,
                "exercises", Json.arrOf((Object[]) exercises)));
    }

    @Test
    void uebungenSpeichernUndFortschrittJeUebung() {
        TestUsers.TestUser u = TestUsers.create(base, "kraft-fortschritt@test.de");
        String today = Dates.todayIso();
        String yesterday = Dates.addDays(today, -1);
        assertEquals(201, logStrength(u, yesterday, exercise("Kniebeuge", 3, 5, 95)).status());
        ApiClient.Response res = logStrength(u, today, exercise("Kniebeuge", 3, 5, 100),
                Json.obj("name", "Klimmzüge", "sets", Json.arrOf(Json.obj("reps", 8), Json.obj("reps", 7), Json.obj("reps", 6, "weightKg", 0))));
        assertEquals(201, res.status(), res.text());

        JsonNode workouts = u.api().call("GET", "/training/workouts?from=" + yesterday + "&to=" + today).data().get("workouts");
        assertEquals(2, workouts.get(1).get("exercises").size(), "Übungen liegen im Training");
        assertEquals(0, workouts.get(1).get("exercises").get(1).get("sets").get(0).get("weightKg").asDouble(), "ohne Gewicht = Körpergewicht");

        JsonNode overview = u.api().call("GET", "/training/strength").data();
        JsonNode squat = overview.get("exercises").get(0);
        assertEquals("Kniebeuge", squat.get("name").asText());
        assertEquals(today, squat.get("lastDate").asText());
        assertEquals(3, squat.get("lastSets").size(), "Vorgabe fürs nächste Mal");
        assertEquals(100, squat.get("lastSets").get(0).get("weightKg").asDouble());
        // Epley: 100 × (1 + 5/30) = 116,7
        assertEquals(116.7, squat.get("best").get("e1rmKg").asDouble(), 0.01);
        assertEquals(2, squat.get("history").size());
        assertEquals(yesterday, squat.get("history").get(0).get("date").asText(), "Verlauf aufsteigend");
        assertEquals(110.8, squat.get("history").get(0).get("e1rmKg").asDouble(), 0.01);
        assertEquals(1500, squat.get("history").get(1).get("volumeKg").asLong());

        JsonNode pullups = overview.get("exercises").get(1);
        assertEquals("Klimmzüge", pullups.get("name").asText());
        assertEquals(0, pullups.get("best").get("e1rmKg").asDouble(), "Körpergewicht: kein 1RM");
        assertEquals(21, pullups.get("history").get(0).get("reps").asInt());
        assertTrue(overview.get("suggestions").size() > 10);

        // Gleiche Übung, andere Schreibweise: zählt zusammen, der neueste Name gilt
        assertEquals(201, logStrength(u, today, exercise("  kniebeuge ", 1, 3, 110)).status());
        JsonNode again = u.api().call("GET", "/training/strength").data().get("exercises");
        assertEquals(2, again.size());
        assertEquals(3, again.get(0).get("sessions").asInt());
        assertEquals(110, again.get(0).get("heaviest").get("weightKg").asDouble());

        // Der KI-Coach sieht die Sätze
        JsonNode tool = ChatTools.executeChatTool(u.id(), "get_workouts", Json.obj("from", yesterday, "to", today), today);
        String text = tool.toString();
        assertTrue(text.contains("Kniebeuge: 3 × 5 × 100 kg"), text);
        assertTrue(text.contains("Klimmzüge: 8 (Körpergewicht), 7 (Körpergewicht), 6 (Körpergewicht)"), text);
    }

    @Test
    void ungueltigeUebungenWerdenAbgelehnt() {
        TestUsers.TestUser u = TestUsers.create(base, "kraft-fehler@test.de");
        String today = Dates.todayIso();
        ApiClient.Response run = u.api().call("POST", "/training/workouts", Json.obj("date", today, "sport", "run", "durationMin", 30,
                "exercises", Json.arrOf(exercise("Kniebeuge", 3, 5, 100))));
        assertEquals(400, run.status(), "Sätze nur beim Krafttraining");
        assertEquals(400, logStrength(u, today, exercise("Kniebeuge", 1, 0, 100)).status(), "0 Wiederholungen");
        assertEquals(400, logStrength(u, today, exercise("Kniebeuge", 1, 5, 600)).status(), "600 kg");
        assertEquals(400, logStrength(u, today, exercise("x".repeat(61), 1, 5, 60)).status(), "Name zu lang");
        assertEquals(400, logStrength(u, today, Json.obj("name", "Bankdrücken", "sets", Json.arr())).status(), "ohne Satz");
        ObjectNode[] many = new ObjectNode[StrengthService.MAX_EXERCISES + 1];
        for (int i = 0; i < many.length; i++) many[i] = exercise("Übung " + i, 1, 5, 20);
        assertEquals(400, logStrength(u, today, many).status(), "zu viele Übungen");
        // Ohne Übungen bleibt Krafttraining wie bisher möglich
        assertEquals(201, u.api().call("POST", "/training/workouts", Json.obj("date", today, "sport", "strength", "durationMin", 45)).status());
        assertEquals(0, u.api().call("GET", "/training/strength").data().get("exercises").size());
    }

    @Test
    void planEinheitAbhakenMitSaetzen() {
        TestUsers.TestUser u = TestUsers.create(base, "kraft-plan@test.de");
        String today = Dates.todayIso();
        long planId = u.api().call("POST", "/training/plans", Json.obj("title", "Kraft", "startDate", today, "endDate", Dates.addDays(today, 30)))
                .data().get("plan").get("id").asLong();
        long strength = u.api().call("POST", "/training/plans/" + planId + "/sessions", Json.obj("date", today, "sport", "strength",
                "title", "Ganzkörper", "durationMin", 45, "intensity", "mittel")).data().get("session").get("id").asLong();
        long run = u.api().call("POST", "/training/plans/" + planId + "/sessions", Json.obj("date", today, "sport", "run",
                "title", "Locker", "durationMin", 30, "intensity", "locker")).data().get("session").get("id").asLong();

        ApiClient.Response done = u.api().call("PATCH", "/training/sessions/" + strength, Json.obj("status", "done",
                "actual", Json.obj("durationMin", 50, "exercises", Json.arrOf(exercise("Bankdrücken", 4, 8, 60)))));
        assertEquals(200, done.status(), done.text());
        assertEquals(4, done.data().get("session").get("actual").get("exercises").get(0).get("sets").size());
        JsonNode workouts = u.api().call("GET", "/training/workouts?from=" + today + "&to=" + today).data().get("workouts");
        assertEquals("Bankdrücken", workouts.get(0).get("exercises").get(0).get("name").asText(), "Training aus dem Plan übernimmt die Sätze");
        assertEquals(60, u.api().call("GET", "/training/strength").data().get("exercises").get(0).get("lastSets").get(0).get("weightKg").asDouble());

        ApiClient.Response wrong = u.api().call("PATCH", "/training/sessions/" + run, Json.obj("status", "done",
                "actual", Json.obj("exercises", Json.arrOf(exercise("Bankdrücken", 1, 8, 60)))));
        assertEquals(400, wrong.status());
    }

    @Test
    void rechenregeln() {
        assertEquals(100, StrengthService.e1rm(1, 100), 1e-9);
        assertEquals(120, StrengthService.e1rm(6, 100), 1e-9);
        assertEquals(0, StrengthService.e1rm(15, 100), 1e-9, "über 12 Wiederholungen keine Schätzung");
        assertEquals(0, StrengthService.e1rm(8, 0), 1e-9);
        JsonNode summary = StrengthService.summary(Json.arrOf(exercise("A", 3, 10, 50), exercise("B", 2, 5, 0)));
        assertEquals(5, summary.get("sets").asInt());
        assertEquals(1500, summary.get("volumeKg").asLong());
        assertEquals("Rudern: 10 × 40 kg", StrengthService.describe(exercise("Rudern", 1, 10, 40)));
        assertEquals("Rudern: 2 × 10 × 42.5 kg", StrengthService.describe(exercise("Rudern", 2, 10, 42.5)));
        assertThrows(HttpError.class, () -> StrengthService.parseExercises(Json.arrOf("Kniebeuge")));
        assertEquals(0, StrengthService.parseExercises(null).size());
    }
}
