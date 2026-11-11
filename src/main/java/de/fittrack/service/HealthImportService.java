package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.WorkoutRepository;

import java.util.List;
import java.util.Map;

/**
 * Import von Apple-Health-Daten (Port von server/services/healthImport.js).
 *
 * Die große export.xml wird bereits im Browser gelesen und zu Tageswerten zusammengefasst.
 * Hier kommen nur noch die fertigen Werte an (Datenschutz + kleine Uploads).
 * Doppelte Importe sind unschädlich: Messwerte werden pro Tag ersetzt,
 * Trainings über einen Schlüssel aus Startzeit/Sportart/Dauer erkannt.
 */
public final class HealthImportService {

    private HealthImportService() {
    }

    /** Welche Plan-Sportarten ein importiertes Training erfüllen kann. */
    private static final Map<String, List<String>> MATCHING_SPORTS = Map.of(
            "run", List.of("run"),
            "bike", List.of("bike", "brick"),
            "swim", List.of("swim"),
            "strength", List.of("strength"),
            "mobility", List.of("mobility"),
            "walk", List.of("walk"));

    private static boolean finite(JsonNode v) {
        return v != null && v.isNumber() && Double.isFinite(v.doubleValue());
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isTextual() ? v.textValue() : null;
    }

    private static String slice(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Erlaubte Herkunft importierter Daten: Apple-Health-Export oder GPX-Datei einer Sportuhr. */
    public static final List<String> SOURCES = List.of("apple_health", "gpx");

    public static ObjectNode importHealthData(long userId, JsonNode metrics, JsonNode workouts) {
        return importHealthData(userId, metrics, workouts, "apple_health");
    }

    public static ObjectNode importHealthData(long userId, JsonNode metrics, JsonNode workouts, String source) {
        String sourceLabel = "gpx".equals(source) ? "GPX-Datei" : "Apple Health";
        long[] m = new long[4]; // inserted, updated, skipped, invalid
        long[] w = new long[3]; // inserted, duplicates, invalid
        long[] sessionsCompleted = {0};

        Database.transaction(() -> {
            for (JsonNode metric : metrics) {
                String type = text(metric, "type");
                JsonNode def = type == null ? null : Constants.METRIC_TYPES.get(type);
                String date = text(metric, "date");
                JsonNode value = metric.get("value");
                if (def == null || !Dates.isIsoDate(date) || !finite(value)
                        || value.doubleValue() < def.get("min").asDouble() || value.doubleValue() > def.get("max").asDouble()) {
                    m[3] += 1;
                    continue;
                }
                double rounded = def.get("decimals").asInt() == 0 ? Math.round(value.doubleValue()) : Js.round1(value.doubleValue());
                String result = MetricRepository.upsertMetric(userId, date, type, Json.num(rounded), source, true);
                switch (result) {
                    case "inserted" -> m[0] += 1;
                    case "updated" -> m[1] += 1;
                    default -> m[2] += 1;
                }
            }

            for (JsonNode workout : workouts) {
                String date = text(workout, "date");
                String sport = text(workout, "sport");
                JsonNode duration = workout.get("durationMin");
                if (!workout.isObject() || !Dates.isIsoDate(date) || sport == null || !Constants.SPORTS.has(sport) || !finite(duration)
                        || duration.doubleValue() <= 0 || duration.doubleValue() > 1440) {
                    w[2] += 1;
                    continue;
                }
                long minutes = Math.round(duration.doubleValue());
                String start = text(workout, "start");
                String keySource = (workout.has("start") && !workout.get("start").isNull() ? jsText(workout.get("start")) : date)
                        + "|" + sport + "|" + minutes;
                String importKey = Crypto.sha256Hex(keySource).substring(0, 32);
                JsonNode distance = workout.get("distanceKm");
                JsonNode kcal = workout.get("kcal");
                JsonNode avgHr = workout.get("avgHr");
                String name = text(workout, "name");
                ObjectNode entry = Json.obj(
                        "date", date,
                        "sport", sport,
                        "source", source,
                        "importKey", importKey,
                        "title", name != null ? slice(name, 80) : Constants.SPORTS.get(sport).asText(),
                        "start", start != null ? slice(start, 40) : null,
                        "durationMin", minutes,
                        "distanceKm", finite(distance) ? Js.round1(distance.doubleValue()) : null,
                        "kcal", finite(kcal) ? Math.round(kcal.doubleValue()) : null,
                        "avgHr", finite(avgHr) ? Math.round(avgHr.doubleValue()) : null);
                Long workoutId = WorkoutRepository.createWorkout(userId, entry);
                if (workoutId == null) {
                    w[1] += 1;
                    continue;
                }
                w[0] += 1;

                // Passt das Training zu einer offenen Einheit im Plan? Dann automatisch abhaken.
                ObjectNode session = PlanRepository.findOpenSession(userId, date, MATCHING_SPORTS.getOrDefault(sport, List.of(sport)));
                if (session != null) {
                    long sessionId = session.get("id").asLong();
                    WorkoutRepository.linkWorkoutToSession(userId, workoutId, sessionId);
                    PlanRepository.updateSession(userId, sessionId, Json.obj(
                            "status", "done",
                            "actual", Json.obj("durationMin", minutes,
                                    "distanceKm", finite(distance) ? Js.round1(distance.doubleValue()) : null,
                                    "source", sourceLabel)));
                    sessionsCompleted[0] += 1;
                }
            }
        });

        return Json.obj(
                "metrics", Json.obj("inserted", m[0], "updated", m[1], "skipped", m[2], "invalid", m[3]),
                "workouts", Json.obj("inserted", w[0], "duplicates", w[1], "invalid", w[2]),
                "sessionsCompleted", sessionsCompleted[0]);
    }

    /** `${value}` wie in JavaScript. */
    private static String jsText(JsonNode v) {
        if (v.isNumber()) return Js.numberToString(v.doubleValue());
        return v.asText();
    }
}
