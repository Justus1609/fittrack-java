package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.WorkoutRepository;
import de.fittrack.service.TrainingService;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Connect: verbinden per Einladungslink, Freigaben, gemeinsame Trainings. */
class ConnectApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    private static JsonNode ok(ApiClient.Response res) {
        assertTrue(res.status() < 300, res.status() + " " + res.text());
        return res.data();
    }

    /** Zwei verbundene Konten; liefert [a, b, friendshipId aus Sicht von a, friendshipId aus Sicht von b]. */
    private record Pair(TestUsers.TestUser a, TestUsers.TestUser b, long id) {
    }

    private static Pair connect(String prefix) {
        TestUsers.TestUser a = TestUsers.create(base, prefix + "-a@test.de");
        TestUsers.TestUser b = TestUsers.create(base, prefix + "-b@test.de");
        String code = ok(a.api().call("POST", "/connect/invite")).get("code").asText();
        long id = ok(b.api().call("POST", "/connect/invite/" + code + "/accept", Json.obj())).get("friendshipId").asLong();
        return new Pair(a, b, id);
    }

    @Test
    void verbindenPerEinladungslink() {
        TestUsers.TestUser a = TestUsers.create(base, "con-a@test.de");
        TestUsers.TestUser b = TestUsers.create(base, "con-b@test.de");
        JsonNode invite = ok(a.api().call("POST", "/connect/invite"));
        String code = invite.get("code").asText();
        assertTrue(code.matches("[A-Za-z0-9_-]{12}"), code);
        assertEquals(7, invite.get("validDays").asInt());
        assertNotNull(ok(a.api().call("GET", "/connect")).get("invite").get("expiresAt").textValue());

        assertEquals(400, a.api().call("GET", "/connect/invite/" + code).status(), "eigene Einladung");
        JsonNode preview = ok(b.api().call("GET", "/connect/invite/" + code));
        assertEquals("Testperson", preview.get("inviter").get("name").asText());
        assertFalse(preview.get("alreadyConnected").asBoolean());
        assertFalse(preview.toString().contains("@test.de"), "keine E-Mail-Adresse");

        JsonNode accepted = ok(b.api().call("POST", "/connect/invite/" + code + "/accept", Json.obj("share", Json.arrOf("activity"))));
        assertTrue(accepted.get("friendshipId").asLong() > 0);
        assertEquals(404, b.api().call("POST", "/connect/invite/" + code + "/accept", Json.obj()).status(), "einmal gültig");
        assertEquals(404, b.api().call("GET", "/connect/invite/falscherCode123").status());

        JsonNode overA = ok(a.api().call("GET", "/connect"));
        assertEquals(1, overA.get("friends").size());
        JsonNode friend = overA.get("friends").get(0);
        assertEquals(List.of("activity", "plan"), Json.MAPPER.convertValue(friend.get("iShare"), List.class), "Standard beim Einladenden");
        assertEquals(List.of("activity"), Json.MAPPER.convertValue(friend.get("theyShare"), List.class));
        assertTrue(overA.get("invite").get("expiresAt").isNull(), "Link verbraucht");

        // Noch einmal verbinden geht nicht
        String code2 = ok(a.api().call("POST", "/connect/invite")).get("code").asText();
        assertTrue(ok(b.api().call("GET", "/connect/invite/" + code2)).get("alreadyConnected").asBoolean());
        assertEquals(409, b.api().call("POST", "/connect/invite/" + code2 + "/accept", Json.obj()).status());
        ok(a.api().call("DELETE", "/connect/invite"));
        assertEquals(404, b.api().call("GET", "/connect/invite/" + code2).status());
    }

    @Test
    void freigabenBestimmenWasSichtbarIst() {
        Pair p = connect("con-share");
        String today = Dates.todayIso();
        WorkoutRepository.createWorkout(p.a().id(), Json.obj("date", today, "sport", "run", "source", "manual", "title", "Lockerer Lauf",
                "durationMin", 45, "distanceKm", 8.2, "note", "privat"));
        long aId = ok(p.a().api().call("GET", "/connect")).get("friends").get(0).get("id").asLong();
        JsonNode view = ok(p.b().api().call("GET", "/connect/friends/" + p.id()));
        assertEquals(1, view.get("data").get("activity").get("workouts").asInt());
        assertEquals(45, view.get("data").get("activity").get("minutes").asInt());
        assertFalse(view.toString().contains("privat"), "Notizen bleiben privat");
        assertFalse(view.get("data").has("body"), "Körperwerte nicht freigegeben");
        assertEquals(1, ok(p.b().api().call("GET", "/connect")).get("friends").get(0).get("week").get("workouts").asInt());

        // A gibt Körperwerte frei und nimmt die Trainings zurück
        ok(p.a().api().call("PUT", "/connect/friends/" + aId + "/share", Json.obj("share", Json.arrOf("body"))));
        JsonNode after = ok(p.b().api().call("GET", "/connect/friends/" + p.id()));
        assertFalse(after.get("data").has("activity"));
        assertTrue(after.get("data").has("body"));
        assertEquals(400, p.a().api().call("PUT", "/connect/friends/" + aId + "/share", Json.obj("share", Json.arrOf("passwort"))).status());

        // Fremde sehen nichts
        TestUsers.TestUser c = TestUsers.create(base, "con-share-c@test.de");
        assertEquals(404, c.api().call("GET", "/connect/friends/" + p.id()).status());
        assertEquals(404, c.api().call("PUT", "/connect/friends/" + p.id() + "/share", Json.obj("share", Json.arr())).status());

        // Trennen
        ok(p.b().api().call("DELETE", "/connect/friends/" + p.id()));
        assertEquals(404, p.a().api().call("GET", "/connect/friends/" + aId).status());
        assertEquals(0, ok(p.a().api().call("GET", "/connect")).get("friends").size());
    }

    private static List<ObjectNode> sessions(TestUsers.TestUser u, String date) {
        return PlanRepository.sessionsInRange(u.id(), date, date);
    }

    @Test
    void gemeinsamesTrainingZusagenUndAbsagen() {
        Pair p = connect("con-joint");
        String date = Dates.addDays(Dates.todayIso(), 3);
        long aId = ok(p.a().api().call("GET", "/connect")).get("friends").get(0).get("id").asLong();
        ObjectNode body = Json.obj("friendshipId", aId, "date", date, "time", "18:30", "sport", "run", "durationMin", 50,
                "intensity", "locker", "place", "Stadtpark", "note", "Bring Wasser mit");
        JsonNode joint = ok(p.a().api().call("POST", "/connect/joint", body)).get("joint");
        assertEquals("pending", joint.get("status").asText());
        assertEquals("creator", joint.get("role").asText());
        assertEquals("Laufen", joint.get("title").asText(), "ohne Titel: Sportart");
        long id = joint.get("id").asLong();
        assertTrue(sessions(p.a(), date).isEmpty(), "erst nach der Zusage im Plan");

        JsonNode overB = ok(p.b().api().call("GET", "/connect"));
        assertEquals("partner", overB.get("joint").get(0).get("role").asText());
        assertEquals(403, p.a().api().call("POST", "/connect/joint/" + id + "/accept").status(), "nur die eingeladene Person");

        ok(p.b().api().call("POST", "/connect/joint/" + id + "/accept"));
        assertEquals(409, p.b().api().call("POST", "/connect/joint/" + id + "/accept").status());
        ObjectNode sa = sessions(p.a(), date).get(0);
        ObjectNode sb = sessions(p.b(), date).get(0);
        assertEquals("Laufen mit Testperson", sa.get("title").asText());
        assertEquals("18:30", sa.get("time").asText());
        assertTrue(sb.get("description").asText().contains("Stadtpark"));
        assertEquals(id, sb.get("jointId").asLong());
        // Kalender-Abo: feste Uhrzeit des gemeinsamen Trainings
        assertTrue(TrainingService.subscriptionCalendar(p.b().id(), "07:00").contains("T183000"));

        // Wieder absagen: verschwindet bei beiden
        ok(p.b().api().call("POST", "/connect/joint/" + id + "/cancel"));
        assertTrue(sessions(p.a(), date).isEmpty());
        assertTrue(sessions(p.b(), date).isEmpty());

        // Einladung ablehnen
        long id2 = ok(p.a().api().call("POST", "/connect/joint", body)).get("joint").get("id").asLong();
        assertEquals(400, p.b().api().call("POST", "/connect/joint/" + id2 + "/cancel").status(), "Einladung wird abgelehnt, nicht abgesagt");
        assertEquals("declined", ok(p.b().api().call("POST", "/connect/joint/" + id2 + "/decline")).get("joint").get("status").asText());
        assertTrue(sessions(p.b(), date).isEmpty());

        // Prüfungen
        assertEquals(400, p.a().api().call("POST", "/connect/joint", ((ObjectNode) body.deepCopy()).put("date", Dates.addDays(Dates.todayIso(), -1))).status());
        assertEquals(400, p.a().api().call("POST", "/connect/joint", ((ObjectNode) body.deepCopy()).put("time", "25:00")).status());
        assertEquals(404, p.a().api().call("POST", "/connect/joint", ((ObjectNode) body.deepCopy()).put("friendshipId", 999999)).status());

        // Trennen zieht offene Einladungen zurück
        long id3 = ok(p.a().api().call("POST", "/connect/joint", body)).get("joint").get("id").asLong();
        ok(p.a().api().call("DELETE", "/connect/friends/" + aId));
        assertEquals("cancelled", de.fittrack.repository.ConnectRepository.joint(p.a().id(), id3).get("status").asText());
    }

    @Test
    void vorschlaegeAusBeidenPlaenen() {
        Pair p = connect("con-slots");
        String today = Dates.todayIso();
        String both = Dates.addDays(today, 4);
        String onlyMe = Dates.addDays(today, 2);
        long planA = TrainingService.createManualPlan(p.a().id(), "Plan A", null, today, Dates.addDays(today, 20), null).get("id").asLong();
        long planB = TrainingService.createManualPlan(p.b().id(), "Plan B", null, today, Dates.addDays(today, 20), null).get("id").asLong();
        TrainingService.addManualSession(p.a().id(), planA, Json.obj("date", both, "sport", "run", "title", "Dauerlauf", "durationMin", 45, "intensity", "locker"));
        TrainingService.addManualSession(p.b().id(), planB, Json.obj("date", both, "sport", "run", "title", "Lauf", "durationMin", 40, "intensity", "locker"));
        TrainingService.addManualSession(p.a().id(), planA, Json.obj("date", onlyMe, "sport", "strength", "title", "Gym", "durationMin", 60, "intensity", "mittel"));
        long aId = ok(p.a().api().call("GET", "/connect")).get("friends").get(0).get("id").asLong();

        JsonNode s = ok(p.a().api().call("GET", "/connect/friends/" + aId + "/suggestions?sport=run"));
        assertTrue(s.get("friendSharesPlan").asBoolean());
        JsonNode top = s.get("suggestions").get(0);
        assertEquals(both, top.get("date").asText(), s.toString());
        assertTrue(top.get("reasons").get(0).asText().contains("beide"));
        for (JsonNode d : s.get("suggestions")) assertFalse(d.get("date").asText().equals(onlyMe) && d.get("score").asInt() > 2);
        assertEquals(5, s.get("suggestions").size());

        // Teilt B den Plan nicht, zählt nur der eigene
        ok(p.b().api().call("PUT", "/connect/friends/" + p.id() + "/share", Json.obj("share", Json.arrOf("activity"))));
        JsonNode s2 = ok(p.a().api().call("GET", "/connect/friends/" + aId + "/suggestions?sport=run"));
        assertFalse(s2.get("friendSharesPlan").asBoolean());
        assertTrue(s2.get("suggestions").get(0).get("theirs").isNull());
        assertNull(s2.get("suggestions").get(0).get("theirs").textValue());
    }
}
