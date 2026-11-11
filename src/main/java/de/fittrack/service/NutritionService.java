package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.WorkoutRepository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Ernährungslogik: Tagesziele, Tagesübersicht und KCAL Battery (Port von server/services/nutrition.js). */
public final class NutritionService {

    private NutritionService() {
    }

    /** Summe eines Feldes wie (Number(x[key]) || 0) in JavaScript. */
    static double sum(List<? extends JsonNode> items, String key) {
        double s = 0;
        for (JsonNode x : items) {
            double v = Calculations.number(x.get(key));
            s = s + (Double.isNaN(v) ? 0 : v);
        }
        return s;
    }

    /** Kalorienverbrauch eines Trainings: gemessener Wert, sonst Schätzung über MET. */
    public static double workoutKcal(JsonNode workout, double weightKg) {
        JsonNode kcal = workout.get("kcal");
        if (kcal != null && kcal.isNumber() && Double.isFinite(kcal.doubleValue()) && kcal.doubleValue() > 0) return kcal.doubleValue();
        double minutes = Calculations.number(workout.get("durationMin"));
        if (Double.isNaN(minutes) || minutes == 0) minutes = 0;
        return Calculations.estimateWorkoutKcal(Json.str(workout, "sport"), Calculations.intensityOf(workout), minutes, weightKg);
    }

    /** Trainingskalorien pro Tag in einem Zeitraum. */
    public static Map<String, Double> trainingKcalByDate(long userId, String from, String to, double weightKg) {
        Map<String, Double> map = new HashMap<>();
        for (ObjectNode w : WorkoutRepository.listWorkouts(userId, from, to)) {
            String date = w.get("date").asText();
            map.put(date, map.getOrDefault(date, 0.0) + workoutKcal(w, weightKg));
        }
        return map;
    }

    /** Tagesziel; trainingKcal = null: aus den Trainings des Tages berechnen. */
    public static ObjectNode targetsFor(long userId, String date, UserContext ctx, Double trainingKcal) {
        double training = trainingKcal != null ? trainingKcal
                : trainingKcalByDate(userId, date, date, ctx.weightKg()).getOrDefault(date, 0.0);
        return Calculations.nutritionTargets(ctx.weightKg(), ctx.heightCm(), ctx.age(), ctx.sex(), ctx.calcBasis(),
                ctx.activityLevel(), ctx.nutritionGoal(), training);
    }

    public static ObjectNode targetsFor(long userId, String date) {
        return targetsFor(userId, date, UserContext.of(userId, date), null);
    }

    public static ObjectNode totalsOf(List<? extends JsonNode> entries) {
        return Json.obj(
                "kcal", Math.round(sum(entries, "kcal")),
                "protein", Js.round1(sum(entries, "protein")),
                "carbs", Js.round1(sum(entries, "carbs")),
                "fat", Js.round1(sum(entries, "fat")));
    }

    /**
     * KCAL Battery: Zu Tagesbeginn ist die „Batterie“ voll (= Kalorienziel).
     * Jede Mahlzeit entlädt sie. Unter 0 % bedeutet: über dem Ziel gegessen.
     */
    public static ObjectNode battery(long targetKcal, long intakeKcal) {
        long remaining = targetKcal - intakeKcal;
        long percent = targetKcal > 0 ? Math.round(((double) remaining / targetKcal) * 100) : 0;
        String status = "ok";
        if (remaining < 0) status = "over";
        else if (percent > 40) status = "open";
        return Json.obj("target", targetKcal, "intake", intakeKcal, "remaining", remaining, "deviation", intakeKcal - targetKcal,
                "percent", percent, "status", status);
    }

    public static ObjectNode dayOverview(long userId, String date) {
        UserContext ctx = UserContext.of(userId, date);
        ObjectNode targets = targetsFor(userId, date, ctx, null);
        List<ObjectNode> entries = NutritionRepository.listLogEntries(userId, date);
        ObjectNode totals = totalsOf(entries);
        ArrayNode meals = Json.arr();
        for (String key : Constants.keys(Constants.MEALS)) {
            List<ObjectNode> items = new ArrayList<>();
            for (ObjectNode e : entries) if (key.equals(Json.str(e, "meal"))) items.add(e);
            meals.add(Json.obj("key", key, "label", Constants.MEALS.get(key).asText(), "items", Json.arr(items), "totals", totalsOf(items)));
        }
        return Json.obj("date", date, "targets", targets, "totals", totals, "meals", meals,
                "battery", battery(targets.get("kcal").asLong(), totals.get("kcal").asLong()));
    }

    /**
     * Wochenübersicht. Tage ohne Einträge zählen nicht in die Bilanz,
     * sonst sähe ein vergessener Tag wie ein riesiges Defizit aus.
     */
    public static ObjectNode weekOverview(long userId, String weekStart) {
        String weekEnd = Dates.addDays(weekStart, 6);
        String today = Dates.todayIso();
        UserContext ctx = UserContext.of(userId, weekEnd.compareTo(today) < 0 ? weekEnd : today);
        Map<String, Double> trainingMap = trainingKcalByDate(userId, weekStart, weekEnd, ctx.weightKg());
        List<ObjectNode> entries = NutritionRepository.listLogEntries(userId, weekStart, weekEnd);

        ArrayNode days = Json.arr();
        long loggedDays = 0;
        long target = 0;
        long intakeSum = 0;
        long balance = 0;
        for (String date : Dates.dateRange(weekStart, weekEnd)) {
            List<ObjectNode> dayEntries = new ArrayList<>();
            for (ObjectNode e : entries) if (date.equals(Json.str(e, "date"))) dayEntries.add(e);
            ObjectNode targets = targetsFor(userId, date, ctx, trainingMap.getOrDefault(date, 0.0));
            long dayTarget = targets.get("kcal").asLong();
            long intake = Math.round(sum(dayEntries, "kcal"));
            boolean logged = !dayEntries.isEmpty();
            boolean future = date.compareTo(today) > 0;
            days.add(Json.obj(
                    "date", date,
                    "target", dayTarget,
                    "intake", intake,
                    "logged", logged,
                    "future", future,
                    "deviation", logged ? intake - dayTarget : null,
                    "protein", Js.round1(sum(dayEntries, "protein"))));
            if (logged && !future) {
                loggedDays++;
                target += dayTarget;
                intakeSum += intake;
                balance += intake - dayTarget;
            }
        }
        ObjectNode summary = Json.obj(
                "loggedDays", loggedDays,
                "target", target,
                "intake", intakeSum,
                "balance", balance,
                "averageDeviation", loggedDays > 0 ? Math.round((double) balance / loggedDays) : 0,
                // 7.700 kcal ≈ 1 kg Körperfett (Faustregel)
                "estimatedWeightChangeKg", Js.round1(balance / 7700.0));
        return Json.obj("weekStart", weekStart, "weekEnd", weekEnd, "days", days, "summary", summary);
    }
}
