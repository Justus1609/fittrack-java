package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;

import java.util.List;
import java.util.Map;

/**
 * Fachliche Berechnungen (Port von server/services/calculations.js – reine Funktionen ohne Datenbank).
 *
 * Wichtig: Alle Zahlen rechnet unser Code, nicht die KI. Die KI bekommt die Ergebnisse nur als Vorgabe.
 * Rechenweg, Reihenfolge der Operationen und Rundung sind identisch zum Original.
 */
public final class Calculations {

    private Calculations() {
    }

    // ------------------------------------------------------------------ Kalorien

    /**
     * Grundumsatz nach Mifflin-St Jeor (1990).
     * Die Formel kennt nur männlich/weiblich. Bei "divers" wählt der Nutzer die Grundlage
     * (Standard: Mittelwert beider Formeln).
     */
    public static double basalMetabolicRate(double weightKg, double heightCm, double age, String sex, String calcBasis) {
        double base = 10 * weightKg + 6.25 * heightCm - 5 * age;
        String basis = "diverse".equals(sex) ? (calcBasis == null ? "average" : calcBasis) : sex;
        if ("male".equals(basis)) return base + 5;
        if ("female".equals(basis)) return base - 161;
        return base + (5 - 161) / 2.0;
    }

    /** MET-Werte nach dem Compendium of Physical Activities (Ainsworth et al.), nach Intensität gestaffelt. */
    private static final Map<String, Map<String, Double>> MET = Map.of(
            "run", Map.of("locker", 8.3, "mittel", 9.8, "hart", 11.0, "wettkampf", 11.5),
            "bike", Map.of("locker", 6.8, "mittel", 8.0, "hart", 10.0, "wettkampf", 10.0),
            "swim", Map.of("locker", 6.0, "mittel", 8.3, "hart", 10.0, "wettkampf", 10.0),
            "brick", Map.of("locker", 7.5, "mittel", 9.0, "hart", 10.5, "wettkampf", 10.5),
            "strength", Map.of("locker", 3.5, "mittel", 5.0, "hart", 6.0, "wettkampf", 6.0),
            "mobility", Map.of("locker", 2.5, "mittel", 3.0, "hart", 4.0, "wettkampf", 4.0),
            "walk", Map.of("locker", 3.5, "mittel", 4.5, "hart", 6.0, "wettkampf", 6.0),
            "triathlon", Map.of("locker", 9.0, "mittel", 10.0, "hart", 11.0, "wettkampf", 11.0),
            "other", Map.of("locker", 4.0, "mittel", 6.0, "hart", 8.0, "wettkampf", 8.0));

    /**
     * Zusätzlicher Verbrauch durch ein Training (netto, MET − 1, weil der Ruheumsatz schon im
     * Grundumsatz steckt).
     *
     * @param intensity null = nicht angegeben (dann "mittel" wie der Standardwert im Original);
     *                  unbekannte Werte nutzen den Ersatzwert "Sonstiges/mittel"
     */
    public static long estimateWorkoutKcal(String sport, String intensity, double durationMin, double weightKg) {
        String i = intensity == null ? "mittel" : intensity;
        Map<String, Double> bySport = sport == null ? null : MET.get(sport);
        Double met = bySport == null ? null : bySport.get(i);
        if (met == null) met = MET.get("other").get("mittel");
        return Math.max(0, Math.round((met - 1) * weightKg * (durationMin / 60)));
    }

    /**
     * Wie estimateWorkoutKcal({ ...session, weightKg }) im Original: Sportart, Intensität und Dauer
     * kommen aus dem Datensatz. Fehlt die Intensität, gilt "mittel"; steht dort null, der Ersatzwert.
     */
    public static long estimateWorkoutKcal(JsonNode session, double weightKg) {
        return estimateWorkoutKcal(Json.str(session, "sport"), intensityOf(session), number(session.get("durationMin")), weightKg);
    }

    /** Intensität wie im Original gelesen: fehlt → null (Standardwert), JSON-null → "" (unbekannt). */
    static String intensityOf(JsonNode node) {
        JsonNode v = node.get("intensity");
        if (v == null || v.isMissingNode()) return null;
        if (v.isNull()) return "";
        return v.asText();
    }

    /** Zahl wie in JavaScript-Rechnungen (fehlend → NaN, null → 0, Text → Number(text)). */
    static double number(JsonNode v) {
        if (v == null || v.isMissingNode()) return Double.NaN;
        if (v.isNull()) return 0;
        if (v.isNumber()) return v.doubleValue();
        if (v.isBoolean()) return v.booleanValue() ? 1 : 0;
        if (v.isTextual()) return Js.toNumber(v.textValue());
        return Double.NaN;
    }

    /**
     * Tagesziel für Kalorien und Makronährstoffe.
     * Ziel = Grundumsatz × Alltagsfaktor (PAL) + Trainingskalorien des Tages + Zielanpassung.
     * Sicherheitsgrenze: nie unter dem Grundumsatz und nie unter 1.200 kcal.
     */
    public static ObjectNode nutritionTargets(double weightKg, double heightCm, double age, String sex, String calcBasis,
                                              String activityLevel, String goal, double trainingKcal) {
        double bmr = basalMetabolicRate(weightKg, heightCm, age, sex, calcBasis);
        JsonNode activity = activityLevel == null ? null : Constants.ACTIVITY_LEVELS.get(activityLevel);
        if (activity == null) activity = Constants.ACTIVITY_LEVELS.get("sedentary");
        double pal = activity.get("factor").asDouble();
        JsonNode goalDef = goal == null ? null : Constants.NUTRITION_GOALS.get(goal);
        if (goalDef == null) goalDef = Constants.NUTRITION_GOALS.get("maintain");
        double delta = goalDef.get("delta").asDouble();
        double baseline = bmr * pal;
        double floor = Math.max(bmr, 1200);
        double raw = baseline + trainingKcal + delta;
        long kcal = Math.round(Math.max(raw, floor));

        long protein = Math.round(goalDef.get("proteinPerKg").asDouble() * weightKg);
        long fat = Math.round((kcal * 0.28) / 9);
        long carbs = Math.max(0, Math.round((kcal - protein * 4 - fat * 9) / 4.0));

        ObjectNode breakdown = Json.obj(
                "bmr", Math.round(bmr),
                "pal", pal,
                "baseline", Math.round(baseline),
                "training", Math.round(trainingKcal),
                "goalDelta", delta,
                "floorApplied", raw < floor);
        return Json.obj("kcal", kcal, "protein", protein, "carbs", carbs, "fat", fat, "breakdown", breakdown);
    }

    public static double bmi(double weightKg, double heightCm) {
        double m = heightCm / 100;
        return Js.round1(weightKg / (m * m));
    }

    // ------------------------------------------------------------------ Fitnessalter

    /** Median der VO2max nach Alter und Geschlecht (FRIEND-Register, Kaminsky et al. 2015), Laufband. */
    private static final double[] REF_AGES = {25, 35, 45, 55, 65, 75};
    private static final double[] REF_MALE = {48.0, 42.4, 37.8, 32.6, 28.2, 24.4};
    private static final double[] REF_FEMALE = {37.6, 30.2, 26.7, 23.4, 20.0, 18.3};

    private static double[] referenceCurve(String sex, String calcBasis) {
        String basis = "diverse".equals(sex) ? (calcBasis == null ? "average" : calcBasis) : sex;
        if ("male".equals(basis)) return REF_MALE;
        if ("female".equals(basis)) return REF_FEMALE;
        double[] avg = new double[REF_MALE.length];
        for (int i = 0; i < avg.length; i++) avg[i] = (REF_MALE[i] + REF_FEMALE[i]) / 2;
        return avg;
    }

    /** Median-VO2max für ein Alter (linear interpoliert, an den Rändern extrapoliert). */
    public static double referenceVo2max(double age, String sex, String calcBasis) {
        double[] curve = referenceCurve(sex, calcBasis);
        int found = -1;
        for (int k = 0; k < REF_AGES.length; k++) {
            if (REF_AGES[k] > age) {
                found = k;
                break;
            }
        }
        int i = found - 1;
        if (i < 0) i = age < REF_AGES[0] ? 0 : REF_AGES.length - 2;
        i = (int) Js.clamp(i, 0, REF_AGES.length - 2);
        double t = (age - REF_AGES[i]) / (REF_AGES[i + 1] - REF_AGES[i]);
        return curve[i] + t * (curve[i + 1] - curve[i]);
    }

    /** Fitnessalter = das Alter, in dem die gemessene VO2max genau dem Median entspricht. */
    public static int fitnessAge(double vo2max, String sex, String calcBasis) {
        double[] curve = referenceCurve(sex, calcBasis);
        double[] ages = REF_AGES;
        double age;
        int n = curve.length - 1;
        if (vo2max >= curve[0]) {
            double slope = (curve[1] - curve[0]) / (ages[1] - ages[0]);
            age = ages[0] + (vo2max - curve[0]) / slope;
        } else if (vo2max <= curve[n]) {
            double slope = (curve[n] - curve[n - 1]) / (ages[n] - ages[n - 1]);
            age = ages[n] + (vo2max - curve[n]) / slope;
        } else {
            int i = -1;
            for (int k = 0; k < n; k++) {
                if (curve[k] >= vo2max && curve[k + 1] < vo2max) {
                    i = k;
                    break;
                }
            }
            age = ages[i] + ((vo2max - curve[i]) / (curve[i + 1] - curve[i])) * (ages[i + 1] - ages[i]);
        }
        return (int) Js.clamp(Math.round(age), 18, 95);
    }

    /** VO2max ≈ 15,3 × HFmax / HFruhe (Uth et al. 2004), HFmax = 208 − 0,7 × Alter (Tanaka 2001). */
    public static double estimateVo2maxFromRestingHr(double age, double restingHr) {
        double hrMax = 208 - 0.7 * age;
        return Js.round1((15.3 * hrMax) / restingHr);
    }

    public static String fitnessCategory(double vo2max, double age, String sex, String calcBasis) {
        double ratio = vo2max / referenceVo2max(age, sex, calcBasis);
        if (ratio >= 1.15) return "Sehr gut";
        if (ratio >= 1.05) return "Gut";
        if (ratio >= 0.95) return "Durchschnittlich";
        if (ratio >= 0.85) return "Unterdurchschnittlich";
        return "Niedrig";
    }

    // ------------------------------------------------------------------ Energielevel

    /** Trainingsbelastung in Punkten: Minuten × Intensitätsfaktor. */
    public static double trainingLoad(Iterable<? extends JsonNode> workouts) {
        double sum = 0;
        for (JsonNode w : workouts) {
            Double factor = Constants.loadFactor(Json.str(w, "intensity"));
            double minutes = number(w.get("durationMin"));
            if (Double.isNaN(minutes)) minutes = 0;
            sum = sum + minutes * (factor == null ? 1.3 : factor);
        }
        return sum;
    }

    /**
     * Energielevel (0–100), angelehnt an das Prinzip „Body Battery“:
     * Grundwert 20 + Schlaf 0–35 + HRV 0–30 + Ruhepuls 0–20 − Belastung gestern 0–25 − Belastung heute 0–30.
     * Fehlen Werte, wird ein neutraler Standardwert genommen und das angezeigt.
     */
    public static ObjectNode energyLevel(Double sleepHours, Double hrv, Double hrvBaseline, Double restingHr,
                                         Double restingHrBaseline, double loadYesterday, double loadToday) {
        ArrayNode components = Json.arr();

        double sleepPts = sleepHours != null ? 35 * Js.clamp(sleepHours / 8, 0, 1) : 30;
        components.add(component("sleep", "Schlaf", Math.round(sleepPts), 35, sleepHours != null));

        double hrvPts = 20;
        boolean hasHrv = hrv != null && hrvBaseline != null;
        if (hasHrv) hrvPts = Js.clamp(20 + (hrv / hrvBaseline - 1) * 100, 0, 30);
        components.add(component("hrv", "HRV", Math.round(hrvPts), 30, hasHrv));

        double rhrPts = 15;
        boolean hasRhr = restingHr != null && restingHrBaseline != null;
        if (hasRhr) rhrPts = Js.clamp(15 + (restingHrBaseline - restingHr) * 3, 0, 20);
        components.add(component("resting_hr", "Ruhepuls", Math.round(rhrPts), 20, hasRhr));

        double yesterdayPenalty = Js.clamp(loadYesterday / 6, 0, 25);
        components.add(component("load_yesterday", "Belastung gestern", -Math.round(yesterdayPenalty), 0, true));

        double todayPenalty = Js.clamp(loadToday / 6, 0, 30);
        components.add(component("load_today", "Belastung heute", -Math.round(todayPenalty), 0, true));

        long morning = (long) Js.clamp(Math.round(20 + sleepPts + hrvPts + rhrPts - yesterdayPenalty), 0, 100);
        long current = (long) Js.clamp(Math.round(morning - todayPenalty), 0, 100);

        String label;
        String advice;
        if (current >= 75) {
            label = "Voll geladen";
            advice = "Guter Tag für eine harte Einheit.";
        } else if (current >= 50) {
            label = "Gut";
            advice = "Moderates Training ist gut möglich.";
        } else if (current >= 25) {
            label = "Niedrig";
            advice = "Lieber locker trainieren oder regenerieren.";
        } else {
            label = "Erschöpft";
            advice = "Heute steht Erholung an erster Stelle.";
        }

        int dataPoints = 0;
        for (JsonNode c : components) {
            String key = c.get("key").asText();
            if (List.of("sleep", "hrv", "resting_hr").contains(key) && c.get("hasData").asBoolean()) dataPoints++;
        }
        return Json.obj("morning", morning, "current", current, "label", label, "advice", advice,
                "components", components, "dataPoints", dataPoints,
                "recommendation", trainingRecommendation(morning, loadToday));
    }

    private static ObjectNode component(String key, String label, long points, int max, boolean hasData) {
        return Json.obj("key", key, "label", label, "points", points, "max", max, "hasData", hasData);
    }

    // ------------------------------------------------------------------ Trainingsempfehlung

    private static final List<String> INTENSITY_ORDER = List.of("locker", "mittel", "hart");
    private static final Map<String, Integer> MAX_MINUTES = Map.of("locker", 180, "mittel", 120, "hart", 90);

    /**
     * Wie viel Trainingslast ist heute möglich bzw. empfohlen?
     * Tagesbudget in Belastungspunkten = Morgenwert × 1,8 (voll geladen ≈ 180 Punkte).
     * Ein Punkt = 1 Minute locker; mittel zählt 1,5-fach, hart 2-fach.
     */
    public static ObjectNode trainingRecommendation(double morning, double loadToday) {
        long budget = Math.round(morning * 1.8);
        long remaining = Math.max(0, Math.round(budget - loadToday));

        String maxIntensity;
        String level;
        String label;
        if (morning >= 70) {
            maxIntensity = "hart";
            level = "hard";
            label = "Intensives Training möglich";
        } else if (morning >= 45) {
            maxIntensity = "mittel";
            level = "moderate";
            label = "Moderates Training empfohlen";
        } else if (morning >= 20) {
            maxIntensity = "locker";
            level = "easy";
            label = "Nur lockeres Training";
        } else {
            maxIntensity = null;
            level = "rest";
            label = "Erholung empfohlen";
        }

        List<String> allowed = maxIntensity == null ? List.of() : INTENSITY_ORDER.subList(0, INTENSITY_ORDER.indexOf(maxIntensity) + 1);
        ObjectNode minutes = Json.obj();
        for (String intensity : INTENSITY_ORDER) {
            long value = allowed.contains(intensity)
                    ? Math.min(MAX_MINUTES.get(intensity), (long) (Math.floor(remaining / Constants.loadFactor(intensity) / 5) * 5))
                    : 0;
            minutes.put(intensity, value);
        }

        String summary;
        if (maxIntensity == null) summary = "Heute lieber Ruhetag, Spaziergang oder 20 min Mobilität.";
        else if (remaining < 20) summary = "Dein Budget für heute ist ausgeschöpft. Jetzt erholen.";
        else if (maxIntensity.equals("hart")) summary = "Bis ca. " + minutes.get("hart").asLong() + " min hart oder " + minutes.get("locker").asLong() + " min locker.";
        else if (maxIntensity.equals("mittel")) summary = "Bis ca. " + minutes.get("mittel").asLong() + " min mittel oder " + minutes.get("locker").asLong() + " min locker, nichts Hartes.";
        else summary = "Höchstens ca. " + minutes.get("locker").asLong() + " min locker (Zone 2).";

        return Json.obj("level", level, "label", label, "summary", summary, "maxIntensity", maxIntensity,
                "budget", budget, "remaining", remaining, "minutes", minutes);
    }

    /** Passt das für heute geplante Training zur Empfehlung? status: none | ok | reduce */
    public static ObjectNode checkPlannedAgainstRecommendation(List<? extends JsonNode> planned, JsonNode recommendation) {
        if (planned.isEmpty()) return Json.obj("status", "none", "text", "Heute ist kein Training geplant.");
        double load = trainingLoad(planned);
        String maxIntensity = Json.str(recommendation, "maxIntensity");
        boolean tooIntense = false;
        for (JsonNode s : planned) {
            String intensity = Json.str(s, "intensity");
            int rank = INTENSITY_ORDER.indexOf("wettkampf".equals(intensity) ? "hart" : intensity);
            int max = maxIntensity != null ? INTENSITY_ORDER.indexOf(maxIntensity) : -1;
            if (rank > max) {
                tooIntense = true;
                break;
            }
        }
        if (!tooIntense && load <= recommendation.get("remaining").asDouble() * 1.1) {
            return Json.obj("status", "ok", "text", "Dein geplantes Training passt zu deinem Energielevel.");
        }
        String alternative = maxIntensity != null
                ? "z. B. " + recommendation.get("minutes").get("locker").asLong() + " min locker statt wie geplant"
                : "z. B. tauschen gegen einen Ruhetag";
        return Json.obj("status", "reduce",
                "text", "Geplant ist mehr, als dein Energielevel heute empfiehlt. Kürzer oder lockerer trainieren, " + alternative + ".");
    }

    // ------------------------------------------------------------------ Pulszonen (Erweiterung F6)

    private static final double[][] ZONE_PCT = {{0.5, 0.6}, {0.6, 0.7}, {0.7, 0.8}, {0.8, 0.9}, {0.9, 1.0}};
    private static final String[] ZONE_NAMES = {"Regeneration", "Grundlage", "Tempo", "Schwelle", "Maximal"};
    private static final String[] ZONE_INTENSITY = {"locker", "locker", "mittel", "hart", "hart"};

    /**
     * Persönliche Pulszonen. Mit Ruhepuls nach Karvonen (Prozent der Herzfrequenzreserve HFmax − HFruhe),
     * ohne Ruhepuls als Prozent der HFmax. HFmax = 208 − 0,7 × Alter (Tanaka 2001).
     */
    public static ObjectNode heartRateZones(double age, Double restingHr) {
        long hrMax = Math.round(208 - 0.7 * age);
        boolean karvonen = restingHr != null && restingHr > 0 && restingHr < hrMax;
        ArrayNode zones = Json.arr();
        for (int i = 0; i < ZONE_PCT.length; i++) {
            long from;
            long to;
            if (karvonen) {
                double reserve = hrMax - restingHr;
                from = Math.round(restingHr + ZONE_PCT[i][0] * reserve);
                to = Math.round(restingHr + ZONE_PCT[i][1] * reserve);
            } else {
                from = Math.round(ZONE_PCT[i][0] * hrMax);
                to = Math.round(ZONE_PCT[i][1] * hrMax);
            }
            zones.add(Json.obj("zone", "Z" + (i + 1), "name", ZONE_NAMES[i], "from", from, "to", to, "intensity", ZONE_INTENSITY[i]));
        }
        ObjectNode byIntensity = Json.obj(
                "locker", Json.obj("from", zones.get(0).get("from"), "to", zones.get(1).get("to"), "label", "Z1–Z2"),
                "mittel", Json.obj("from", zones.get(2).get("from"), "to", zones.get(2).get("to"), "label", "Z3"),
                "hart", Json.obj("from", zones.get(3).get("from"), "to", zones.get(4).get("to"), "label", "Z4–Z5"),
                "wettkampf", Json.obj("from", zones.get(3).get("from"), "to", zones.get(4).get("to"), "label", "Z4–Z5"));
        return Json.obj("hrMax", hrMax, "restingHr", restingHr, "method", karvonen ? "karvonen" : "hrmax", "zones", zones, "byIntensity", byIntensity);
    }

    /** Pulsbereich zu einer Zonenangabe wie "Z2" oder "Z3–Z4" (null, wenn keine Zone enthalten ist). */
    public static ObjectNode zoneRange(ObjectNode zonesInfo, String label) {
        if (label == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("Z([1-5])").matcher(label);
        int min = 9;
        int max = 0;
        while (m.find()) {
            int z = Integer.parseInt(m.group(1));
            min = Math.min(min, z);
            max = Math.max(max, z);
        }
        if (max == 0) return null;
        ArrayNode zones = (ArrayNode) zonesInfo.get("zones");
        return Json.obj("from", zones.get(min - 1).get("from"), "to", zones.get(max - 1).get("to"));
    }

    // ------------------------------------------------------------------ Wettkampf-Prognose (Riegel 1981)

    /** T2 = T1 × (D2 / D1)^1,06 – aus einer bekannten Leistung die Zeit für eine andere Distanz schätzen. */
    public static double riegelMinutes(double t1Min, double d1Km, double d2Km) {
        return t1Min * Math.pow(d2Km / d1Km, 1.06);
    }

    /** Dauer als "1:52:30 h" bzw. "24:10 min". */
    public static String formatDuration(double minutes) {
        long total = Math.round(minutes * 60);
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) return String.format(java.util.Locale.ROOT, "%d:%02d:%02d h", h, m, s);
        return String.format(java.util.Locale.ROOT, "%d:%02d min", m, s);
    }

    // ------------------------------------------------------------------ Lineare Regression (Gewichtstrend)

    /** Ausgleichsgerade y = slope × x + intercept (kleinste Quadrate). */
    public record Regression(double slope, double intercept, int n) {
        public double at(double x) {
            return slope * x + intercept;
        }
    }

    public static Regression linearRegression(double[] xs, double[] ys) {
        int n = Math.min(xs.length, ys.length);
        if (n == 0) return new Regression(0, 0, 0);
        double mx = 0;
        double my = 0;
        for (int i = 0; i < n; i++) {
            mx += xs[i];
            my += ys[i];
        }
        mx /= n;
        my /= n;
        double sxy = 0;
        double sxx = 0;
        for (int i = 0; i < n; i++) {
            sxy += (xs[i] - mx) * (ys[i] - my);
            sxx += (xs[i] - mx) * (xs[i] - mx);
        }
        double slope = sxx == 0 ? 0 : sxy / sxx;
        return new Regression(slope, my - slope * mx, n);
    }

    // ------------------------------------------------------------------ Trainingslast: akut zu chronisch (ACWR)

    /** Einstufung des Verhältnisses 7-Tage- zu 28-Tage-Belastung (Gabbett 2016: 0,8–1,3 „sweet spot“, > 1,5 Risiko). */
    public static ObjectNode loadRatioStatus(Double ratio) {
        if (ratio == null) {
            return Json.obj("level", "info", "label", "Noch keine Einstufung", "text", "Trage Trainings ein oder importiere sie, dann vergleicht FitTrack deine letzten 7 mit den letzten 28 Tagen.");
        }
        if (ratio < 0.8) {
            return Json.obj("level", "info", "label", "Wenig Belastung", "text", "Du trainierst gerade weniger als in den Wochen davor. Zur Erholung gut, auf Dauer geht Form verloren.");
        }
        if (ratio <= 1.3) {
            return Json.obj("level", "good", "label", "Optimaler Bereich", "text", "Deine aktuelle Belastung passt zu dem, was dein Körper gewohnt ist.");
        }
        if (ratio <= 1.5) {
            return Json.obj("level", "warning", "label", "Erhöht", "text", "Du steigerst schneller als gewohnt. Achte auf Erholung und plane keine zusätzlichen harten Einheiten.");
        }
        return Json.obj("level", "critical", "label", "Verletzungsrisiko", "text", "Die Belastung der letzten 7 Tage liegt weit über deinem Durchschnitt. Nimm diese Woche Umfang heraus.");
    }
}
