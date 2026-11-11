package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Plausibilitätsprüfung für generierte Pläne (Port von server/services/ai/validators.js).
 *
 * Ein Sprachmodell kann Pläne erzeugen, die formal korrekt, aber riskant sind (z. B. zu schnelle
 * Steigerung, zu wenig Kalorien). Deshalb prüft der Server jeden Plan, bevor er gespeichert wird –
 * egal ob er von Claude oder vom Vorlagen-Generator kommt.
 *
 * severity "error"   → Plan wird abgelehnt
 * severity "warning" → Plan wird gespeichert, Hinweis wird angezeigt
 */
public final class Validators {

    private Validators() {
    }

    /** Ergebnis: { valid, checks: [{ id, label, severity, passed, problems }] } */
    private static final class Collector {
        final ArrayNode checks = Json.arr();

        void add(String id, String label, String severity, List<String> problems) {
            List<String> first = problems.subList(0, Math.min(5, problems.size()));
            checks.add(Json.obj("id", id, "label", label, "severity", severity, "passed", problems.isEmpty(), "problems", Json.arr(first)));
        }

        ObjectNode result() {
            boolean valid = true;
            for (JsonNode c : checks) {
                if (!c.get("passed").asBoolean() && "error".equals(c.get("severity").asText())) valid = false;
            }
            return Json.obj("valid", valid, "checks", checks);
        }
    }

    /** Wert wie in einem JavaScript-Template-String: `${value}`. */
    static String js(JsonNode v) {
        if (v == null || v.isMissingNode()) return "undefined";
        if (v.isNull()) return "null";
        if (v.isNumber()) return Js.numberToString(v.doubleValue());
        if (v.isTextual()) return v.textValue();
        if (v.isBoolean()) return String.valueOf(v.booleanValue());
        if (v.isArray()) {
            List<String> parts = new ArrayList<>();
            v.forEach(x -> parts.add(x.isNull() ? "" : js(x)));
            return String.join(",", parts);
        }
        return "[object Object]";
    }

    /** Zahl für Vergleiche wie in JavaScript ("30" ≥ 5 ist wahr, fehlend ist NaN). */
    private static double cmp(JsonNode v) {
        if (v == null || v.isMissingNode()) return Double.NaN;
        if (v.isNull()) return 0;
        if (v.isNumber()) return v.doubleValue();
        if (v.isBoolean()) return v.booleanValue() ? 1 : 0;
        if (v.isTextual()) return Js.toNumber(v.textValue());
        return Double.NaN;
    }

    private static boolean isKey(JsonNode s) {
        String i = Json.str(s, "intensity");
        return Json.truthy(s.get("key")) || "hart".equals(i) || "wettkampf".equals(i);
    }

    private static boolean known(JsonNode map, JsonNode key) {
        return key != null && key.isTextual() && Json.truthy(map.get(key.textValue()));
    }

    private static List<JsonNode> items(JsonNode arr) {
        List<JsonNode> out = new ArrayList<>();
        if (arr != null && arr.isArray()) arr.forEach(out::add);
        return out;
    }

    /**
     * @param plan  Plan im KI-Format (Wochen mit Einheiten)
     * @param weeks erwartete Wochenzahl oder null
     * @param days  erlaubte Trainingstage oder null
     */
    public static ObjectNode validateTrainingPlan(JsonNode plan, Integer weeks, List<Integer> days) {
        Collector c = new Collector();

        // 1. Struktur und Wertebereiche
        List<String> structure = new ArrayList<>();
        JsonNode weekArr = plan == null ? null : plan.get("weeks");
        if (plan == null || weekArr == null || !weekArr.isArray() || weekArr.isEmpty()) structure.add("Der Plan enthält keine Wochen.");
        for (JsonNode w : items(weekArr)) {
            JsonNode sessions = w.get("sessions");
            if (sessions == null || !sessions.isArray()) {
                structure.add("Woche " + js(w.get("week")) + ": Einheiten fehlen.");
                continue;
            }
            for (JsonNode s : sessions) {
                String week = js(w.get("week"));
                if (!known(Constants.SPORTS, s.get("sport"))) structure.add("Woche " + week + ": unbekannte Sportart „" + js(s.get("sport")) + "“.");
                if (!known(Constants.INTENSITIES, s.get("intensity"))) structure.add("Woche " + week + ": unbekannte Intensität „" + js(s.get("intensity")) + "“.");
                JsonNode day = s.get("day");
                boolean integer = day != null && day.isNumber() && day.doubleValue() == Math.rint(day.doubleValue()) && Double.isFinite(day.doubleValue());
                if (!integer || day.doubleValue() < 0 || day.doubleValue() > 6) structure.add("Woche " + week + ": ungültiger Wochentag.");
                double dur = cmp(s.get("durationMin"));
                if (!(dur >= 5 && dur <= 360)) structure.add("Woche " + week + ": Dauer „" + js(s.get("title")) + "“ unplausibel.");
                JsonNode title = s.get("title");
                if (title == null || !title.isTextual() || Js.trim(title.textValue()).isEmpty()) structure.add("Woche " + week + ": Einheit ohne Titel.");
            }
        }
        if (weeks != null && weeks != 0 && weekArr != null && weekArr.isArray() && !weekArr.isEmpty() && weekArr.size() != weeks) {
            structure.add("Der Plan hat " + weekArr.size() + " statt " + weeks + " Wochen.");
        }
        c.add("structure", "Aufbau und Werte des Plans sind gültig", "error", structure);
        if (!structure.isEmpty()) return c.result();

        List<JsonNode> weekList = items(weekArr);

        // 1b. Nur an den gewählten Trainingstagen (der Wettkampf darf auf jeden Tag fallen)
        if (days != null && !days.isEmpty()) {
            Set<Integer> allowed = new HashSet<>(days);
            List<String> problems = new ArrayList<>();
            for (JsonNode w : weekList) {
                for (JsonNode s : w.get("sessions")) {
                    if (!"wettkampf".equals(Json.str(s, "intensity")) && !allowed.contains(s.get("day").asInt())) {
                        problems.add("Woche " + js(w.get("week")) + ": „" + js(s.get("title")) + "“ liegt auf einem freien Tag.");
                    }
                }
            }
            c.add("days", "Einheiten nur an den gewählten Trainingstagen", "error", problems);
        }

        // 2. Mindestens ein Ruhetag
        List<String> rest = new ArrayList<>();
        for (JsonNode w : weekList) {
            Set<Integer> used = new HashSet<>();
            for (JsonNode s : w.get("sessions")) used.add(s.get("day").asInt());
            if (used.size() > 6) rest.add("Woche " + js(w.get("week")) + " hat keinen Ruhetag.");
        }
        c.add("rest", "Mindestens ein Ruhetag pro Woche", "error", rest);

        // 3. 10-%-Regel: Vergleich mit dem höchsten Umfang der letzten 3 Wochen
        //    (so wird eine Entlastungswoche nicht als neuer Maßstab genommen)
        double[] minutes = new double[weekList.size()];
        for (int i = 0; i < weekList.size(); i++) minutes[i] = TrainingGenerator.enduranceMinutes(weekList.get(i).get("sessions"));
        List<String> volume = new ArrayList<>();
        for (int i = 1; i < minutes.length; i++) {
            double reference = Double.NEGATIVE_INFINITY;
            for (int k = Math.max(0, i - 3); k < i; k++) reference = Math.max(reference, minutes[k]);
            double m = minutes[i];
            if (reference > 0 && m > TrainingGenerator.volumeLimit(reference)) {
                volume.add("Woche " + (i + 1) + ": " + Js.numberToString(m) + " min nach max. " + Js.numberToString(reference)
                        + " min (+" + Math.round((m / reference - 1) * 100) + " %).");
            }
        }
        c.add("volume", "Ausdauerumfang steigt höchstens 10 % pro Woche", "error", volume);

        // 4. Höchstens zwei harte Einheiten pro Woche
        List<String> hard = new ArrayList<>();
        for (JsonNode w : weekList) {
            int count = 0;
            for (JsonNode s : w.get("sessions")) if ("hart".equals(Json.str(s, "intensity"))) count++;
            if (count > 2) hard.add("Woche " + js(w.get("week")) + ": " + count + " harte Einheiten.");
        }
        c.add("hard", "Höchstens 2 harte Einheiten pro Woche", "error", hard);

        // 5. Maximale Einheitendauer
        List<String> duration = new ArrayList<>();
        for (JsonNode w : weekList) {
            for (JsonNode s : w.get("sessions")) {
                if (!"wettkampf".equals(Json.str(s, "intensity")) && cmp(s.get("durationMin")) > 300) {
                    duration.add("Woche " + js(w.get("week")) + ": „" + js(s.get("title")) + "“ dauert " + js(s.get("durationMin")) + " min.");
                }
            }
        }
        c.add("duration", "Keine Trainingseinheit länger als 5 Stunden", "error", duration);

        // 6. Schlüsseleinheiten nicht an aufeinanderfolgenden Tagen (Hinweis)
        List<String> backToBack = new ArrayList<>();
        for (int wi = 0; wi < weekList.size(); wi++) {
            JsonNode w = weekList.get(wi);
            List<Integer> keyDays = new ArrayList<>();
            for (JsonNode s : w.get("sessions")) if (isKey(s)) keyDays.add(wi * 7 + s.get("day").asInt());
            keyDays.sort(Integer::compare);
            for (int i = 1; i < keyDays.size(); i += 1) {
                if (keyDays.get(i) - keyDays.get(i - 1) == 1) backToBack.add("Woche " + js(w.get("week")) + ": zwei Schlüsseleinheiten direkt hintereinander.");
            }
        }
        c.add("spacing", "Harte Einheiten mit Erholungstag dazwischen", "warning", backToBack);

        // 7. Entlastung spätestens alle 4 Wochen (Hinweis) – hier zählt die gesamte Trainingszeit inkl. Kraft
        double[] totals = new double[weekList.size()];
        for (int i = 0; i < weekList.size(); i++) {
            double sum = 0;
            for (JsonNode s : weekList.get(i).get("sessions")) sum = sum + ("wettkampf".equals(Json.str(s, "intensity")) ? 0 : cmp(s.get("durationMin")));
            totals[i] = sum;
        }
        List<String> recovery = new ArrayList<>();
        int streak = 0;
        for (int i = 0; i < totals.length; i++) {
            boolean isLighter = i > 0 && totals[i] < totals[i - 1] * 0.9;
            streak = isLighter ? 0 : streak + 1;
            if (streak == 5) recovery.add("Ab Woche " + (i - 3) + ": mehr als 4 Wochen ohne Entlastung.");
        }
        c.add("recovery", "Entlastungswoche spätestens alle 4 Wochen", "warning", recovery);

        return c.result();
    }

    public static ObjectNode validateTrainingPlan(JsonNode plan) {
        return validateTrainingPlan(plan, null, null);
    }

    /**
     * @param plan       angereicherter Plan (Nährwerte vom Server berechnet, Zutaten mit "food")
     * @param dayTargets Zielwerte je Tag [{ kcal, protein }]
     */
    public static ObjectNode validateMealPlan(JsonNode plan, List<? extends JsonNode> dayTargets, String diet, List<String> exclude) {
        Collector c = new Collector();
        List<String> excl = exclude == null ? List.of() : exclude;

        List<String> structure = new ArrayList<>();
        JsonNode dayArr = plan == null ? null : plan.get("days");
        if (plan == null || dayArr == null || !dayArr.isArray() || dayArr.size() != dayTargets.size()) {
            structure.add("Anzahl der Tage passt nicht zur Anfrage.");
        }
        for (JsonNode day : items(dayArr)) {
            JsonNode meals = day.get("meals");
            String date = js(day.get("date"));
            if (meals == null || !meals.isArray() || meals.isEmpty()) structure.add(date + ": keine Mahlzeiten.");
            for (JsonNode meal : items(meals)) {
                if (!known(Constants.MEALS, meal.get("meal"))) structure.add(date + ": unbekannte Mahlzeit „" + js(meal.get("meal")) + "“.");
                for (JsonNode item : items(meal.get("items"))) {
                    if (!Json.truthy(item.get("food"))) structure.add(date + ": unbekanntes Lebensmittel „" + js(item.get("foodId")) + "“.");
                    double grams = cmp(item.get("grams"));
                    if (!(grams > 0 && grams <= 1500)) structure.add(date + ": Menge unplausibel (" + js(item.get("grams")) + " g).");
                }
            }
        }
        c.add("structure", "Aufbau und Lebensmittel sind gültig", "error", structure);
        if (!structure.isEmpty()) return c.result();

        List<JsonNode> allFoods = new ArrayList<>();
        for (JsonNode day : items(dayArr)) for (JsonNode meal : items(day.get("meals"))) for (JsonNode item : items(meal.get("items"))) allFoods.add(item.get("food"));

        Set<String> dietProblems = new LinkedHashSet<>();
        for (JsonNode food : allFoods) {
            String foodDiet = Json.str(food, "diet");
            if ("vegan".equals(diet) && !"vegan".equals(foodDiet)) dietProblems.add(js(food.get("name")) + " ist nicht vegan.");
            if ("vegetarian".equals(diet) && "omni".equals(foodDiet)) dietProblems.add(js(food.get("name")) + " ist nicht vegetarisch.");
        }
        c.add("diet", "Ernährungsform wird eingehalten", "error", new ArrayList<>(dietProblems));

        Set<String> allergenProblems = new LinkedHashSet<>();
        for (JsonNode f : allFoods) {
            boolean hit = false;
            for (JsonNode a : items(f.get("allergens"))) if (excl.contains(a.asText())) hit = true;
            if (hit) allergenProblems.add(js(f.get("name")) + " enthält einen ausgeschlossenen Inhaltsstoff.");
        }
        c.add("allergens", "Ausgeschlossene Lebensmittel kommen nicht vor", "error", new ArrayList<>(allergenProblems));

        List<String> kcalProblems = new ArrayList<>();
        List<String> proteinProblems = new ArrayList<>();
        List<JsonNode> days = items(dayArr);
        for (int i = 0; i < days.size(); i++) {
            JsonNode day = days.get(i);
            JsonNode target = dayTargets.get(i);
            double dayKcal = cmp(day.get("totals").get("kcal"));
            double targetKcal = cmp(target.get("kcal"));
            double deviation = dayKcal / targetKcal - 1;
            if (Math.abs(deviation) > 0.1) {
                kcalProblems.add(js(day.get("date")) + ": " + js(day.get("totals").get("kcal")) + " statt " + js(target.get("kcal")) + " kcal ("
                        + (deviation > 0 ? "+" : "") + Math.round(deviation * 100) + " %).");
            }
            double protein = cmp(day.get("totals").get("protein"));
            if (protein < cmp(target.get("protein")) * 0.8) {
                proteinProblems.add(js(day.get("date")) + ": " + Math.round(protein) + " g statt " + js(target.get("protein")) + " g Eiweiß.");
            }
        }
        c.add("kcal", "Kalorien je Tag höchstens 10 % neben dem Ziel", "warning", kcalProblems);
        c.add("protein", "Mindestens 80 % des Eiweißziels", "warning", proteinProblems);

        return c.result();
    }
}
