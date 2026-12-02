package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.service.ai.PlanProvider;
import de.fittrack.service.ai.TrainingGenerator;
import de.fittrack.service.ai.Validators;
import de.fittrack.lib.Json;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Individueller Plan: frei gewählte Sportarten, gültig für alle Niveaus und 3–6 Trainingstage. */
class MixPlanTest {

    private static final String START = "2026-11-23";

    private static Map<String, Integer> count(ObjectNode plan, int week) {
        Map<String, Integer> out = new HashMap<>();
        for (JsonNode s : plan.get("weeks").get(week).get("sessions")) out.merge(s.get("sport").asText(), 1, Integer::sum);
        return out;
    }

    @Test
    void kombinationenSindGueltig() {
        List<PlanProvider.Mix> mixes = List.of(
                new PlanProvider.Mix(List.of("strength", "run", "bike"), null, null),
                new PlanProvider.Mix(List.of("strength"), "Klettern", null),
                new PlanProvider.Mix(List.of("swim", "mobility"), null, null),
                new PlanProvider.Mix(List.of("run"), null, null),
                new PlanProvider.Mix(List.of("walk", "strength", "mobility"), "Tanzen", "Ich will fitter fürs Tanzen werden"));
        int checked = 0;
        for (PlanProvider.Mix mix : mixes) {
            for (String level : Constants.keys(Constants.LEVELS)) {
                for (int n = 3; n <= 6; n++) {
                    List<Integer> days = TrainingGenerator.DEFAULT_DAYS.get(n);
                    ObjectNode plan = TrainingGenerator.generateTrainingPlan("mix", level, START, null, 8, days, mix);
                    ObjectNode validation = Validators.validateTrainingPlan(plan, 8, days);
                    assertTrue(validation.get("valid").asBoolean(), mix + " " + level + " " + n + ": " + validation);
                    Set<String> allowed = mix.allowed();
                    for (JsonNode w : plan.get("weeks")) {
                        assertEquals(n, w.get("sessions").size(), "eine Einheit pro Trainingstag");
                        for (JsonNode s : w.get("sessions")) assertTrue(allowed.contains(s.get("sport").asText()), s.toString());
                    }
                    checked++;
                }
            }
        }
        assertEquals(60, checked);
    }

    @Test
    void verteilungUndTitel() {
        ObjectNode plan = TrainingGenerator.generateTrainingPlan("mix", "intermediate", START, null, 8, List.of(0, 2, 4, 6),
                new PlanProvider.Mix(List.of("strength", "run", "bike"), null, null));
        assertEquals("Individuell: Kraft, Laufen & Rad – 8 Wochen", plan.get("title").asText());
        Map<String, Integer> week = count(plan, 1);
        assertEquals(Map.of("strength", 2, "run", 1, "bike", 1), week, "4 Tage reihum: Kraft, Laufen, Rad, Kraft");

        ObjectNode climbing = TrainingGenerator.generateTrainingPlan("mix", "beginner", START, null, 6, List.of(1, 3, 5),
                new PlanProvider.Mix(List.of("run"), "Klettern", null));
        boolean found = false;
        for (JsonNode s : climbing.get("weeks").get(0).get("sessions")) found |= s.get("title").asText().equals("Klettern") && s.get("sport").asText().equals("other");
        assertTrue(found, "eigene Sportart als Einheit");
        assertEquals("Individuell: Laufen & Klettern – 6 Wochen", climbing.get("title").asText());
    }

    @Test
    void ueberDieApiMitSportartenUndWunsch() {
        TestUsers.TestUser u = TestUsers.create(TestServer.start(), "mix-api@test.de");
        ObjectNode body = Json.obj("goal", "mix", "level", "beginner", "startDate", de.fittrack.domain.Dates.todayIso(), "weeks", 6,
                "days", Json.arrOf(0, 2, 4, 6));
        assertEquals(400, u.api().call("POST", "/training/plans/generate", body).status(), "ohne Sportart");
        assertEquals(400, u.api().call("POST", "/training/plans/generate", body.deepCopy().set("sports", Json.arrOf("mobility"))).status(), "nur Mobilität");
        assertEquals(400, u.api().call("POST", "/training/plans/generate", body.deepCopy().set("sports", Json.arrOf("schach"))).status());
        ObjectNode ok = body.deepCopy();
        ok.set("sports", Json.arrOf("strength", "bike"));
        ok.put("other", "Klettern");
        ok.put("wish", "Mehr Kraft in den Fingern");
        ApiClient.Response res = u.api().call("POST", "/training/plans/generate", ok);
        JsonNode plan = res.event("result").get("plan");
        assertEquals("Individuell: Kraft, Rad & Klettern – 6 Wochen", plan.get("title").asText());
        assertEquals("mix", plan.get("goalType").asText());
        assertEquals("Klettern", plan.get("params").get("mix").get("other").asText(), "für die Neuplanung gespeichert");
        Set<String> sports = new java.util.HashSet<>();
        for (JsonNode s : plan.get("sessions")) sports.add(s.get("sport").asText());
        assertTrue(Set.of("strength", "bike", "other", "mobility").containsAll(sports), sports.toString());
    }
}
