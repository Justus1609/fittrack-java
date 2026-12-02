package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.MetricRepository;
import de.fittrack.service.InsightDemoData;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Insights: eigene Fragen, tägliche Antworten und gefundene Muster. */
class InsightsApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    private static JsonNode ok(ApiClient.Response res) {
        assertTrue(res.status() < 300, res.status() + " " + res.text());
        return res.data();
    }

    @Test
    void fragenAnlegenAendernUndBeantworten() {
        TestUsers.TestUser u = TestUsers.create(base, "insights-fragen@test.de");
        JsonNode empty = ok(u.api().call("GET", "/insights/questions"));
        assertEquals(0, empty.get("questions").size());
        assertTrue(empty.get("templates").size() >= 8);

        JsonNode caffeine = ok(u.api().call("POST", "/insights/questions", Json.obj("template", "caffeine"))).get("question");
        assertEquals("yes_no", caffeine.get("type").asText());
        assertEquals("Koffein", caffeine.get("label").asText());
        JsonNode own = ok(u.api().call("POST", "/insights/questions", Json.obj("text", "Wie müde warst du am Abend?", "label", "Müdigkeit",
                "type", "scale", "min", 0, "max", 5, "lowLabel", "wach", "highLabel", "sehr müde"))).get("question");
        assertEquals(5, own.get("max").asInt());
        // Vorlage verschwindet aus der Auswahl, sobald sie benutzt wird
        JsonNode overview = ok(u.api().call("GET", "/insights/questions"));
        assertFalse(overview.get("templates").toString().contains("\"id\":\"caffeine\""));

        assertEquals(400, u.api().call("POST", "/insights/questions", Json.obj("text", "Skala?", "label", "Kaputt", "type", "scale", "min", 3, "max", 4)).status());
        assertEquals(400, u.api().call("POST", "/insights/questions", Json.obj("text", "x", "label", "y", "type", "yes_no")).status());

        String today = Dates.todayIso();
        long cid = caffeine.get("id").asLong();
        long oid = own.get("id").asLong();
        JsonNode day = ok(u.api().call("PUT", "/insights/checkin", Json.obj("date", today,
                "answers", Json.arrOf(Json.obj("questionId", cid, "value", true), Json.obj("questionId", oid, "value", 4)))));
        assertEquals(2, day.get("answered").asInt());
        assertEquals(1, day.get("questions").get(0).get("answer").asInt());
        assertEquals(400, u.api().call("PUT", "/insights/checkin", Json.obj("date", today,
                "answers", Json.arrOf(Json.obj("questionId", oid, "value", 6)))).status(), "außerhalb der Skala");
        assertEquals(400, u.api().call("PUT", "/insights/checkin", Json.obj("date", Dates.addDays(today, 1),
                "answers", Json.arrOf(Json.obj("questionId", cid, "value", false)))).status(), "nicht für morgen");
        assertEquals(400, u.api().call("PUT", "/insights/checkin", Json.obj("date", Dates.addDays(today, -30),
                "answers", Json.arrOf(Json.obj("questionId", cid, "value", false)))).status(), "höchstens 14 Tage zurück");

        // Antwort entfernen
        day = ok(u.api().call("PUT", "/insights/checkin", Json.obj("date", today, "answers", Json.arrOf(Json.obj("questionId", cid, "value", null)))));
        assertEquals(1, day.get("answered").asInt());

        // Pausieren: verschwindet aus leeren Tagen, bleibt an beantworteten
        ok(u.api().call("PATCH", "/insights/questions/" + oid, Json.obj("active", false, "label", "Abendmüdigkeit")));
        JsonNode yesterday = ok(u.api().call("GET", "/insights/checkin?date=" + Dates.addDays(today, -1)));
        assertEquals(1, yesterday.get("total").asInt());
        JsonNode todayView = ok(u.api().call("GET", "/insights/checkin?date=" + today));
        assertEquals(2, todayView.get("total").asInt());
        assertTrue(todayView.toString().contains("Abendmüdigkeit"));

        // Reihenfolge und Löschen
        JsonNode ordered = ok(u.api().call("PUT", "/insights/questions/order", Json.obj("ids", Json.arrOf(oid, cid))));
        assertEquals(oid, ordered.get("questions").get(0).get("id").asLong());
        ok(u.api().call("DELETE", "/insights/questions/" + oid));
        assertEquals(404, u.api().call("DELETE", "/insights/questions/" + oid).status());

        // Fremde Fragen sind nicht erreichbar
        TestUsers.TestUser other = TestUsers.create(base, "insights-fremd@test.de");
        assertEquals(404, other.api().call("PATCH", "/insights/questions/" + cid, Json.obj("active", false)).status());
        assertEquals(404, other.api().call("PUT", "/insights/checkin", Json.obj("date", today,
                "answers", Json.arrOf(Json.obj("questionId", cid, "value", true)))).status());

        // Export enthält Fragen und Antworten
        JsonNode export = ok(u.api().call("GET", "/profile/export"));
        assertEquals(1, export.get("checkin").get("questions").size());
    }

    @Test
    void findetKoffeinUndErholung() {
        TestUsers.TestUser u = TestUsers.create(base, "insights-muster@test.de");
        long qid = ok(u.api().call("POST", "/insights/questions", Json.obj("template", "caffeine"))).get("question").get("id").asLong();
        ok(u.api().call("POST", "/insights/questions", Json.obj("template", "outdoors")));
        String today = Dates.todayIso();
        SplittableRandom r = new SplittableRandom(5);
        // 60 Tage: Koffein an jedem zweiten Tag, in der Nacht danach schlechter geschlafen und niedrigere HRV
        for (int i = 60; i >= 1; i--) {
            String d = Dates.addDays(today, -i);
            boolean coffee = r.nextBoolean();
            String next = Dates.addDays(d, 1);
            MetricRepository.upsertMetric(u.id(), next, "sleep_hours", Math.round(((coffee ? 6.4 : 7.6) + r.nextDouble() - 0.5) * 10) / 10.0, "manual");
            MetricRepository.upsertMetric(u.id(), next, "hrv", Math.round((coffee ? 44 : 54) + (r.nextDouble() - 0.5) * 8), "manual");
            MetricRepository.upsertMetric(u.id(), next, "resting_hr", Math.round(56 + (r.nextDouble() - 0.5) * 3), "manual");
            if (i <= 14) {
                ok(u.api().call("PUT", "/insights/checkin", Json.obj("date", d, "answers", Json.arrOf(Json.obj("questionId", qid, "value", coffee)))));
            } else {
                de.fittrack.repository.CheckinRepository.saveAnswer(u.id(), qid, d, coffee ? 1 : 0);
            }
        }
        JsonNode result = ok(u.api().call("GET", "/insights?date=" + today));
        JsonNode recovery = null;
        for (JsonNode p : result.get("patterns")) if (p.get("id").asText().equals("q" + qid + ":recovery")) recovery = p;
        assertNotNull(recovery, result.get("patterns").toString());
        assertEquals("warning", recovery.get("level").asText());
        assertTrue(recovery.get("text").asText().startsWith("Wenn du Koffein getrunken hast, bist du am nächsten Morgen im Schnitt "), recovery.get("text").asText());
        assertTrue(recovery.get("text").asText().contains("weniger erholt als an Tagen ohne Koffein"));
        assertTrue(recovery.get("value").asText().startsWith("−"));
        assertTrue(recovery.get("q").asDouble() <= 0.1);
        assertEquals(2, recovery.get("groups").size());
        // Die Frage ohne Antworten sammelt noch
        boolean collecting = false;
        for (JsonNode s : result.get("questions")) if ("collecting".equals(s.get("state").asText())) collecting = true;
        assertTrue(collecting);
        assertNotNull(result.get("general").get("insights"));
    }

    @Test
    void keinMusterOhneZusammenhang() {
        TestUsers.TestUser u = TestUsers.create(base, "insights-zufall@test.de");
        long qid = ok(u.api().call("POST", "/insights/questions", Json.obj("template", "alcohol"))).get("question").get("id").asLong();
        String today = Dates.todayIso();
        SplittableRandom r = new SplittableRandom(8);
        for (int i = 50; i >= 1; i--) {
            String d = Dates.addDays(today, -i);
            MetricRepository.upsertMetric(u.id(), Dates.addDays(d, 1), "sleep_hours", Math.round((7 + r.nextDouble() - 0.5) * 10) / 10.0, "manual");
            de.fittrack.repository.CheckinRepository.saveAnswer(u.id(), qid, d, r.nextBoolean() ? 1 : 0);
        }
        JsonNode result = ok(u.api().call("GET", "/insights?date=" + today));
        assertEquals(0, result.get("patterns").size(), result.get("patterns").toString());
        assertEquals("no_pattern", result.get("questions").get(0).get("state").asText());
    }

    @Test
    void beispieldatenZeigenMuster() {
        TestUsers.TestUser u = TestUsers.create(base, "insights-demo@test.de");
        JsonNode r = InsightDemoData.seed(u.id());
        assertEquals("generated", r.get("mode").asText(), "ohne Messwerte werden sie ergänzt");
        assertEquals(6, r.get("questionsCreated").asInt());
        JsonNode result = ok(u.api().call("GET", "/insights?date=" + Dates.todayIso()));
        assertTrue(result.get("patterns").size() >= 2, result.get("patterns").toString());
        // Heute bleibt offen
        JsonNode today = ok(u.api().call("GET", "/insights/checkin"));
        assertEquals(0, today.get("answered").asInt());
        assertEquals(6, today.get("total").asInt());
        // Zweiter Lauf: keine doppelten Fragen, vorhandene Antworten bleiben
        JsonNode again = InsightDemoData.seed(u.id());
        assertEquals(0, again.get("questionsCreated").asInt());
        assertEquals(0, again.get("answers").asInt());
        // Mit vorhandenen Messwerten: Antworten passend zu den Werten, keine neuen Messwerte
        TestUsers.TestUser v = TestUsers.create(base, "insights-demo2@test.de");
        SplittableRandom rnd = new SplittableRandom(2);
        for (int i = 50; i >= 0; i--) {
            String d = Dates.addDays(Dates.todayIso(), -i);
            MetricRepository.upsertMetric(v.id(), d, "sleep_hours", Math.round((7 + (rnd.nextDouble() - 0.5) * 2) * 10) / 10.0, "apple_health");
            MetricRepository.upsertMetric(v.id(), d, "hrv", Math.round(50 + (rnd.nextDouble() - 0.5) * 16), "apple_health");
            MetricRepository.upsertMetric(v.id(), d, "resting_hr", Math.round(57 + (rnd.nextDouble() - 0.5) * 6), "apple_health");
        }
        JsonNode derived = InsightDemoData.seed(v.id());
        assertEquals("derived", derived.get("mode").asText());
        assertEquals(0, derived.get("metrics").asInt());
        JsonNode result2 = ok(v.api().call("GET", "/insights"));
        assertTrue(result2.get("patterns").size() >= 1, result2.get("patterns").toString());
        assertNull(result2.get("patterns").get(0).get("missing"));
    }
}
