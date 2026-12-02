package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.WorkoutRepository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Krafttraining mit Übungen, Sätzen, Wiederholungen und Gewicht.
 *
 * Die Übungen liegen verschlüsselt im Training selbst (Feld exercises), eine eigene Tabelle braucht es nicht:
 * [{ name: "Kniebeuge", sets: [{ reps: 8, weightKg: 60 }, …] }, …]. Gewicht 0 = mit Körpergewicht.
 *
 * Für den Fortschritt rechnet FitTrack je Übung das geschätzte Maximalgewicht für eine Wiederholung (1RM) nach
 * Epley: Gewicht × (1 + Wiederholungen / 30). Die Formel ist nur bis etwa 12 Wiederholungen aussagekräftig;
 * Sätze mit mehr Wiederholungen zählen deshalb nur zum Volumen.
 */
public final class StrengthService {

    public static final int MAX_EXERCISES = 15;
    public static final int MAX_SETS = 20;
    /** Bis zu so vielen Wiederholungen fließt ein Satz in das geschätzte 1RM ein. */
    public static final int E1RM_MAX_REPS = 12;
    /** So weit reicht der Verlauf zurück. */
    static final int HISTORY_DAYS = 365;

    /** Vorschläge für die Eingabe; eigene Namen sind ebenso erlaubt. */
    public static final List<String> SUGGESTIONS = List.of(
            "Kniebeuge", "Kreuzheben", "Rumänisches Kreuzheben", "Bankdrücken", "Schrägbankdrücken", "Kurzhantel-Bankdrücken",
            "Schulterdrücken", "Langhantelrudern", "Kurzhantelrudern", "Rudern am Kabel", "Klimmzüge", "Latziehen", "Liegestütze",
            "Dips", "Ausfallschritte", "Bulgarian Split Squat", "Beinpresse", "Hip Thrust", "Glute Bridge", "Beinbeuger",
            "Beinstrecker", "Wadenheben", "Seitheben", "Face Pulls", "Bizepscurls", "Trizepsdrücken", "Kettlebell Swings");

    private StrengthService() {
    }

    /** Übungen aus einer Anfrage prüfen und vereinheitlichen. Fehlt das Feld, kommt eine leere Liste zurück. */
    public static ArrayNode parseExercises(JsonNode raw) {
        ArrayNode out = Json.arr();
        for (JsonNode e : Validate.array(raw, "Übungen", MAX_EXERCISES, true)) {
            if (!(e instanceof ObjectNode)) throw HttpError.badRequest("Eine Übung ist ungültig.");
            String name = Validate.text(e.get("name"), "Name der Übung").length(1, 60).get().replaceAll("\\s+", " ");
            ArrayNode sets = Json.arr();
            for (JsonNode s : Validate.array(e.get("sets"), "Sätze von „" + name + "“", MAX_SETS, false)) {
                if (!(s instanceof ObjectNode)) throw HttpError.badRequest("Ein Satz von „" + name + "“ ist ungültig.");
                int reps = Validate.integer(s.get("reps"), "Wiederholungen (" + name + ")", 1, 100);
                JsonNode w = s.get("weightKg");
                double weight = w == null || w.isNull() ? 0 : Validate.number(w, "Gewicht (" + name + ")", 0, 500);
                sets.add(Json.obj("reps", reps, "weightKg", Math.round(weight * 100) / 100.0));
            }
            if (sets.isEmpty()) throw HttpError.badRequest("„" + name + "“ braucht mindestens einen Satz.");
            out.add(Json.obj("name", name, "sets", sets));
        }
        return out;
    }

    /** Geschätztes 1RM eines Satzes nach Epley oder 0 (Körpergewicht, zu viele Wiederholungen). */
    public static double e1rm(int reps, double weightKg) {
        if (weightKg <= 0 || reps < 1 || reps > E1RM_MAX_REPS) return 0;
        return reps == 1 ? weightKg : weightKg * (1 + reps / 30.0);
    }

    /** Sätze und Volumen (Wiederholungen × Gewicht) über alle Übungen eines Trainings. */
    public static ObjectNode summary(JsonNode exercises) {
        int sets = 0;
        double volume = 0;
        int count = 0;
        if (exercises != null && exercises.isArray()) {
            for (JsonNode e : exercises) {
                count++;
                for (JsonNode s : e.path("sets")) {
                    sets++;
                    volume += s.path("reps").asInt() * s.path("weightKg").asDouble();
                }
            }
        }
        return Json.obj("exercises", count, "sets", sets, "volumeKg", Math.round(volume));
    }

    /** Kurzform für den KI-Coach, z. B. „Kniebeuge: 3 × 8 × 60 kg“ oder „Klimmzüge: 8, 7, 6 Wdh.“. */
    public static String describe(JsonNode exercise) {
        List<String> parts = new ArrayList<>();
        JsonNode sets = exercise.path("sets");
        boolean uniform = sets.size() > 1;
        for (JsonNode s : sets) {
            if (s.path("reps").asInt() != sets.get(0).path("reps").asInt() || s.path("weightKg").asDouble() != sets.get(0).path("weightKg").asDouble()) {
                uniform = false;
            }
        }
        if (uniform) {
            JsonNode s = sets.get(0);
            return exercise.path("name").asText() + ": " + sets.size() + " × " + s.path("reps").asInt() + weightText(s.path("weightKg").asDouble(), " × ");
        }
        for (JsonNode s : sets) parts.add(s.path("reps").asInt() + weightText(s.path("weightKg").asDouble(), " × "));
        return exercise.path("name").asText() + ": " + String.join(", ", parts);
    }

    private static String weightText(double kg, String prefix) {
        return kg > 0 ? prefix + Js.text(Json.num(kg)) + " kg" : " (Körpergewicht)";
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    /**
     * Fortschritt je Übung: zuletzt gemachte Sätze (als Vorgabe für das nächste Mal), Bestwerte und Verlauf.
     * Sortiert nach dem letzten Training, die zuletzt gemachte Übung zuerst.
     */
    public static ObjectNode overview(long userId) {
        String today = Dates.todayIso();
        Map<String, ObjectNode> byKey = new LinkedHashMap<>();
        for (ObjectNode w : WorkoutRepository.listWorkouts(userId, Dates.addDays(today, -HISTORY_DAYS), today)) {
            JsonNode exercises = w.get("exercises");
            if (exercises == null || !exercises.isArray()) continue;
            String date = w.get("date").asText();
            for (JsonNode e : exercises) {
                String name = e.path("name").asText();
                ObjectNode ex = byKey.computeIfAbsent(key(name), k -> Json.obj("name", name, "sessions", 0, "history", Json.arr(),
                        "best", Json.obj("e1rmKg", 0, "date", null), "heaviest", Json.obj("weightKg", 0, "reps", 0, "date", null)));
                double top = 0;
                double best = 0;
                double volume = 0;
                int reps = 0;
                for (JsonNode s : e.path("sets")) {
                    int r = s.path("reps").asInt();
                    double kg = s.path("weightKg").asDouble();
                    top = Math.max(top, kg);
                    best = Math.max(best, e1rm(r, kg));
                    volume += r * kg;
                    reps += r;
                    ObjectNode heaviest = (ObjectNode) ex.get("heaviest");
                    if (kg > heaviest.get("weightKg").asDouble() || (kg == heaviest.get("weightKg").asDouble() && kg > 0 && r > heaviest.get("reps").asInt())) {
                        heaviest.set("weightKg", Json.num(kg));
                        heaviest.put("reps", r);
                        heaviest.put("date", date);
                    }
                }
                // Listen sind nach Datum sortiert: der letzte Eintrag ist der neueste, sein Name gilt
                ex.put("name", name);
                ex.put("sessions", ex.get("sessions").asInt() + 1);
                ex.put("lastDate", date);
                ex.set("lastSets", e.path("sets").deepCopy());
                ObjectNode bestNode = (ObjectNode) ex.get("best");
                if (best > bestNode.get("e1rmKg").asDouble()) {
                    bestNode.set("e1rmKg", Json.num(Js.round1(best)));
                    bestNode.put("date", date);
                }
                ((ArrayNode) ex.get("history")).add(Json.obj("date", date, "topWeightKg", top, "e1rmKg", Js.round1(best),
                        "volumeKg", Math.round(volume), "sets", e.path("sets").size(), "reps", reps));
            }
        }
        List<ObjectNode> list = new ArrayList<>(byKey.values());
        list.sort((a, b) -> b.get("lastDate").asText().compareTo(a.get("lastDate").asText()));
        return Json.obj("exercises", Json.arr(list), "suggestions", Json.arr(SUGGESTIONS),
                "e1rmMaxReps", E1RM_MAX_REPS, "historyDays", HISTORY_DAYS);
    }
}
