package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.service.food.LocalFoodProvider;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Port von server/tests/generators.test.js: Vorlagen-Generatoren und Plan-Validatoren. */
class GeneratorsTest {

    private static final String START = "2026-11-02"; // Montag

    private static List<JsonNode> errors(ObjectNode result) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode c : result.get("checks")) if (!c.get("passed").asBoolean() && "error".equals(c.get("severity").asText())) out.add(c);
        return out;
    }

    @Test
    void alleZieleMalNiveausMalTrainingstageBestehenDieSicherheitspruefung() {
        for (String goal : Constants.keys(Constants.TRAINING_GOALS)) {
            for (String level : Constants.keys(Constants.LEVELS)) {
                for (int n = 3; n <= 6; n++) {
                    ObjectNode plan = TrainingGenerator.generateTrainingPlan(goal, level, START, null, null, TrainingGenerator.DEFAULT_DAYS.get(n));
                    ObjectNode result = Validators.validateTrainingPlan(plan);
                    assertTrue(result.get("valid").asBoolean(), goal + "/" + level + "/" + n + " Tage: " + errors(result));
                    for (JsonNode week : plan.get("weeks")) {
                        assertTrue(week.get("sessions").size() <= n, goal + ": zu viele Einheiten in Woche " + week.get("week"));
                    }
                }
            }
        }
    }

    @Test
    void planeMitWettkampftermin4Bis30WochenJederWochentagBestehenDiePruefung() {
        for (String goal : Constants.keys(Constants.TRAINING_GOALS)) {
            String family = Constants.TRAINING_GOALS.get(goal).get("family").asText();
            if (!family.equals("run") && !family.equals("tri")) continue;
            for (String level : Constants.keys(Constants.LEVELS)) {
                for (int n = 3; n <= 6; n++) {
                    for (int offset : new int[] {24, 40, 59, 83, 115, 150, 205}) {
                        String eventDate = Dates.addDays(START, offset);
                        ObjectNode plan = TrainingGenerator.generateTrainingPlan(goal, level, START, eventDate, null, TrainingGenerator.DEFAULT_DAYS.get(n));
                        ObjectNode result = Validators.validateTrainingPlan(plan);
                        assertTrue(result.get("valid").asBoolean(), goal + "/" + level + "/" + n + " Tage/" + eventDate + ": " + errors(result));
                        JsonNode last = plan.get("weeks").get(plan.get("weeks").size() - 1);
                        boolean race = false;
                        for (JsonNode s : last.get("sessions")) if ("race".equals(s.get("type").asText())) race = true;
                        assertTrue(race, "Wettkampf fehlt");
                    }
                }
            }
        }
    }

    @Test
    void wettkampfLetzterTerminIstDerWettkampfTagDavorIstFrei() {
        String eventDate = "2027-02-07"; // Sonntag
        ObjectNode plan = TrainingGenerator.generateTrainingPlan("half", "beginner", START, eventDate, null, List.of(1, 3, 6));
        JsonNode last = plan.get("weeks").get(plan.get("weeks").size() - 1);
        JsonNode race = null;
        for (JsonNode s : last.get("sessions")) if ("race".equals(s.get("type").asText())) race = s;
        assertNotNull(race, "Wettkampf fehlt");
        assertEquals(eventDate, Dates.addDays(START, (last.get("week").asInt() - 1) * 7L + race.get("day").asInt()));
        for (JsonNode s : last.get("sessions")) {
            assertTrue(s.get("day").asInt() != Dates.weekdayIndex(eventDate) - 1, "Am Tag vor dem Wettkampf ist Training geplant");
        }
        assertTrue(Validators.validateTrainingPlan(plan).get("valid").asBoolean());
    }

    private static ObjectNode session(int day, Object... extra) {
        ObjectNode s = Json.obj("day", day, "sport", "run", "type", "easy", "title", "Lauf", "durationMin", 40, "intensity", "locker",
                "key", false, "steps", Json.arr());
        s.setAll(Json.obj(extra));
        return s;
    }

    private static ObjectNode plan(ObjectNode... weeks) {
        return Json.obj("title", "t", "summary", "s", "weeks", Json.arrOf((Object[]) weeks));
    }

    private static ObjectNode week(int number, ObjectNode... sessions) {
        return Json.obj("week", number, "sessions", Json.arrOf((Object[]) sessions));
    }

    @Test
    void pruefungLehntRiskantePlaeneAb() {
        ObjectNode noRest = plan(week(1, session(0), session(1), session(2), session(3), session(4), session(5), session(6)));
        assertFalse(Validators.validateTrainingPlan(noRest).get("valid").asBoolean());

        ObjectNode tooHard = plan(week(1, session(0, "intensity", "hart"), session(2, "intensity", "hart"), session(4, "intensity", "hart")));
        assertFalse(Validators.validateTrainingPlan(tooHard).get("valid").asBoolean());

        ObjectNode jump = plan(week(1, session(0), session(2)), week(2, session(0, "durationMin", 80), session(2, "durationMin", 80)));
        ObjectNode jumpResult = Validators.validateTrainingPlan(jump);
        assertFalse(jumpResult.get("valid").asBoolean());
        for (JsonNode c : jumpResult.get("checks")) if ("volume".equals(c.get("id").asText())) assertFalse(c.get("passed").asBoolean());

        ObjectNode badSport = plan(week(1, session(0, "sport", "quidditch")));
        assertFalse(Validators.validateTrainingPlan(badSport).get("valid").asBoolean());
    }

    /** Reichert einen Rohplan so an, wie es der Server tut (Nährwerte aus der Datenbank). */
    private static ObjectNode enrich(ObjectNode raw, JsonNode catalog) {
        Map<String, JsonNode> byRef = new HashMap<>();
        for (JsonNode f : catalog.get("foods")) byRef.put(f.get("ref").asText(), f);
        ObjectNode plan = raw.deepCopy();
        for (JsonNode day : plan.get("days")) {
            double kcal = 0;
            double protein = 0;
            for (JsonNode meal : day.get("meals")) {
                for (JsonNode it : meal.get("items")) {
                    JsonNode food = byRef.get(it.get("foodId").asText());
                    ((ObjectNode) it).set("food", food);
                    kcal += food.get("per100").get("kcal").asDouble() * it.get("grams").asDouble() / 100;
                    protein += food.get("per100").get("protein").asDouble() * it.get("grams").asDouble() / 100;
                }
            }
            ((ObjectNode) day).set("totals", Json.obj("kcal", kcal, "protein", protein));
        }
        return plan;
    }

    @Test
    void essensplanHaeltErnaehrungsformUndAusschluesseEinKalorienPassen() {
        ObjectNode catalog = LocalFoodProvider.catalog();
        List<ObjectNode> days = new ArrayList<>();
        for (int i = 0; i < 7; i++) days.add(Json.obj("date", Dates.addDays(START, i), "kcal", 2200, "protein", 110));
        Object[][] combos = {{"vegan", List.of("soy")}, {"vegetarian", List.of("nuts", "lactose")}, {"all", List.of()}};
        for (Object[] combo : combos) {
            String diet = (String) combo[0];
            @SuppressWarnings("unchecked")
            List<String> exclude = (List<String>) combo[1];
            ObjectNode raw = MealGenerator.generateMealPlan(days, diet, 4, exclude, catalog, Math::random);
            ObjectNode plan = enrich(raw, catalog);
            ObjectNode result = Validators.validateMealPlan(plan, days, diet, exclude);
            assertTrue(result.get("valid").asBoolean(), diet + ": " + errors(result));
            for (JsonNode d : plan.get("days")) {
                double kcal = d.get("totals").get("kcal").asDouble();
                assertTrue(Math.abs(kcal / 2200 - 1) < 0.15, diet + ": " + kcal + " kcal");
            }
        }
    }

    @Test
    void essensplanPruefungErkenntNichtVeganeLebensmittel() {
        ObjectNode catalog = LocalFoodProvider.catalog();
        List<ObjectNode> days = List.of(Json.obj("date", START, "kcal", 2000, "protein", 100));
        ArrayNode items = Json.arrOf(Json.obj("foodId", "mock:rindersteak", "grams", 200));
        ObjectNode raw = Json.obj("days", Json.arrOf(Json.obj("date", START, "meals", Json.arrOf(Json.obj("meal", "lunch", "title", "Steak", "items", items)))));
        ObjectNode result = Validators.validateMealPlan(enrich(raw, catalog), days, "vegan", List.of());
        assertFalse(result.get("valid").asBoolean());
        for (JsonNode c : result.get("checks")) if ("diet".equals(c.get("id").asText())) assertFalse(c.get("passed").asBoolean());
    }
}
