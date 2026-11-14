package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.WorkoutRepository;
import de.fittrack.service.Analytics;
import de.fittrack.service.Calculations;
import de.fittrack.service.DrinkService;
import de.fittrack.service.NutritionService;
import de.fittrack.service.StrengthService;
import de.fittrack.service.UserContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Werkzeuge (Tools), mit denen der KI-Coach Daten des Nutzers abfragen kann (Port von chatTools.js).
 *
 * Sicherheit:
 * - Nur lesend. Der Coach kann nichts ändern oder löschen.
 * - Die Nutzer-ID setzt der Server; die KI kann keine fremden Daten anfordern.
 * - Eingaben der KI werden geprüft wie Eingaben aus dem Browser.
 * - Ergebnisse sind kompakt (Zusammenfassungen statt Rohdaten), das spart Tokens.
 */
public final class ChatTools {

    private ChatTools() {
    }

    private static ObjectNode dateProp(String description) {
        return Json.obj("type", "string", "format", "date", "description", description);
    }

    private static ObjectNode noInput() {
        return Json.obj("type", "object", "properties", Json.obj(), "additionalProperties", false);
    }

    private static ObjectNode tool(String name, String description, ObjectNode inputSchema) {
        return Json.obj("name", name, "description", description, "input_schema", inputSchema);
    }

    /** Definitionen der Tools wie im Original ({ name, description, input_schema }). */
    public static final List<ObjectNode> CHAT_TOOLS = List.of(
            tool("get_profile_overview",
                    "Profil und Tagesziele: Alter, Geschlecht, Größe, aktuelles Gewicht, BMI, Alltagsaktivität, Ernährungsziel und die Kalorien-/Makroziele für heute. Nutze dies, wenn Grunddaten oder Ziele für die Antwort wichtig sind.",
                    noInput()),
            tool("get_body_metrics",
                    "Verlauf einer Körpermessgröße (z. B. Gewicht, Ruhepuls, HRV, VO2max, Schlaf, Schritte) mit Kennzahlen und Messpunkten. Nutze dies für Fragen zu Entwicklung, Trends oder aktuellen Werten.",
                    Json.obj("type", "object",
                            "properties", Json.obj(
                                    "metric", Json.obj("type", "string", "enum", Json.arr(Constants.keys(Constants.METRIC_TYPES)), "description", "Messgröße"),
                                    "days", Json.obj("type", "integer", "description", "Zeitraum in Tagen bis heute (7–365), Standard 30")),
                            "required", Json.arrOf("metric"),
                            "additionalProperties", false)),
            tool("get_energy_level",
                    "Energielevel (0–100) eines Tages mit Bestandteilen, Trainingsempfehlung (wie viele Minuten locker/mittel/hart möglich sind), Abgleich mit dem geplanten Training und Verlauf der letzten 7 Tage. Nutze dies für Fragen zu Erholung, Müdigkeit und „wie viel kann ich heute trainieren“.",
                    Json.obj("type", "object", "properties", Json.obj("date", dateProp("Tag (Standard: heute)")), "additionalProperties", false)),
            tool("get_fitness_age",
                    "Fitnessalter (Körperalter laut VO2max) im Vergleich zum tatsächlichen Alter, mit Einstufung und Quelle.",
                    noInput()),
            tool("get_training_plans",
                    "Alle Trainingspläne mit Ziel, Zeitraum, Wettkampftermin und Fortschritt (erledigte Einheiten).",
                    noInput()),
            tool("get_training_sessions",
                    "Geplante Einheiten aktiver Pläne in einem Zeitraum (höchstens 60 Tage), inkl. Status geplant/erledigt/ausgelassen.",
                    Json.obj("type", "object", "properties", Json.obj("from", dateProp("Startdatum"), "to", dateProp("Enddatum")),
                            "required", Json.arrOf("from", "to"), "additionalProperties", false)),
            tool("get_workouts",
                    "Absolvierte Trainings (manuell, aus dem Plan oder aus Apple Health) in einem Zeitraum (höchstens 120 Tage) mit Summen je Sportart; bei Krafttraining mit Übungen, Sätzen, Wiederholungen und Gewicht.",
                    Json.obj("type", "object", "properties", Json.obj("from", dateProp("Startdatum"), "to", dateProp("Enddatum")),
                            "required", Json.arrOf("from", "to"), "additionalProperties", false)),
            tool("get_nutrition_day",
                    "Ernährungstagebuch eines Tages: Tagesziel, gegessene Kalorien und Makros, KCAL Battery, Mahlzeiten mit Lebensmitteln sowie Getränke (Menge, Trinkziel, Koffein).",
                    Json.obj("type", "object", "properties", Json.obj("date", dateProp("Tag (Standard: heute)")), "additionalProperties", false)),
            tool("get_nutrition_week",
                    "Wochenübersicht Ernährung: Kalorien gegessen vs. Ziel pro Tag, Wochenbilanz und geschätzte Gewichtsänderung.",
                    Json.obj("type", "object", "properties", Json.obj("week_start", dateProp("Ein Tag in der gewünschten Woche (Standard: aktuelle Woche)")),
                            "additionalProperties", false)));

    /** Kurze Statusmeldungen für die Oberfläche, während ein Tool läuft. */
    public static final Map<String, String> TOOL_STATUS = Map.of(
            "get_profile_overview", "Liest Profil und Tagesziele …",
            "get_body_metrics", "Liest Körperdaten …",
            "get_energy_level", "Berechnet Energielevel …",
            "get_fitness_age", "Berechnet Fitnessalter …",
            "get_training_plans", "Liest Trainingspläne …",
            "get_training_sessions", "Liest geplante Einheiten …",
            "get_workouts", "Liest absolvierte Trainings …",
            "get_nutrition_day", "Liest Ernährungstagebuch …",
            "get_nutrition_week", "Liest Wochenbilanz …",
            CoachActions.TOOL_NAME, "Bereitet einen Vorschlag vor …");

    /** Fehler eines Tools (geht als is_error an die KI zurück). */
    public static final class ToolException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ToolException(String message) {
            super(message);
        }
    }

    private static Double round1(Double x) {
        return x == null ? null : Js.round1(x);
    }

    private static double avg(List<Double> xs) {
        double s = 0;
        for (double x : xs) s = s + x;
        return s / xs.size();
    }

    /** Höchstens max Punkte, gleichmäßig verteilt (letzter Punkt immer dabei). */
    static ArrayNode downsample(List<ArrayNode> points, int max) {
        if (points.size() <= max) return Json.arr(points);
        double step = (points.size() - 1) / (double) (max - 1);
        ArrayNode out = Json.arr();
        for (int i = 0; i < max; i++) out.add(points.get((int) Math.round(i * step)));
        return out;
    }

    private record Range(String from, String to) {
    }

    private static Range range(JsonNode input, int maxDays) {
        String from = Validate.isoDate(input.get("from"), "Startdatum");
        String to = Validate.date(input.get("to"), "Enddatum").notBefore(from).get();
        if (Dates.diffDays(from, to) > maxDays) throw new ToolException("Zeitraum zu lang (höchstens " + maxDays + " Tage).");
        return new Range(from, to);
    }

    @FunctionalInterface
    private interface Handler {
        JsonNode run(long userId, JsonNode input, String today);
    }

    private static final Map<String, Handler> HANDLERS = new LinkedHashMap<>();

    static {
        HANDLERS.put("get_profile_overview", (userId, input, today) -> {
            UserContext ctx = UserContext.of(userId, today);
            ObjectNode t = NutritionService.targetsFor(userId, today, ctx, null);
            return Json.obj(
                    "today", today,
                    "age", ctx.age(),
                    "sex", Constants.text(Constants.SEXES, ctx.sex()),
                    "heightCm", ctx.heightCm(),
                    "weightKg", ctx.weightKg(),
                    "bmi", Calculations.bmi(ctx.weightKg(), ctx.heightCm()),
                    "activityLevel", Constants.label(Constants.ACTIVITY_LEVELS, ctx.activityLevel()),
                    "nutritionGoal", Constants.label(Constants.NUTRITION_GOALS, ctx.nutritionGoal()),
                    "targetsToday", Json.obj("kcal", t.get("kcal"), "proteinG", t.get("protein"), "carbsG", t.get("carbs"), "fatG", t.get("fat"),
                            "trainingKcal", t.get("breakdown").get("training")));
        });

        HANDLERS.put("get_body_metrics", (userId, input, today) -> {
            String metric = Validate.oneOf(input.get("metric"), "Messgröße", Constants.METRIC_TYPES);
            JsonNode daysValue = input.get("days");
            int days = Validate.integer(daysValue == null || daysValue.isNull() ? IntNode.valueOf(30) : daysValue, "Zeitraum", 7, 365);
            JsonNode def = Constants.METRIC_TYPES.get(metric);
            List<ObjectNode> series = MetricRepository.listMetrics(userId, metric, Dates.addDays(today, -(days - 1)), today);
            if (series.isEmpty()) {
                return Json.obj("metric", def.get("label"), "unit", def.get("unit"), "days", days, "count", 0, "note", "Keine Messwerte in diesem Zeitraum.");
            }
            List<Double> values = new ArrayList<>();
            List<Double> last7 = new ArrayList<>();
            List<Double> prev7 = new ArrayList<>();
            List<ArrayNode> points = new ArrayList<>();
            for (ObjectNode p : series) {
                double v = p.get("value").asDouble();
                String d = p.get("date").asText();
                values.add(v);
                if (d.compareTo(Dates.addDays(today, -7)) > 0) last7.add(v);
                if (d.compareTo(Dates.addDays(today, -7)) <= 0 && d.compareTo(Dates.addDays(today, -14)) > 0) prev7.add(v);
                points.add(Json.arrOf(d, p.get("value")));
            }
            ObjectNode first = series.get(0);
            ObjectNode latest = series.get(series.size() - 1);
            return Json.obj(
                    "metric", def.get("label"),
                    "unit", def.get("unit"),
                    "days", days,
                    "count", series.size(),
                    "latest", Json.obj("date", latest.get("date"), "value", latest.get("value")),
                    "first", Json.obj("date", first.get("date"), "value", first.get("value")),
                    "change", round1(latest.get("value").asDouble() - first.get("value").asDouble()),
                    "min", values.stream().mapToDouble(Double::doubleValue).min().orElse(0),
                    "max", values.stream().mapToDouble(Double::doubleValue).max().orElse(0),
                    "average", round1(avg(values)),
                    "average7Days", last7.isEmpty() ? null : round1(avg(last7)),
                    "changeVsPreviousWeek", !last7.isEmpty() && !prev7.isEmpty() ? round1(avg(last7) - avg(prev7)) : null,
                    "points", downsample(points, 40));
        });

        HANDLERS.put("get_energy_level", (userId, input, today) -> {
            String date = Validate.date(input.get("date"), "Tag").optional().notAfter(today).get();
            if (date == null) date = today;
            ObjectNode e = Analytics.computeEnergy(userId, date);
            ArrayNode components = Json.arr();
            for (JsonNode c : e.get("components")) {
                components.add(Json.obj("factor", c.get("label"), "points", c.get("points"), "measured", c.get("hasData")));
            }
            JsonNode rec = e.get("recommendation");
            ArrayNode last7 = Json.arr();
            for (JsonNode h : Analytics.energyHistory(userId, date, 7)) last7.add(Json.arrOf(h.get("date"), h.get("value")));
            return Json.obj(
                    "date", date,
                    "energy", e.get("current"),
                    "morning", e.get("morning"),
                    "label", e.get("label"),
                    "components", components,
                    "recommendation", Json.obj("summary", rec.get("summary"), "maxIntensity", rec.get("maxIntensity"), "minutesPossible", rec.get("minutes")),
                    "plannedToday", Json.obj("check", e.get("planCheck").get("text"), "sessions", e.get("planCheck").get("sessions")),
                    "last7Days", last7);
        });

        HANDLERS.put("get_fitness_age", (userId, input, today) -> Analytics.computeFitnessAge(userId, today));

        HANDLERS.put("get_training_plans", (userId, input, today) -> {
            ArrayNode out = Json.arr();
            for (ObjectNode p : PlanRepository.listPlans(userId)) {
                String goal = Constants.label(Constants.TRAINING_GOALS, Json.str(p, "goalType"));
                out.add(Json.obj(
                        "title", p.get("title"),
                        "goal", goal != null ? goal : "Eigener Plan",
                        "status", "active".equals(Json.str(p, "status")) ? "aktiv" : "archiviert",
                        "start", p.get("startDate"),
                        "end", p.get("endDate"),
                        "eventDate", p.get("eventDate"),
                        "sessionsDone", p.get("doneCount"),
                        "sessionsTotal", p.get("sessionCount")));
            }
            return out;
        });

        HANDLERS.put("get_training_sessions", (userId, input, today) -> {
            Range r = range(input, 60);
            Map<String, String> status = Map.of("planned", "geplant", "done", "erledigt", "skipped", "ausgelassen");
            ArrayNode out = Json.arr();
            for (ObjectNode s : PlanRepository.sessionsInRange(userId, r.from(), r.to())) {
                String sport = Json.str(s, "sport");
                String sportLabel = Constants.text(Constants.SPORTS, sport);
                JsonNode distance = s.get("distanceKm");
                out.add(Json.obj(
                        "id", s.get("id"),
                        "date", s.get("date"),
                        "title", s.get("title"),
                        "sport", sportLabel != null ? sportLabel : sport,
                        "status", status.get(Json.str(s, "status")),
                        "durationMin", s.get("durationMin"),
                        "distanceKm", distance == null || distance.isNull() ? null : distance,
                        "intensity", Constants.label(Constants.INTENSITIES, Json.str(s, "intensity"))));
            }
            return out;
        });

        HANDLERS.put("get_workouts", (userId, input, today) -> {
            Range r = range(input, 120);
            UserContext ctx = UserContext.of(userId, today);
            List<ObjectNode> list = WorkoutRepository.listWorkouts(userId, r.from(), r.to());
            ObjectNode bySport = Json.obj();
            for (ObjectNode w : list) {
                String sport = Json.str(w, "sport");
                String key = Constants.text(Constants.SPORTS, sport);
                if (key == null) key = sport;
                ObjectNode entry = (ObjectNode) bySport.get(key);
                if (entry == null) {
                    entry = Json.obj("count", 0, "minutes", 0, "km", 0);
                    bySport.set(key, entry);
                }
                entry.put("count", entry.get("count").asLong() + 1);
                entry.set("minutes", Json.num(entry.get("minutes").asDouble() + Json.dbl(w, "durationMin", 0)));
                entry.set("km", Json.num(Js.round1(entry.get("km").asDouble() + Json.dbl(w, "distanceKm", 0))));
            }
            Map<String, String> sources = Map.of("manual", "manuell", "plan", "Plan", "apple_health", "Apple Health", "gpx", "GPX-Datei");
            ArrayNode workouts = Json.arr();
            for (ObjectNode w : list.subList(Math.max(0, list.size() - 40), list.size())) {
                String sport = Json.str(w, "sport");
                String sportLabel = Constants.text(Constants.SPORTS, sport);
                JsonNode distance = w.get("distanceKm");
                workouts.add(Json.obj(
                        "date", w.get("date"),
                        "sport", sportLabel != null ? sportLabel : sport,
                        "title", w.get("title"),
                        "durationMin", w.get("durationMin"),
                        "distanceKm", distance == null || distance.isNull() ? null : distance,
                        "kcal", NutritionService.workoutKcal(w, ctx.weightKg()),
                        "source", sources.get(Json.str(w, "source"))));
                JsonNode exercises = w.get("exercises");
                if (exercises != null && exercises.isArray() && !exercises.isEmpty()) {
                    ArrayNode lines = Json.arr();
                    for (JsonNode e : exercises) lines.add(StrengthService.describe(e));
                    ((ObjectNode) workouts.get(workouts.size() - 1)).set("exercises", lines);
                }
            }
            return Json.obj("from", r.from(), "to", r.to(), "count", list.size(), "bySport", bySport, "workouts", workouts);
        });

        HANDLERS.put("get_nutrition_day", (userId, input, today) -> {
            String date = Validate.date(input.get("date"), "Tag").optional().notAfter(today).get();
            if (date == null) date = today;
            ObjectNode d = NutritionService.dayOverview(userId, date);
            ArrayNode meals = Json.arr();
            for (JsonNode m : d.get("meals")) {
                ArrayNode items = Json.arr();
                for (JsonNode it : m.get("items")) {
                    JsonNode grams = it.get("grams");
                    String g = Json.truthy(grams) ? " " + Math.round(grams.asDouble()) + " g" : "";
                    items.add(Js.text(it.get("name")) + g + " (" + Js.text(it.get("kcal")) + " kcal)");
                }
                meals.add(Json.obj("meal", m.get("label"), "kcal", m.get("totals").get("kcal"), "items", items));
            }
            JsonNode t = d.get("targets");
            JsonNode e = d.get("totals");
            return Json.obj(
                    "date", date,
                    "target", Json.obj("kcal", t.get("kcal"), "proteinG", t.get("protein"), "carbsG", t.get("carbs"), "fatG", t.get("fat")),
                    "eaten", Json.obj("kcal", e.get("kcal"), "proteinG", e.get("protein"), "carbsG", e.get("carbs"), "fatG", e.get("fat")),
                    "kcalBattery", Json.obj("remainingKcal", d.get("battery").get("remaining"), "percentLeft", d.get("battery").get("percent")),
                    "meals", meals,
                    "drinks", drinksFor(userId, date));
        });

        HANDLERS.put("get_nutrition_week", (userId, input, today) -> {
            String day = Validate.isoDateOpt(input.get("week_start"), "Woche");
            if (day == null) day = today;
            ObjectNode w = NutritionService.weekOverview(userId, Dates.startOfWeek(day));
            ArrayNode days = Json.arr();
            for (JsonNode d : w.get("days")) {
                days.add(Json.obj("date", d.get("date"), "targetKcal", d.get("target"),
                        "eatenKcal", d.get("logged").asBoolean() ? d.get("intake") : null,
                        "deviation", d.get("deviation"), "proteinG", d.get("protein")));
            }
            JsonNode s = w.get("summary");
            return Json.obj("weekStart", w.get("weekStart"), "weekEnd", w.get("weekEnd"), "days", days,
                    "summary", Json.obj("loggedDays", s.get("loggedDays"), "balanceKcal", s.get("balance"),
                            "averageDeviationKcal", s.get("averageDeviation"), "estimatedWeightChangeKg", s.get("estimatedWeightChangeKg")));
        });
    }

    /** Getränke eines Tages für den Coach: Menge, Ziel und Koffein. */
    private static ObjectNode drinksFor(long userId, String date) {
        ObjectNode d = DrinkService.day(userId, date);
        ArrayNode list = Json.arr();
        for (JsonNode e : d.get("entries")) {
            list.add((Json.str(e, "time") != null ? Json.str(e, "time") + " " : "") + Js.text(e.get("label")) + " " + e.get("ml").asInt() + " ml"
                    + (e.get("caffeineMg").asInt() > 0 ? " (" + e.get("caffeineMg").asInt() + " mg Koffein)" : ""));
        }
        return Json.obj("totalMl", d.get("totalMl"), "goalMl", d.get("goalMl"), "caffeineMg", d.get("caffeineMg"),
                "caffeineAtBedtimeMg", d.get("caffeineAtBedtimeMg"), "entries", list);
    }

    /** Führt ein Tool für den angemeldeten Nutzer aus. Wirft bei ungültiger Eingabe. */
    public static JsonNode executeChatTool(long userId, String name, JsonNode input, String today) {
        Handler handler = HANDLERS.get(name);
        if (handler == null) throw new ToolException("Unbekanntes Werkzeug: " + name);
        return handler.run(userId, input != null && input.isObject() ? input : Json.obj(), today);
    }
}
