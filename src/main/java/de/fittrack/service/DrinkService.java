package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.DrinkRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.WorkoutRepository;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Trinken und Koffein: schnelles Antippen im Tagebuch, Tagesziel nach Gewicht und Training, Koffein-Hinweis am Abend.
 *
 * Grundlagen (vereinfacht, keine medizinische Beratung):
 * - Flüssigkeit: rund 30 ml je kg Körpergewicht über Getränke (die EFSA nennt 2,0 l Wasser am Tag für Frauen und
 *   2,5 l für Männer, davon etwa 80 % aus Getränken), dazu etwa 0,5 l je Trainingsstunde (ACSM: 0,4–0,8 l pro Stunde).
 *   Kaffee und Tee zählen mit.
 * - Koffein: Die EFSA hält für gesunde Erwachsene bis 400 mg am Tag für unbedenklich (Schwangere: 200 mg).
 *   Die Halbwertszeit liegt meist zwischen 3 und 7 Stunden; FitTrack rechnet mit 5 Stunden und schätzt,
 *   wie viel um 23 Uhr noch im Körper ist.
 */
public final class DrinkService {

    /** Ein Getränk mit üblicher Menge und Koffein je 100 ml. */
    public record Kind(String id, String label, int ml, double caffeinePer100) {
        int caffeineFor(double ml) {
            return (int) Math.round(caffeinePer100 * ml / 100);
        }
    }

    public static final Map<String, Kind> KINDS = new LinkedHashMap<>();

    static {
        for (Kind k : List.of(
                new Kind("water", "Wasser", 250, 0),
                new Kind("coffee", "Kaffee", 200, 45),
                new Kind("espresso", "Espresso", 40, 200),
                new Kind("tea", "Schwarzer/grüner Tee", 250, 20),
                new Kind("herbal", "Kräuter-/Früchtetee", 250, 0),
                new Kind("cola", "Cola", 330, 10),
                new Kind("energy", "Energydrink", 250, 32),
                new Kind("other", "Anderes Getränk", 250, 0))) {
            KINDS.put(k.id(), k);
        }
    }

    static final double ML_PER_KG = 30;
    static final double ML_PER_TRAINING_HOUR = 500;
    static final int MIN_GOAL_ML = 1500;
    static final int MAX_GOAL_ML = 4500;
    public static final int CAFFEINE_LIMIT_MG = 400;
    static final double CAFFEINE_HALF_LIFE_H = 5;
    static final LocalTime BEDTIME = LocalTime.of(23, 0);
    /** Ab dieser Uhrzeit gibt es zu koffeinhaltigen Getränken einen Hinweis. */
    static final LocalTime LATE_CAFFEINE = LocalTime.of(15, 0);
    static final int BEDTIME_WARNING_MG = 50;
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private DrinkService() {
    }

    /** Getränke-Arten für die Oberfläche. */
    public static ArrayNode kinds() {
        ArrayNode out = Json.arr();
        for (Kind k : KINDS.values()) out.add(Json.obj("id", k.id(), "label", k.label(), "ml", k.ml(), "caffeineMg", k.caffeineFor(k.ml())));
        return out;
    }

    /** Neuer Eintrag. Ohne Menge gilt die übliche Portion, ohne Koffeinangabe der Wert des Getränks. */
    public static ObjectNode add(long userId, JsonNode body) {
        String today = Dates.todayIso();
        String date = Validate.date(body.get("date"), "Datum").notAfter(today).get();
        if (Dates.diffDays(date, today) > 60) throw HttpError.badRequest("Getränke lassen sich höchstens 60 Tage rückwirkend eintragen.");
        String kindId = Validate.oneOf(body.get("kind"), "Getränk", KINDS.keySet());
        Kind kind = KINDS.get(kindId);
        Integer mlValue = Validate.integerOpt(body.get("ml"), "Menge", 10, 2000);
        int ml = mlValue != null ? mlValue : kind.ml();
        Integer caffeineValue = Validate.integerOpt(body.get("caffeineMg"), "Koffein", 0, 1000);
        int caffeine = caffeineValue != null ? caffeineValue : kind.caffeineFor(ml);
        String time = Validate.textOpt(body.get("time"), "Uhrzeit", 5);
        if (time != null && !time.matches("^([01]\\d|2[0-3]):[0-5]\\d$")) throw HttpError.badRequest("Uhrzeit bitte als HH:MM angeben.");
        if (time == null && date.equals(today)) time = LocalTime.now().format(HH_MM);
        ObjectNode data = Json.obj("kind", kindId, "ml", ml, "caffeineMg", caffeine, "time", time);
        long id = DrinkRepository.add(userId, date, data);
        ObjectNode day = day(userId, date);
        day.put("addedId", id);
        return day;
    }

    /** Trainingsminuten des Tages: absolvierte Trainings, dazu noch offene geplante Einheiten. */
    static double trainingMinutes(long userId, String date) {
        double minutes = 0;
        for (ObjectNode w : WorkoutRepository.listWorkouts(userId, date, date)) minutes += Json.dbl(w, "durationMin", 0);
        for (ObjectNode s : PlanRepository.sessionsInRange(userId, date, date)) {
            if ("planned".equals(Json.str(s, "status"))) minutes += Json.dbl(s, "durationMin", 0);
        }
        return minutes;
    }

    /** Tagesziel in ml mit Herleitung. */
    static ObjectNode goal(double weightKg, double trainingMinutes) {
        long base = Math.round(Math.min(MAX_GOAL_ML, Math.max(MIN_GOAL_ML, weightKg * ML_PER_KG)) / 50) * 50;
        long training = Math.round(trainingMinutes / 60 * ML_PER_TRAINING_HOUR / 50) * 50;
        long total = Math.min(MAX_GOAL_ML + 1500, base + training);
        return Json.obj("ml", total, "baseMl", base, "trainingMl", training, "trainingMin", Math.round(trainingMinutes),
                "mlPerKg", ML_PER_KG, "weightKg", weightKg);
    }

    /** Koffein, das zur Uhrzeit at noch wirkt (exponentieller Abbau mit fester Halbwertszeit). */
    static double caffeineAt(List<? extends JsonNode> entries, LocalTime at) {
        double total = 0;
        for (JsonNode e : entries) {
            String time = Json.str(e, "time");
            int mg = e.path("caffeineMg").asInt();
            if (time == null || mg <= 0) continue;
            LocalTime t = LocalTime.parse(time);
            if (t.isAfter(at)) continue;
            double hours = (at.toSecondOfDay() - t.toSecondOfDay()) / 3600.0;
            total += mg * Math.pow(0.5, hours / CAFFEINE_HALF_LIFE_H);
        }
        return total;
    }

    /** Übersicht eines Tages: Ziel, Summe, Koffein, Einträge und Hinweise. */
    public static ObjectNode day(long userId, String date) {
        UserContext ctx = UserContext.of(userId, date);
        List<ObjectNode> entries = DrinkRepository.list(userId, date, date);
        entries.sort((a, b) -> String.valueOf(Json.str(a, "time")).compareTo(String.valueOf(Json.str(b, "time"))));
        ObjectNode goal = goal(ctx.weightKg(), trainingMinutes(userId, date));
        long goalMl = goal.get("ml").asLong();
        long totalMl = 0;
        long caffeine = 0;
        ArrayNode list = Json.arr();
        LocalTime lastLate = null;
        for (ObjectNode e : entries) {
            totalMl += e.path("ml").asLong();
            int mg = e.path("caffeineMg").asInt();
            caffeine += mg;
            Kind kind = KINDS.getOrDefault(Json.str(e, "kind"), KINDS.get("other"));
            e.put("label", kind.label());
            list.add(e);
            String time = Json.str(e, "time");
            if (mg > 0 && time != null && !LocalTime.parse(time).isBefore(LATE_CAFFEINE)) lastLate = LocalTime.parse(time);
        }
        long atBedtime = Math.round(caffeineAt(entries, BEDTIME));

        List<ObjectNode> hints = new ArrayList<>();
        if (caffeine > CAFFEINE_LIMIT_MG) {
            hints.add(Json.obj("level", "critical", "text", "Heute " + caffeine + " mg Koffein – mehr als die " + CAFFEINE_LIMIT_MG
                    + " mg, die die EFSA für gesunde Erwachsene als unbedenklich ansieht."));
        }
        if (lastLate != null || atBedtime >= BEDTIME_WARNING_MG) {
            String when = lastLate != null ? "Koffein ab " + LATE_CAFFEINE.format(HH_MM) + " Uhr wirkt beim Einschlafen noch nach: " : "";
            hints.add(Json.obj("level", "warning", "text", when + "Um " + BEDTIME.format(HH_MM) + " Uhr sind noch etwa " + atBedtime
                    + " mg im Körper (Halbwertszeit rund " + (int) CAFFEINE_HALF_LIFE_H + " Stunden). Das kann Einschlafen und Tiefschlaf stören."));
        }
        if (totalMl >= goalMl && goalMl > 0) {
            hints.add(Json.obj("level", "good", "text", "Tagesziel erreicht – gut gemacht."));
        }
        return Json.obj(
                "date", date,
                "goal", goal,
                "goalMl", goalMl,
                "totalMl", totalMl,
                "percent", goalMl > 0 ? Math.round(totalMl * 100.0 / goalMl) : 0,
                "caffeineMg", caffeine,
                "caffeineLimitMg", CAFFEINE_LIMIT_MG,
                "bedtime", BEDTIME.format(HH_MM),
                "caffeineAtBedtimeMg", atBedtime,
                "entries", list,
                "hints", Json.arr(hints),
                "kinds", kinds());
    }

    public static void delete(long userId, long id) {
        if (!DrinkRepository.delete(userId, id)) throw HttpError.notFound("Eintrag nicht gefunden.");
    }

    public static ArrayNode exportData(long userId) {
        return Json.arr(DrinkRepository.list(userId, "0000-01-01", "9999-12-31"));
    }
}
