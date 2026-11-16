package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.SettingsRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Sammelt alle Daten für das Dashboard in einer Anfrage (Port von server/services/dashboard.js). */
public final class DashboardService {

    private DashboardService() {
    }

    private static ObjectNode compactSession(JsonNode s) {
        return Analytics.pick(s, "id", "planId", "date", "sport", "status", "title", "durationMin", "distanceKm", "intensity", "kcalEstimate");
    }

    private static double minutes(JsonNode v) {
        double d = Calculations.number(v);
        return Double.isNaN(d) ? Double.NaN : d;
    }

    /** Trinken heute fürs Widget (ohne die Liste der Einträge). */
    private static ObjectNode drinksCompact(long userId, String date) {
        ObjectNode d = DrinkService.day(userId, date);
        return Analytics.pick(d, "goalMl", "totalMl", "percent", "caffeineMg", "caffeineLimitMg", "caffeineAtBedtimeMg", "bedtime", "hints");
    }

    public static ObjectNode dashboardData(long userId, String date) {
        UserContext ctx = UserContext.of(userId, date);
        String weekStart = Dates.startOfWeek(date);
        List<ObjectNode> weekSessions = PlanRepository.sessionsInRange(userId, weekStart, Dates.addDays(weekStart, 6));
        List<ObjectNode> done = new ArrayList<>();
        for (ObjectNode s : weekSessions) if ("done".equals(Json.str(s, "status"))) done.add(s);

        List<ObjectNode> activePlans = new ArrayList<>();
        for (ObjectNode p : PlanRepository.listPlans(userId)) if ("active".equals(Json.str(p, "status"))) activePlans.add(p);
        ObjectNode goalPlan = activePlans.stream()
                .filter(p -> Json.str(p, "eventDate") != null && Json.str(p, "eventDate").compareTo(date) >= 0)
                .sorted(Comparator.comparing(p -> Json.str(p, "eventDate")))
                .findFirst().orElse(null);

        ObjectNode today = NutritionService.dayOverview(userId, date);
        ObjectNode body = Analytics.bodySummary(userId, date, 30);

        ObjectNode energy = Analytics.computeEnergy(userId, date);
        ObjectNode load = Analytics.trainingLoadTrend(userId, date, 28);
        ObjectNode briefing = BriefingService.forDashboard(userId, date, energy, load);
        energy.set("history", Analytics.energyHistory(userId, date, 7));

        ArrayNode todaySessions = Json.arr();
        double minutesPlanned = 0;
        for (ObjectNode s : weekSessions) {
            if (date.equals(Json.str(s, "date"))) todaySessions.add(compactSession(s));
            minutesPlanned = minutesPlanned + minutes(s.get("durationMin"));
        }
        double minutesDone = 0;
        for (ObjectNode s : done) {
            JsonNode actual = s.get("actual");
            JsonNode actualMin = actual != null && actual.isObject() ? actual.get("durationMin") : null;
            minutesDone = minutesDone + (actualMin != null && !actualMin.isNull() ? minutes(actualMin) : minutes(s.get("durationMin")));
        }
        ArrayNode upcoming = Json.arr();
        for (ObjectNode s : PlanRepository.sessionsInRange(userId, Dates.addDays(date, 1), Dates.addDays(date, 21))) {
            if ("planned".equals(Json.str(s, "status")) && upcoming.size() < 3) upcoming.add(compactSession(s));
        }
        ArrayNode weekCompact = Json.arr();
        for (ObjectNode s : weekSessions) weekCompact.add(compactSession(s));

        ObjectNode goal = null;
        if (goalPlan != null) {
            long sessionCount = goalPlan.get("sessionCount").asLong();
            long doneCount = goalPlan.get("doneCount").asLong();
            goal = Json.obj(
                    "planId", goalPlan.get("id"),
                    "title", goalPlan.get("title"),
                    "goalType", goalPlan.get("goalType"),
                    "eventDate", goalPlan.get("eventDate"),
                    "daysLeft", Dates.diffDays(date, Json.str(goalPlan, "eventDate")),
                    "progress", sessionCount > 0 ? (double) doneCount / sessionCount : 0,
                    "doneCount", doneCount,
                    "sessionCount", sessionCount,
                    "prediction", Analytics.racePrediction(userId, date, Json.str(goalPlan, "goalType")));
        }

        return Json.obj(
                "date", date,
                "user", Analytics.pick(ctx.profile(), "name"),
                "layout", SettingsRepository.getDashboardLayout(userId),
                "energy", energy,
                "nutrition", Json.obj(
                        "today", Json.obj("battery", today.get("battery"), "totals", today.get("totals"), "targets", today.get("targets")),
                        "week", NutritionService.weekOverview(userId, weekStart)),
                "training", Json.obj(
                        "today", todaySessions,
                        "upcoming", upcoming,
                        "week", Json.obj(
                                "start", weekStart,
                                "planned", weekSessions.size(),
                                "done", done.size(),
                                "minutesPlanned", minutesPlanned,
                                "minutesDone", minutesDone,
                                "sessions", weekCompact),
                        "goal", goal,
                        "activePlans", activePlans.size()),
                "body", Json.obj("bmi", body.get("bmi"), "weightKg", body.get("weightKg"), "metrics", body.get("metrics"),
                        "weightForecast", Analytics.weightForecast(userId, date, ctx)),
                "drinks", drinksCompact(userId, date),
                "checkin", InsightService.compact(userId, date),
                "connect", ConnectService.compact(userId, date),
                "fitnessAge", Analytics.computeFitnessAge(userId, date),
                "briefing", briefing,
                "load", load);
    }
}
