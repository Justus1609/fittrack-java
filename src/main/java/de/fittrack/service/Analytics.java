package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.WorkoutRepository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Auswertungen: Energielevel, Fitnessalter und Körperdaten-Zusammenfassung (Port von server/services/analytics.js). */
public final class Analytics {

    private Analytics() {
    }

    private static Double average(List<Double> values) {
        if (values.isEmpty()) return null;
        double s = 0;
        for (double v : values) s = s + v;
        return s / values.size();
    }

    private static Double round1(Double v) {
        return v == null ? null : Js.round1(v);
    }

    /** Ein Feld eines Objekts kopieren, falls vorhanden (JSON lässt undefined-Werte weg). */
    static ObjectNode pick(JsonNode source, String... keys) {
        ObjectNode o = Json.obj();
        for (String k : keys) if (source.has(k)) o.set(k, source.get(k));
        return o;
    }

    /** Wert an einem Tag oder höchstens maxAgeDays davor. */
    private static ObjectNode recentValue(long userId, String type, String date, int maxAgeDays) {
        ObjectNode m = MetricRepository.latestMetric(userId, type, date);
        if (m == null || Dates.diffDays(m.get("date").asText(), date) > maxAgeDays) return null;
        return m;
    }

    private static Double value(ObjectNode metric) {
        return metric == null ? null : metric.get("value").asDouble();
    }

    /** Persönlicher Normalwert: Durchschnitt der 28 Tage vor dem Stichtag. */
    private static Double baseline(long userId, String type, String date) {
        List<Double> values = new ArrayList<>();
        for (ObjectNode m : MetricRepository.listMetrics(userId, type, Dates.addDays(date, -28), Dates.addDays(date, -1))) {
            values.add(m.get("value").asDouble());
        }
        return values.size() >= 3 ? average(values) : null;
    }

    public static ObjectNode computeEnergy(long userId, String date) {
        ObjectNode sleep = recentValue(userId, "sleep_hours", date, 0);
        ObjectNode hrv = recentValue(userId, "hrv", date, 1);
        ObjectNode rhr = recentValue(userId, "resting_hr", date, 1);
        String yesterdayDate = Dates.addDays(date, -1);
        List<ObjectNode> yesterday = WorkoutRepository.listWorkouts(userId, yesterdayDate, yesterdayDate);
        List<ObjectNode> today = WorkoutRepository.listWorkouts(userId, date, date);

        ObjectNode result = Calculations.energyLevel(
                value(sleep), value(hrv), baseline(userId, "hrv", date), value(rhr), baseline(userId, "resting_hr", date),
                Calculations.trainingLoad(yesterday), Calculations.trainingLoad(today));
        // Geplantes, noch offenes Training von heute mit der Empfehlung abgleichen
        List<ObjectNode> planned = new ArrayList<>();
        for (ObjectNode s : PlanRepository.sessionsInRange(userId, date, date)) if ("planned".equals(Json.str(s, "status"))) planned.add(s);
        ObjectNode planCheck = Calculations.checkPlannedAgainstRecommendation(planned, result.get("recommendation"));
        ArrayNode sessions = Json.arr();
        for (ObjectNode s : planned) sessions.add(pick(s, "id", "title", "intensity", "durationMin", "sport"));
        planCheck.set("sessions", sessions);

        ObjectNode out = Json.obj("date", date);
        out.setAll(result);
        out.set("planCheck", planCheck);
        return out;
    }

    /**
     * Verlauf des Energielevels (Morgenwert) für die letzten Tage. Berechnet mit {@link #energySeries}
     * in einem Rutsch (drei Abfragen statt rund acht pro Tag), Ergebnis wie computeEnergy Tag für Tag.
     */
    public static ArrayNode energyHistory(long userId, String date, int days) {
        ArrayNode out = Json.arr();
        for (ObjectNode e : energySeries(userId, Dates.addDays(date, -(days - 1)), date)) {
            out.add(Json.obj("date", e.get("date"), "value", e.get("current"), "morning", e.get("morning")));
        }
        return out;
    }

    public static ObjectNode computeFitnessAge(long userId, String date) {
        UserContext ctx = UserContext.of(userId, date);
        Double vo2max = null;
        String source = null;
        String measuredOn = null;

        ObjectNode measured = recentValue(userId, "vo2max", date, 365);
        if (measured != null) {
            vo2max = measured.get("value").asDouble();
            source = "apple_health".equals(Json.str(measured, "source")) ? "Apple Watch" : "Eigene Messung";
            measuredOn = measured.get("date").asText();
        } else {
            ObjectNode rhr = recentValue(userId, "resting_hr", date, 30);
            if (rhr != null) {
                vo2max = Calculations.estimateVo2maxFromRestingHr(ctx.age(), rhr.get("value").asDouble());
                source = "Schätzung aus Ruhepuls";
                measuredOn = rhr.get("date").asText();
            }
        }

        if (vo2max == null) {
            return Json.obj("available", false, "actualAge", ctx.age(),
                    "hint", "Trage einen VO2max- oder Ruhepulswert ein, um dein Fitnessalter zu berechnen.");
        }

        int fAge = Calculations.fitnessAge(vo2max, ctx.sex(), ctx.calcBasis());
        return Json.obj(
                "available", true,
                "actualAge", ctx.age(),
                "fitnessAge", fAge,
                "difference", fAge - ctx.age(),
                "vo2max", round1(vo2max),
                "referenceVo2max", round1(Calculations.referenceVo2max(ctx.age(), ctx.sex(), ctx.calcBasis())),
                "category", Calculations.fitnessCategory(vo2max, ctx.age(), ctx.sex(), ctx.calcBasis()),
                "source", source,
                "measuredOn", measuredOn);
    }

    /** Neuester Wert, Trend und Verlauf je Messgröße. */
    public static ObjectNode bodySummary(long userId, String date, int days) {
        UserContext ctx = UserContext.of(userId, date);
        String from = Dates.addDays(date, -(days - 1));
        List<ObjectNode> all = MetricRepository.listMetrics(userId, null, from, date);
        ObjectNode metrics = Json.obj();
        String sevenAgo = Dates.addDays(date, -7);
        String fourteenAgo = Dates.addDays(date, -14);
        for (String type : Constants.keys(Constants.METRIC_TYPES)) {
            ArrayNode series = Json.arr();
            List<Double> last7 = new ArrayList<>();
            List<Double> prev7 = new ArrayList<>();
            for (ObjectNode m : all) {
                if (!type.equals(Json.str(m, "type"))) continue;
                series.add(pick(m, "id", "date", "value", "source"));
                String d = m.get("date").asText();
                double v = m.get("value").asDouble();
                // Trend: Ø der letzten 7 Tage im Vergleich zu den 7 Tagen davor
                if (d.compareTo(sevenAgo) > 0) last7.add(v);
                if (d.compareTo(sevenAgo) <= 0 && d.compareTo(fourteenAgo) > 0) prev7.add(v);
            }
            JsonNode latest = series.isEmpty() ? null : series.get(series.size() - 1);
            Double trend = !last7.isEmpty() && !prev7.isEmpty() ? round1(average(last7) - average(prev7)) : null;
            metrics.set(type, Json.obj("latest", latest, "trend", trend, "average7", round1(average(last7)), "series", series));
        }
        return Json.obj(
                "date", date,
                "heightCm", ctx.heightCm(),
                "weightKg", ctx.weightKg(),
                "bmi", Calculations.bmi(ctx.weightKg(), ctx.heightCm()),
                "metrics", metrics,
                "forecast", weightForecast(userId, date, ctx));
    }

    // ------------------------------------------------------------------ Erweiterungen (F6–F8): Zonen, Prognose, Trainingslast, Insights

    /** Datum als TT.MM.JJJJ. */
    static String de(String iso) {
        return iso.substring(8, 10) + "." + iso.substring(5, 7) + "." + iso.substring(0, 4);
    }

    /** Persönliche Pulszonen aus Alter und dem letzten Ruhepuls (höchstens 30 Tage alt). */
    public static ObjectNode heartRateZones(long userId, String date) {
        UserContext ctx = UserContext.of(userId, date);
        ObjectNode rhr = recentValue(userId, "resting_hr", date, 30);
        ObjectNode zones = Calculations.heartRateZones(ctx.age(), value(rhr));
        zones.put("age", ctx.age());
        zones.put("restingHrDate", rhr == null ? null : rhr.get("date").asText());
        return zones;
    }

    /**
     * Energielevel für einen Zeitraum in einem Rutsch: eine Abfrage je Tabelle statt rund acht pro Tag.
     * Rechenweg wie {@link #computeEnergy}, ohne den Abgleich mit dem Plan.
     */
    public static List<ObjectNode> energySeries(long userId, String from, String to) {
        Map<String, java.util.TreeMap<String, Double>> byType = new HashMap<>();
        for (String t : List.of("sleep_hours", "hrv", "resting_hr")) byType.put(t, new java.util.TreeMap<>());
        for (ObjectNode m : MetricRepository.listMetrics(userId, null, Dates.addDays(from, -29), to)) {
            java.util.TreeMap<String, Double> series = byType.get(Json.str(m, "type"));
            if (series != null) series.put(m.get("date").asText(), m.get("value").asDouble());
        }
        Map<String, List<ObjectNode>> workoutsByDate = new HashMap<>();
        for (ObjectNode w : WorkoutRepository.listWorkouts(userId, Dates.addDays(from, -1), to)) {
            workoutsByDate.computeIfAbsent(w.get("date").asText(), k -> new ArrayList<>()).add(w);
        }
        List<ObjectNode> out = new ArrayList<>();
        for (String d : Dates.dateRange(from, to)) {
            Double sleep = byType.get("sleep_hours").get(d);
            Double hrv = latestWithin(byType.get("hrv"), d, 1);
            Double rhr = latestWithin(byType.get("resting_hr"), d, 1);
            double loadYesterday = Calculations.trainingLoad(workoutsByDate.getOrDefault(Dates.addDays(d, -1), List.of()));
            double loadToday = Calculations.trainingLoad(workoutsByDate.getOrDefault(d, List.of()));
            ObjectNode e = Calculations.energyLevel(sleep, hrv, baselineOf(byType.get("hrv"), d), rhr, baselineOf(byType.get("resting_hr"), d),
                    loadYesterday, loadToday);
            out.add(Json.obj("date", d, "morning", e.get("morning"), "current", e.get("current"), "label", e.get("label"),
                    "sleepHours", sleep, "hrv", hrv, "restingHr", rhr, "loadYesterday", loadYesterday, "loadToday", loadToday));
        }
        return out;
    }

    private static Double latestWithin(java.util.TreeMap<String, Double> series, String date, int maxAgeDays) {
        Map.Entry<String, Double> e = series.floorEntry(date);
        if (e == null || Dates.diffDays(e.getKey(), date) > maxAgeDays) return null;
        return e.getValue();
    }

    private static Double baselineOf(java.util.TreeMap<String, Double> series, String date) {
        List<Double> values = new ArrayList<>(series.subMap(Dates.addDays(date, -28), true, Dates.addDays(date, -1), true).values());
        return values.size() >= 3 ? average(values) : null;
    }

    /**
     * Trainingslast-Trend: akute (7 Tage) zu chronischer (28 Tage) Belastung in Punkten
     * (Minuten × Intensitätsfaktor), Tag für Tag als Verlauf.
     */
    public static ObjectNode trainingLoadTrend(long userId, String date, int days) {
        String from = Dates.addDays(date, -(days - 1));
        Map<String, Double> daily = new HashMap<>();
        for (ObjectNode w : WorkoutRepository.listWorkouts(userId, Dates.addDays(from, -27), date)) {
            String d = w.get("date").asText();
            daily.put(d, daily.getOrDefault(d, 0.0) + Calculations.trainingLoad(List.of(w)));
        }
        ArrayNode series = Json.arr();
        ObjectNode last = null;
        for (String d : Dates.dateRange(from, date)) {
            double acute = windowSum(daily, d, 7) / 7;
            double chronic = windowSum(daily, d, 28) / 28;
            Double ratio = chronic > 0 ? Math.round(acute / chronic * 100) / 100.0 : null;
            last = Json.obj("date", d, "load", Js.round1(daily.getOrDefault(d, 0.0)), "acute", Js.round1(acute), "chronic", Js.round1(chronic), "ratio", ratio);
            series.add(last);
        }
        Double ratio = last == null ? null : Json.dbl(last, "ratio");
        int activeDays28 = 0;
        for (String d : Dates.dateRange(Dates.addDays(date, -27), date)) if (daily.getOrDefault(d, 0.0) > 0) activeDays28++;
        return Json.obj(
                "date", date,
                "days", days,
                "acute", last == null ? 0 : last.get("acute"),
                "chronic", last == null ? 0 : last.get("chronic"),
                "ratio", ratio,
                "status", Calculations.loadRatioStatus(ratio),
                "weekLoad", Js.round1(windowSum(daily, date, 7)),
                "previousWeekLoad", Js.round1(windowSum(daily, Dates.addDays(date, -7), 7)),
                "activeDays28", activeDays28,
                "series", series);
    }

    private static double windowSum(Map<String, Double> daily, String end, int days) {
        double sum = 0;
        for (int i = 0; i < days; i++) sum += daily.getOrDefault(Dates.addDays(end, -i), 0.0);
        return sum;
    }

    private record Groups(List<Double> a, List<Double> b) {
        boolean enough(int min) {
            return a.size() >= min && b.size() >= min;
        }

        double diff() {
            return average(a) - average(b);
        }
    }

    private static ObjectNode insight(String id, String icon, String title, String text, double value, String unit, String level, int n) {
        return Json.obj("id", id, "icon", icon, "title", title, "text", text, "value", value, "unit", unit, "level", level, "dataPoints", n);
    }

    /** Automatisch gefundene Zusammenhänge in den eigenen Daten der letzten 90 Tage (nur bei genug Datenpunkten). */
    public static ObjectNode insights(long userId, String date) {
        int days = 90;
        String from = Dates.addDays(date, -(days - 1));
        List<ObjectNode> energy = energySeries(userId, from, date);
        Map<String, Double> foodKcal = new HashMap<>();
        for (ObjectNode e : NutritionRepository.listLogEntries(userId, from, date)) {
            double kcal = Calculations.number(e.get("kcal"));
            if (!Double.isNaN(kcal)) foodKcal.merge(e.get("date").asText(), kcal, Double::sum);
        }
        ArrayNode insights = Json.arr();
        final int min = 5;

        // 1. Schlaf und Energielevel
        Groups sleep = new Groups(new ArrayList<>(), new ArrayList<>());
        for (ObjectNode e : energy) {
            Double h = Json.dbl(e, "sleepHours");
            if (h == null) continue;
            (h >= 7 ? sleep.a() : sleep.b()).add(e.get("morning").asDouble());
        }
        if (sleep.enough(min)) {
            long diff = Math.round(sleep.diff());
            int n = sleep.a().size() + sleep.b().size();
            if (Math.abs(diff) >= 3) {
                insights.add(insight("sleep_energy", "moon", "Schlaf zahlt sich aus",
                        "An Tagen mit mindestens 7 h Schlaf liegt dein Energielevel im Schnitt um " + Math.abs(diff) + " Punkte " + (diff > 0 ? "höher" : "niedriger")
                                + " als nach kürzeren Nächten (" + n + " Tage).", diff, "Punkte", diff > 0 ? "good" : "info", n));
            } else {
                insights.add(insight("sleep_energy", "moon", "Schlaf und Energielevel",
                        "Nächte über und unter 7 h unterscheiden sich bei dir kaum im Energielevel (" + n + " Tage). Entscheidend sind bei dir eher Belastung und Ruhepuls.",
                        diff, "Punkte", "info", n));
            }
        }

        // 2./3. Ruhepuls und HRV am Morgen nach einem Trainingstag
        for (String[] spec : new String[][] {{"restingHr", "Ruhepuls", "bpm", "pulse"}, {"hrv", "HRV", "ms", "heart"}}) {
            Groups g = new Groups(new ArrayList<>(), new ArrayList<>());
            for (ObjectNode e : energy) {
                Double v = Json.dbl(e, spec[0]);
                if (v == null) continue;
                (e.get("loadYesterday").asDouble() > 0 ? g.a() : g.b()).add(v);
            }
            if (!g.enough(min)) continue;
            double diff = Js.round1(g.diff());
            int n = g.a().size() + g.b().size();
            boolean rhr = spec[0].equals("restingHr");
            boolean notable = Math.abs(diff) >= (rhr ? 1.5 : 3);
            String direction = diff > 0 ? "höher" : "niedriger";
            String text = notable
                    ? "Nach einem Trainingstag liegt dein " + spec[1] + " am nächsten Morgen im Schnitt " + Js.formatDe(Math.abs(diff), rhr ? 0 : 0) + " " + spec[2] + " " + direction + " (" + n + " Messungen)."
                    + (rhr == (diff > 0) ? " Das ist normal, solange sich der Wert an Ruhetagen wieder erholt." : " Dein Körper steckt die Belastung gut weg.")
                    : "Dein " + spec[1] + " am Morgen unterscheidet sich nach Trainings- und Ruhetagen kaum (" + n + " Messungen) – ein Zeichen guter Erholung.";
            insights.add(insight("training_" + spec[0], spec[3], spec[1] + " nach Trainingstagen", text, diff, spec[2], notable && rhr == (diff > 0) ? "info" : "good", n));
        }

        // 4. Kalorien an Trainings- und Ruhetagen
        Groups intake = new Groups(new ArrayList<>(), new ArrayList<>());
        Map<String, Double> loadByDate = new HashMap<>();
        for (ObjectNode e : energy) loadByDate.put(e.get("date").asText(), e.get("loadToday").asDouble());
        for (Map.Entry<String, Double> f : foodKcal.entrySet()) {
            if (f.getValue() <= 0 || !loadByDate.containsKey(f.getKey())) continue;
            (loadByDate.get(f.getKey()) > 0 ? intake.a() : intake.b()).add(f.getValue());
        }
        if (intake.enough(min)) {
            long diff = Math.round(intake.diff());
            int n = intake.a().size() + intake.b().size();
            insights.add(insight("training_intake", "utensils", "Essen an Trainingstagen",
                    "An Trainingstagen isst du im Schnitt " + Js.formatDe(Math.abs(diff), 0) + " kcal " + (diff >= 0 ? "mehr" : "weniger") + " als an Ruhetagen (" + n + " erfasste Tage)."
                            + (diff < 0 ? " Dein Ziel steigt an Trainingstagen – achte darauf, die Energie auch nachzuführen." : ""),
                    diff, "kcal", diff < 0 ? "warning" : "info", n));
        }

        // 5. Bester Wochentag
        Map<Integer, List<Double>> byWeekday = new HashMap<>();
        for (ObjectNode e : energy) {
            if (e.get("sleepHours").isNull() && e.get("hrv").isNull() && e.get("restingHr").isNull()) continue; // nur Tage mit echten Erholungswerten
            byWeekday.computeIfAbsent(Dates.weekdayIndex(e.get("date").asText()), k -> new ArrayList<>()).add(e.get("morning").asDouble());
        }
        int total = byWeekday.values().stream().mapToInt(List::size).sum();
        if (byWeekday.size() == 7 && total >= 14 && byWeekday.values().stream().allMatch(l -> l.size() >= 2)) {
            int best = -1;
            int worst = -1;
            double bestAvg = -1;
            double worstAvg = 101;
            for (Map.Entry<Integer, List<Double>> en : byWeekday.entrySet()) {
                double avg = average(en.getValue());
                if (avg > bestAvg) {
                    bestAvg = avg;
                    best = en.getKey();
                }
                if (avg < worstAvg) {
                    worstAvg = avg;
                    worst = en.getKey();
                }
            }
            insights.add(insight("best_weekday", "calendar", "Dein stärkster Wochentag",
                    "Am " + Constants.weekdayLong(best) + " startest du im Schnitt mit " + Math.round(bestAvg) + " Punkten in den Tag, am " + Constants.weekdayLong(worst)
                            + " mit " + Math.round(worstAvg) + ". Lege harte Einheiten eher auf den " + Constants.weekdayLong(best) + ".",
                    Math.round(bestAvg - worstAvg), "Punkte", "info", total));
        }

        // 6. Regelmäßigkeit: Trainingstage der letzten 4 Wochen gegenüber den 4 Wochen davor
        int recent = 0;
        int before = 0;
        for (ObjectNode e : energy) {
            if (e.get("loadToday").asDouble() <= 0) continue;
            int age = Dates.diffDays(e.get("date").asText(), date);
            if (age < 28) recent++;
            else if (age < 56) before++;
        }
        if (recent + before > 0) {
            String text = "In den letzten 4 Wochen warst du an " + recent + " Tagen aktiv" + (before > 0 ? ", in den 4 Wochen davor an " + before + "." : ".")
                    + (recent >= before ? " Dranbleiben zahlt sich aus." : " Ein Rhythmus von 3–4 Tagen pro Woche ist leichter zu halten als einzelne lange Wochen.");
            insights.add(insight("consistency", "activity", "Regelmäßigkeit", text, recent - before, "Tage", recent >= before ? "good" : "warning", recent + before));
        }

        int sleepDays = 0;
        for (ObjectNode e : energy) if (!e.get("sleepHours").isNull()) sleepDays++;
        return Json.obj("date", date, "days", days,
                "coverage", Json.obj("sleepDays", sleepDays, "foodDays", foodKcal.size(), "trainingDays", recent + before),
                "insights", insights,
                "hint", insights.isEmpty() ? "Noch zu wenige Daten für Zusammenhänge. Ab etwa zwei Wochen mit Schlaf, Puls und Trainings findet FitTrack erste Muster." : null);
    }

    /**
     * Wettkampf-Prognose (Riegel 1981: T2 = T1 × (D2/D1)^1,06) aus den Läufen der letzten 90 Tage.
     * Genommen wird die beste Prognose aus Läufen ab 3 km (kürzere Läufe sagen über lange Strecken wenig aus).
     * Liefert null für Ziele ohne feste Laufdistanz (Triathlon, Fitness, Kraft).
     */
    public static ObjectNode racePrediction(long userId, String date, String goalType) {
        JsonNode goal = Constants.TRAINING_GOALS.get(goalType);
        if (goal == null || !goal.has("raceKm")) return null;
        double raceKm = goal.get("raceKm").asDouble();
        ObjectNode best = null;
        double bestMin = Double.MAX_VALUE;
        for (ObjectNode w : WorkoutRepository.listWorkouts(userId, Dates.addDays(date, -89), date)) {
            if (!"run".equals(Json.str(w, "sport"))) continue;
            double km = Calculations.number(w.get("distanceKm"));
            double min = Calculations.number(w.get("durationMin"));
            if (!(km >= 3) || !(min > 0) || min / km < 2.5 || min / km > 12) continue; // unplausible Pace (z. B. Tippfehler) ignorieren
            double predicted = Calculations.riegelMinutes(min, km, raceKm);
            if (predicted < bestMin) {
                bestMin = predicted;
                best = w;
            }
        }
        if (best == null) {
            return Json.obj("available", false, "raceKm", raceKm,
                    "text", "Für eine Zielzeit-Prognose braucht FitTrack einen Lauf ab 3 km mit Dauer und Distanz aus den letzten 90 Tagen.");
        }
        double km = best.get("distanceKm").asDouble();
        double min = best.get("durationMin").asDouble();
        double paceRace = bestMin / raceKm;
        boolean farExtrapolated = raceKm / km > 4;
        return Json.obj(
                "available", true,
                "raceKm", raceKm,
                "predictedMin", Math.round(bestMin * 10) / 10.0,
                "formatted", Calculations.formatDuration(bestMin),
                "pace", Calculations.formatDuration(paceRace).replace(" min", "") + " min/km",
                "basedOn", Json.obj("date", best.get("date"), "distanceKm", km, "durationMin", min, "title", best.get("title"),
                        "pace", Calculations.formatDuration(min / km).replace(" min", "") + " min/km"),
                "uncertain", farExtrapolated,
                "text", "Prognose " + goal.get("label").asText() + ": " + Calculations.formatDuration(bestMin) + " – aus deinem Lauf über "
                        + Js.formatDe(km, 1) + " km am " + de(best.get("date").asText()) + " (Riegel-Formel)."
                        + (farExtrapolated ? " Die Strecke ist deutlich länger als dein Bezugslauf, die Prognose ist daher grob." : ""));
    }

    /** Zielgewicht-Prognose aus dem Trend der letzten 28 Tage (lineare Regression). */
    public static ObjectNode weightForecast(long userId, String date, UserContext ctx) {
        Double target = Json.dbl(ctx.profile(), "targetWeightKg");
        ObjectNode latest = MetricRepository.latestMetric(userId, "weight", date);
        List<ObjectNode> series = MetricRepository.listMetrics(userId, "weight", Dates.addDays(date, -27), date);
        ObjectNode out = Json.obj("targetWeightKg", target, "latestKg", value(latest), "latestDate", latest == null ? null : latest.get("date").asText());
        if (series.size() < 4 || Dates.diffDays(series.get(0).get("date").asText(), series.get(series.size() - 1).get("date").asText()) < 7) {
            out.put("available", false);
            out.put("status", target == null ? "no_target" : "no_data");
            out.put("text", target == null
                    ? "Lege im Profil ein Zielgewicht fest, dann rechnet FitTrack eine Prognose aus deinem Trend."
                    : "Für eine Prognose braucht FitTrack mindestens vier Gewichtseinträge über eine Woche.");
            out.set("points", Json.arr());
            return out;
        }
        String first = series.get(0).get("date").asText();
        double[] xs = new double[series.size()];
        double[] ys = new double[series.size()];
        for (int i = 0; i < series.size(); i++) {
            xs[i] = Dates.diffDays(first, series.get(i).get("date").asText());
            ys[i] = series.get(i).get("value").asDouble();
        }
        Calculations.Regression reg = Calculations.linearRegression(xs, ys);
        double slopePerWeek = Math.round(reg.slope() * 7 * 100) / 100.0;
        double fitted = Js.round1(reg.at(Dates.diffDays(first, date)));
        ArrayNode points = Json.arr();
        for (int i = 0; i < series.size(); i++) {
            points.add(Json.obj("date", series.get(i).get("date"), "value", series.get(i).get("value"), "trend", Js.round1(reg.at(xs[i]))));
        }
        out.put("available", true);
        out.put("fittedKg", fitted);
        out.put("slopePerWeek", slopePerWeek);
        out.set("points", points);
        String sign = slopePerWeek > 0 ? "+" : slopePerWeek < 0 ? "−" : "±";
        String rate = sign + Js.formatDe(Math.abs(slopePerWeek), 1) + " kg/Woche";
        if (target == null) {
            out.put("status", "no_target");
            out.put("text", "Dein Trend: " + rate + ". Lege im Profil ein Zielgewicht fest, dann rechnet FitTrack, wann du es erreichst.");
            return out;
        }
        double current = value(latest);
        double remaining = target - current;
        if (Math.abs(remaining) <= 0.3) {
            out.put("status", "reached");
            out.put("text", "Du bist an deinem Zielgewicht von " + Js.formatDe(target, 1) + " kg. Jetzt halten!");
            return out;
        }
        if (Math.abs(slopePerWeek) < 0.05) {
            out.put("status", "stalled");
            out.put("text", "Dein Gewicht ist seit vier Wochen stabil (" + rate + "). Für " + Js.formatDe(target, 1) + " kg fehlen noch "
                    + Js.formatDe(Math.abs(remaining), 1) + " kg.");
            return out;
        }
        if (Math.signum(remaining) != Math.signum(reg.slope())) {
            out.put("status", "away");
            out.put("text", "Der Trend läuft vom Ziel weg (" + rate + "). Bis " + Js.formatDe(target, 1) + " kg sind es " + Js.formatDe(Math.abs(remaining), 1) + " kg.");
            return out;
        }
        long daysToGo = Math.round((target - fitted) / reg.slope());
        if (daysToGo < 0) daysToGo = 0;
        if (daysToGo > 730) {
            out.put("status", "slow");
            out.put("text", "Bei " + rate + " dauert es noch über zwei Jahre bis " + Js.formatDe(target, 1) + " kg.");
            return out;
        }
        String eta = Dates.addDays(date, daysToGo);
        out.put("status", "on_track");
        out.put("etaDate", eta);
        out.put("daysToGo", daysToGo);
        out.put("weeksToGo", Math.round(daysToGo / 7.0));
        out.put("text", "Bei " + rate + " erreichst du " + Js.formatDe(target, 1) + " kg etwa am " + de(eta) + ".");
        return out;
    }
}
