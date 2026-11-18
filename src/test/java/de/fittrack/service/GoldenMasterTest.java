package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Ics;
import de.fittrack.lib.Json;
import de.fittrack.service.ai.MealGenerator;
import de.fittrack.service.ai.TrainingGenerator;
import de.fittrack.service.ai.Validators;
import de.fittrack.service.food.LocalFoodProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Vergleicht die Java-Portierung Byte für Byte mit Ergebnissen des Node-Originals
 * (src/test/resources/node-golden.json, erzeugt mit den Original-Modulen).
 *
 * Abgedeckt: 600 Trainingspläne inkl. Sicherheitsprüfung, 45 Essenspläne (fester Zufall),
 * Kalorienziele, MET-Kalorien, Fitnessalter, Energielevel, Trainingsempfehlung, Kalenderdatei,
 * Lebensmittelsuche.
 */
class GoldenMasterTest {

    private static JsonNode golden;
    private static final String START = "2026-11-02";

    @BeforeAll
    static void load() throws Exception {
        try (InputStream in = GoldenMasterTest.class.getResourceAsStream("/node-golden.json")) {
            golden = Json.MAPPER.readTree(in);
        }
    }

    private static String sha(JsonNode value) throws Exception {
        byte[] json = Json.stringify(value).getBytes(StandardCharsets.UTF_8);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json));
    }

    @Test
    void trainingsplaeneUndPruefungGleichDemOriginal() throws Exception {
        int checked = 0;
        List<String> mismatches = new ArrayList<>();
        for (String goal : Constants.keys(Constants.TRAINING_GOALS)) {
            // „Individuell“ gibt es nur in der Java-Fassung, also ohne Referenz aus dem Original (eigener Test: MixPlanTest)
            if (Constants.TRAINING_GOALS.get(goal).get("family").asText().equals("mix")) continue;
            for (String level : Constants.keys(Constants.LEVELS)) {
                for (int n = 3; n <= 6; n++) {
                    List<Integer> days = TrainingGenerator.DEFAULT_DAYS.get(n);
                    ObjectNode plan = TrainingGenerator.generateTrainingPlan(goal, level, START, null, null, days);
                    JsonNode expected = golden.get("training").get(goal + "/" + level + "/" + n);
                    if (!expected.get("plan").asText().equals(sha(plan))) mismatches.add("Plan " + goal + "/" + level + "/" + n);
                    if (!expected.get("validation").asText().equals(sha(Validators.validateTrainingPlan(plan)))) mismatches.add("Prüfung " + goal + "/" + level + "/" + n);
                    ObjectNode withExp = Validators.validateTrainingPlan(plan, plan.get("weeks").size(), days);
                    if (!expected.get("withExpectations").asText().equals(sha(withExp))) mismatches.add("Prüfung+Vorgaben " + goal + "/" + level + "/" + n);
                    checked++;
                }
            }
        }
        for (String goal : Constants.keys(Constants.TRAINING_GOALS)) {
            String family = Constants.TRAINING_GOALS.get(goal).get("family").asText();
            if (!family.equals("run") && !family.equals("tri")) continue;
            for (String level : Constants.keys(Constants.LEVELS)) {
                for (int n = 3; n <= 6; n++) {
                    for (int offset : new int[] {24, 40, 59, 83, 115, 150, 205}) {
                        String eventDate = Dates.addDays(START, offset);
                        ObjectNode plan = TrainingGenerator.generateTrainingPlan(goal, level, START, eventDate, null, TrainingGenerator.DEFAULT_DAYS.get(n));
                        String key = goal + "/" + level + "/" + n + "/" + eventDate;
                        JsonNode expected = golden.get("training").get(key);
                        if (!expected.get("plan").asText().equals(sha(plan))) mismatches.add("Plan " + key);
                        if (!expected.get("validation").asText().equals(sha(Validators.validateTrainingPlan(plan)))) mismatches.add("Prüfung " + key);
                        checked++;
                    }
                }
            }
        }
        assertEquals(600, checked);
        assertEquals(List.of(), mismatches.subList(0, Math.min(10, mismatches.size())), mismatches.size() + " Abweichungen");
    }

    @Test
    void beispielplanImKlartextGleich() {
        ObjectNode plan = TrainingGenerator.generateTrainingPlan("half", "intermediate", START, "2027-02-07", null, List.of(1, 3, 5, 6));
        assertEquals(Json.stringify(golden.get("samplePlan")), Json.stringify(plan));
    }

    /** Zufallsgenerator wie im Original-Test (lineare Kongruenz), damit beide Seiten gleich würfeln. */
    private static DoubleSupplier lcg(long start) {
        long[] seed = {start};
        return () -> {
            seed[0] = (seed[0] * 1664525L + 1013904223L) % 4294967296L;
            return seed[0] / 4294967296.0;
        };
    }

    /** Reichert einen Rohplan an wie generators.test.js (ungerundete Nährwerte). */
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
                    ObjectNode item = (ObjectNode) it;
                    double grams = it.get("grams").asDouble();
                    item.set("food", food);
                    double k = (food.get("per100").get("kcal").asDouble() * grams) / 100;
                    double p = (food.get("per100").get("protein").asDouble() * grams) / 100;
                    item.put("kcal", Json.num(k));
                    item.put("protein", Json.num(p));
                    kcal = kcal + k;
                    protein = protein + p;
                }
            }
            ((ObjectNode) day).set("totals", Json.obj("kcal", kcal, "protein", protein));
        }
        return plan;
    }

    @Test
    void essensplaeneMitFestemZufallGleichDemOriginal() throws Exception {
        ObjectNode catalog = LocalFoodProvider.catalog();
        assertEquals(golden.get("catalogHash").asText(), sha(catalog), "Lebensmittel-Katalog");
        List<String> mismatches = new ArrayList<>();
        Object[][] combos = {{"vegan", List.of("soy")}, {"vegetarian", List.of("nuts", "lactose")}, {"all", List.of()},
                {"all", List.of("gluten", "fish")}, {"vegan", List.of()}};
        for (Object[] combo : combos) {
            String diet = (String) combo[0];
            @SuppressWarnings("unchecked")
            List<String> exclude = (List<String>) combo[1];
            for (int mealsPerDay = 3; mealsPerDay <= 5; mealsPerDay++) {
                for (long seed : new long[] {1, 7, 42}) {
                    List<ObjectNode> days = new ArrayList<>();
                    for (int i = 0; i < 7; i++) days.add(Json.obj("date", Dates.addDays(START, i), "kcal", 1800 + i * 150, "protein", 90 + i * 8));
                    String key = diet + "/" + String.join("+", exclude) + "/" + mealsPerDay + "/" + seed;
                    JsonNode expected = golden.get("meals").get(key);
                    ObjectNode raw = MealGenerator.generateMealPlan(days, diet, mealsPerDay, exclude, catalog, lcg(seed));
                    if (!expected.get("plan").asText().equals(sha(raw))) mismatches.add("Plan " + key);
                    ObjectNode validation = Validators.validateMealPlan(enrich(raw, catalog), days, diet, exclude);
                    if (!expected.get("validation").asText().equals(sha(validation))) mismatches.add("Prüfung " + key);
                }
            }
        }
        assertEquals(List.of(), mismatches);
    }

    @Test
    void berechnungenGleichDemOriginal() {
        JsonNode calc = golden.get("calc");
        ArrayNode bmr = Json.arr();
        ArrayNode targets = Json.arr();
        String[] sexes = {"male", "female", "diverse"};
        String[] bases = {"average", "male", "female", null};
        double[][] bodies = {{80, 180, 30}, {60, 165, 25}, {45, 150, 60}, {95.5, 191, 47}, {70, 175, 17}};
        for (String sex : sexes) {
            for (String basis : bases) {
                for (double[] b : bodies) {
                    bmr.add(Json.num(Calculations.basalMetabolicRate(b[0], b[1], b[2], sex, basis)));
                    for (String activity : new String[] {"sedentary", "light", "moderate", "very", "unknown"}) {
                        for (String goal : new String[] {"lose", "lose_slow", "maintain", "gain", "x"}) {
                            for (double trainingKcal : new double[] {0, 333, 812.4}) {
                                targets.add(Calculations.nutritionTargets(b[0], b[1], b[2], sex, basis, activity, goal, trainingKcal));
                            }
                        }
                    }
                }
            }
        }
        assertEquals(Json.stringify(calc.get("bmr")), Json.stringify(bmr), "Grundumsatz");
        assertEquals(Json.stringify(calc.get("targets")), Json.stringify(targets), "Kalorienziele");

        ArrayNode kcal = Json.arr();
        List<String> sports = new ArrayList<>(Constants.keys(Constants.SPORTS));
        sports.add("quidditch");
        List<String> intensities = new ArrayList<>(Constants.keys(Constants.INTENSITIES));
        intensities.addAll(Arrays.asList(null, "", "x")); // null = nicht angegeben, "" = JSON-null
        for (String sport : sports) {
            for (String intensity : intensities) {
                for (double minutes : new double[] {0, 25, 60, 137}) {
                    for (double weight : new double[] {55, 70, 88.8}) kcal.add(Calculations.estimateWorkoutKcal(sport, intensity, minutes, weight));
                }
            }
        }
        assertEquals(Json.stringify(calc.get("workoutKcal")), Json.stringify(kcal), "Trainingskalorien");

        ArrayNode fitnessAge = Json.arr();
        ArrayNode reference = Json.arr();
        ArrayNode category = Json.arr();
        for (String sex : sexes) {
            for (String basis : new String[] {"average", "male", "female"}) {
                for (double v = 10; v <= 75; v += 0.7) fitnessAge.add(Calculations.fitnessAge(v, sex, basis));
                for (int age = 16; age <= 99; age += 1) {
                    reference.add(Json.num(Calculations.referenceVo2max(age, sex, basis)));
                    category.add(Calculations.fitnessCategory(20 + (age % 40), age, sex, basis));
                }
            }
        }
        assertEquals(Json.stringify(calc.get("fitnessAge")), Json.stringify(fitnessAge), "Fitnessalter");
        assertEquals(Json.stringify(calc.get("reference")), Json.stringify(reference), "Referenz-VO2max");
        assertEquals(Json.stringify(calc.get("category")), Json.stringify(category), "Einstufung");

        ArrayNode vo2 = Json.arr();
        for (int age = 16; age <= 90; age += 3) for (double rhr : new double[] {38, 50, 61, 75, 99}) vo2.add(Json.num(Calculations.estimateVo2maxFromRestingHr(age, rhr)));
        assertEquals(Json.stringify(calc.get("vo2est")), Json.stringify(vo2), "VO2max-Schätzung");

        ArrayNode energy = Json.arr();
        Double[] sleeps = {null, 3.5, 6.2, 8.0, 10.1};
        Double[][] hrvs = {{null, null}, {70.0, 60.0}, {40.0, 60.0}, {55.0, null}, {62.0, 61.5}};
        Double[][] rhrs = {{null, null}, {50.0, 53.0}, {62.0, 53.0}, {55.0, 55.3}};
        double[][] loads = {{0, 0}, {90, 0}, {200, 150}, {45.5, 30}};
        for (Double sleep : sleeps) for (Double[] h : hrvs) for (Double[] r : rhrs) for (double[] l : loads) {
            energy.add(Calculations.energyLevel(sleep, h[0], h[1], r[0], r[1], l[0], l[1]));
        }
        assertEquals(Json.stringify(calc.get("energy")), Json.stringify(energy), "Energielevel");

        ArrayNode rec = Json.arr();
        for (int morning = 0; morning <= 100; morning += 1) for (double load : new double[] {0, 37.5, 100, 400}) rec.add(Calculations.trainingRecommendation(morning, load));
        assertEquals(Json.stringify(calc.get("recommendation")), Json.stringify(rec), "Trainingsempfehlung");

        ArrayNode planned = Json.arr();
        List<List<ObjectNode>> sets = List.of(
                List.of(),
                List.of(Json.obj("intensity", "hart", "durationMin", 50)),
                List.of(Json.obj("intensity", "locker", "durationMin", 40), Json.obj("intensity", "mittel", "durationMin", 30)),
                List.of(Json.obj("intensity", "wettkampf", "durationMin", 90)),
                List.of(Json.obj("intensity", "mittel", "durationMin", "45")));
        for (List<ObjectNode> p : sets) for (int morning : new int[] {5, 25, 50, 75, 95}) {
            planned.add(Calculations.checkPlannedAgainstRecommendation(p, Calculations.trainingRecommendation(morning, 0)));
        }
        assertEquals(Json.stringify(calc.get("planned")), Json.stringify(planned), "Plan-Abgleich");

        ArrayNode bmi = Json.arrOf(Json.num(Calculations.bmi(80, 180)), Json.num(Calculations.bmi(64, 170)), Json.num(Calculations.bmi(101.3, 188)));
        assertEquals(Json.stringify(calc.get("bmi")), Json.stringify(bmi), "BMI");
    }

    @Test
    void kalenderdateiGleichDemOriginal() {
        String ics = Ics.buildCalendar("Halbmarathon, Plan; Test – Ümlaut", List.of(
                new Ics.Event("a@x", "2026-11-03", null, null, "Intervalle: 6 × 3 min",
                        "Zeile 1\nZeile 2, mit Komma; und Semikolon. ".repeat(5), "Laufen"),
                new Ics.Event("b@x", "2026-11-05", "18:30", 45, "Lockerer Lauf ✓", null, null),
                new Ics.Event("c@x", "2026-12-31", "23:50", 5, "Silvester", "ÄÖÜäöüß€ ".repeat(12), null)));
        String masked = ics.replaceAll("DTSTAMP:\\d{8}T\\d{6}Z", "DTSTAMP:MASKED");
        assertEquals(golden.get("ics").asText(), masked);
    }

    @Test
    void lebensmittelsucheGleichDemOriginal() {
        golden.get("searches").properties().forEach(e -> {
            List<String> refs = new ArrayList<>();
            for (ObjectNode f : LocalFoodProvider.search(e.getKey())) refs.add(f.get("ref").asText());
            List<String> expected = new ArrayList<>();
            e.getValue().forEach(v -> expected.add(v.asText()));
            assertEquals(expected, refs, "Suche „" + e.getKey() + "“");
        });
    }
}
