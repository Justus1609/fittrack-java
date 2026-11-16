package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.BriefingRepository;
import de.fittrack.repository.DrinkRepository;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.WorkoutRepository;
import de.fittrack.service.ai.MealGenerator;
import de.fittrack.service.ai.StreamSignal;
import de.fittrack.service.food.FoodService;
import de.fittrack.service.food.LocalFoodProvider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Beispieldaten für ein Konto (Erweiterung F12, Logik aus dem Seed-Skript):
 * 90 Tage Körperdaten, ein laufender Halbmarathon-Plan, 14 Tage Ernährungstagebuch, ein Essensplan
 * und 6 Wochen Tages-Check-in (Insights).
 * Pläne kommen immer vom Vorlagen-Generator, es entstehen keine API-Kosten.
 */
public final class DemoDataService {

    private DemoDataService() {
    }

    /** Fester Zufall (lineare Kongruenz wie im Original), damit die Demo-Daten reproduzierbar sind. */
    private static final class Lcg implements DoubleSupplier {
        private long seed = 7;

        @Override
        public double getAsDouble() {
            seed = (seed * 1664525L + 1013904223L) % 4294967296L;
            return seed / 4294967296.0;
        }

        double noise(double amount) {
            return (getAsDouble() - 0.5) * 2 * amount;
        }
    }

    /** Entfernt alle Gesundheits- und Trainingsdaten eines Kontos (das Konto selbst bleibt). */
    public static ObjectNode clear(long userId) {
        long[] counts = new long[1];
        Database.transaction(() -> {
            for (String table : List.of("body_metrics", "training_plans", "workouts", "food_log", "drink_log", "custom_foods", "meal_plans", "checkin_questions", "food_favorites")) {
                counts[0] += Database.update("DELETE FROM " + table + " WHERE user_id = ?", userId);
            }
            BriefingRepository.deleteForUser(userId);
            // Ohne Tagebuch und Trainings gibt es keine Serien mehr – die damit verdienten Avatar-Objekte gehen mit
            AvatarService.resetUnlocks(userId);
        });
        return Json.obj("deleted", counts[0]);
    }

    /** Legt die Beispieldaten für ein bestehendes Konto an. */
    public static ObjectNode seed(long userId) throws Exception {
        Lcg random = new Lcg();
        String today = Dates.todayIso();

        // ---------------------------------------------------------- Körperdaten (90 Tage)
        int metricCount = 0;
        for (int i = 89; i >= 0; i -= 1) {
            String date = Dates.addDays(today, -i);
            double p = (89 - i) / 89.0;
            String source = i % 3 == 0 ? "manual" : "apple_health";
            if (i % 2 == 0) metricCount += upsert(userId, date, "weight", Js.round1(82.4 - p * 2.6 + random.noise(0.35)), source);
            if (i % 7 == 0) metricCount += upsert(userId, date, "body_fat", Js.round1(20.8 - p * 1.6 + random.noise(0.3)), source);
            metricCount += upsert(userId, date, "resting_hr", Math.round(59 - p * 4 + random.noise(1.6)), source);
            metricCount += upsert(userId, date, "hrv", Math.round(45 + p * 9 + random.noise(6)), source);
            metricCount += upsert(userId, date, "sleep_hours", Js.round1(7.1 + random.noise(0.9)), source);
            metricCount += upsert(userId, date, "steps", Math.round(8200 + random.noise(3500)), source);
            metricCount += upsert(userId, date, "active_kcal", Math.round(520 + random.noise(180)), source);
            if (i % 7 == 2) metricCount += upsert(userId, date, "vo2max", Js.round1(45.2 + p * 2.4 + random.noise(0.4)), source);
        }
        // Heute: gut geschlafen, erholt → hohes Energielevel
        MetricRepository.upsertMetric(userId, today, "sleep_hours", 7.8, "apple_health");
        MetricRepository.upsertMetric(userId, today, "hrv", 57, "apple_health");
        MetricRepository.upsertMetric(userId, today, "resting_hr", 54, "apple_health");

        // ---------------------------------------------------------- Halbmarathon-Plan (läuft seit 6 Wochen)
        String planStart = Dates.addDays(Dates.startOfWeek(today), -42);
        String eventDate = Dates.addDays(planStart, 13 * 7 + 6);
        ObjectNode plan = TrainingService.generatePlan(userId,
                new TrainingService.GenerateInput("half", "intermediate", planStart, eventDate, null, List.of(1, 3, 5, 6)),
                p -> { }, new StreamSignal(), true);
        int done = 0;
        for (JsonNode s : PlanRepository.getPlan(userId, plan.get("id").asLong()).get("sessions")) {
            if (s.get("date").asText().compareTo(today) >= 0) continue;
            long sessionId = s.get("id").asLong();
            if (random.getAsDouble() < 0.1) {
                TrainingService.setSessionStatus(userId, sessionId, "skipped", Json.obj());
            } else {
                ObjectNode actual = Json.obj(
                        "durationMin", Math.round(s.get("durationMin").asDouble() * (0.95 + random.getAsDouble() * 0.1)),
                        "feeling", 3 + Math.round(random.getAsDouble() * 2));
                TrainingService.setSessionStatus(userId, sessionId, "done", actual);
                done += 1;
            }
        }

        // ---------------------------------------------------------- Krafttraining (8 Wochen, Mo + Mi, Gewichte steigen)
        int strength = 0;
        String gymStart = Dates.addDays(Dates.startOfWeek(today), -49);
        for (int week = 0; week < 8; week++) {
            double p = week / 7.0;
            for (int day : new int[] {0, 2}) {
                String date = Dates.addDays(gymStart, week * 7L + day);
                if (date.compareTo(today) >= 0) continue;
                ArrayNode exercises = day == 0
                        ? Json.arrOf(demoExercise("Kniebeuge", 3, 8, 50 + Math.round(p * 4) * 2.5),
                                demoExercise("Bankdrücken", 3, 8, 40 + Math.round(p * 3) * 2.5),
                                demoExercise("Langhantelrudern", 3, 10, 35 + Math.round(p * 3) * 2.5))
                        : Json.arrOf(demoExercise("Kreuzheben", 3, 5, 70 + Math.round(p * 6) * 2.5),
                                demoExercise("Schulterdrücken", 3, 8, 25 + Math.round(p * 2) * 2.5),
                                demoExercise("Klimmzüge", 3, 5 + Math.round(p * 3), 0));
                WorkoutRepository.createWorkout(userId, Json.obj("date", date, "sport", "strength", "source", "manual",
                        "title", day == 0 ? "Gym: Beine & Drücken" : "Gym: Ziehen & Schultern", "durationMin", 50, "intensity", "mittel",
                        "exercises", exercises));
                strength++;
            }
        }

        // ---------------------------------------------------------- Ernährungstagebuch (14 Tage)
        ObjectNode catalog = LocalFoodProvider.catalog();
        Map<String, JsonNode> foodByRef = new HashMap<>();
        for (JsonNode f : catalog.get("foods")) foodByRef.put(f.get("ref").asText(), f);
        List<ObjectNode> days = new ArrayList<>();
        for (int i = 13; i >= 0; i -= 1) {
            String date = Dates.addDays(today, -i);
            ObjectNode t = NutritionService.targetsFor(userId, date);
            // Mal etwas unter, mal etwas über dem Ziel – wie im echten Leben
            days.add(Json.obj("date", date, "kcal", Math.round(t.get("kcal").asDouble() * (0.88 + random.getAsDouble() * 0.24)),
                    "protein", t.get("protein")));
        }
        ObjectNode generated = MealGenerator.generateMealPlan(days, "all", 4, List.of(), catalog, random);
        List<ObjectNode> entries = new ArrayList<>();
        for (JsonNode day : generated.get("days")) {
            String date = day.get("date").asText();
            for (JsonNode meal : day.get("meals")) {
                String mealType = meal.get("meal").asText();
                // Heute erst Frühstück und Mittagessen, damit die KCAL Battery noch etwas offen zeigt
                if (date.equals(today) && !List.of("breakfast", "lunch").contains(mealType)) continue;
                for (JsonNode item : meal.get("items")) {
                    JsonNode food = foodByRef.get(item.get("foodId").asText());
                    ObjectNode entry = Json.obj("date", date, "meal", mealType, "source", "food", "foodRef", food.get("ref"),
                            "name", food.get("name"), "grams", item.get("grams"), "per100", food.get("per100"));
                    entry.setAll(FoodService.nutrientsFor(food, item.get("grams").asDouble()));
                    entries.add(entry);
                }
            }
        }
        NutritionRepository.addLogEntries(userId, entries);

        // ---------------------------------------------------------- Getränke (7 Tage, heute erst der Morgen)
        int drinks = 0;
        for (int i = 6; i >= 0; i -= 1) {
            String date = Dates.addDays(today, -i);
            List<ObjectNode> day = new ArrayList<>(List.of(
                    Json.obj("kind", "coffee", "ml", 200, "caffeineMg", 90, "time", "07:30"),
                    Json.obj("kind", "water", "ml", 500, "caffeineMg", 0, "time", "07:45")));
            if (i > 0) {
                day.add(Json.obj("kind", "water", "ml", 500, "caffeineMg", 0, "time", "11:00"));
                day.add(Json.obj("kind", "tea", "ml", 250, "caffeineMg", 50, "time", "14:30"));
                day.add(Json.obj("kind", "water", "ml", 250 * (1 + Math.round(random.getAsDouble() * 3)), "caffeineMg", 0, "time", "18:30"));
                if (i % 3 == 0) day.add(Json.obj("kind", "espresso", "ml", 40, "caffeineMg", 80, "time", "16:00"));
            }
            for (ObjectNode d : day) DrinkRepository.add(userId, date, d);
            drinks += day.size();
        }

        // ---------------------------------------------------------- Essensplan für diese Woche
        MealPlanService.generateMealPlanForUser(userId, today, "all", 4, List.of(), p -> { }, new StreamSignal(), true);

        // ---------------------------------------------------------- Tages-Check-in (6 Wochen, passend zu den Körperdaten)
        ObjectNode checkin = InsightDemoData.seed(userId);

        return Json.obj(
                "metrics", metricCount,
                "plan", Json.obj("id", plan.get("id"), "title", plan.get("title"), "sessions", plan.get("sessions").size(), "done", done, "eventDate", eventDate),
                "foodLogEntries", entries.size(),
                "drinks", drinks,
                "strengthWorkouts", strength,
                "mealPlans", 1,
                "checkinAnswers", checkin.get("answers"));
    }

    private static ObjectNode demoExercise(String name, int sets, long reps, double kg) {
        ArrayNode list = Json.arr();
        for (int i = 0; i < sets; i++) list.add(Json.obj("reps", reps, "weightKg", kg));
        return Json.obj("name", name, "sets", list);
    }

    private static int upsert(long userId, String date, String type, double value, String source) {
        MetricRepository.upsertMetric(userId, date, type, value, source);
        return 1;
    }
}
