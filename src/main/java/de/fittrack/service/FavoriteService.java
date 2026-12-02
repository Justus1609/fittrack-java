package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.FavoriteRepository;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.service.ai.MealGenerator;
import de.fittrack.service.food.FoodService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Favoriten: Lebensmittel (mit der üblichen Menge) und ganze Mahlzeiten, die der Nutzer gern isst.
 *
 * Im Tagebuch lassen sie sich mit einem Tipp eintragen. Im Essensplan baut FitTrack sie ein – mit Abwechslung:
 * <ul>
 *   <li>Pro Woche kommt etwa die Hälfte der Lieblingsgerichte vor (mindestens eins, höchstens vier), und zwar die,
 *       die am längsten nicht im Plan waren. Welche verwendet wurden, steht im Plan ({@code favoritesUsed}).</li>
 *   <li>Die Gerichte wandern über die Woche: Der Starttag verschiebt sich jede Woche, damit nicht immer
 *       montags dasselbe kommt.</li>
 *   <li>Lieblingslebensmittel bekommt die KI als Wunsch (über die Woche verteilt, nicht in jeder Mahlzeit),
 *       dazu die Gerichte der Vorwoche, die sie nicht wiederholen soll.</li>
 * </ul>
 */
public final class FavoriteService {

    public static final String FOOD = "food";
    public static final String MEAL = "meal";
    static final int MAX_FOODS = 50;
    static final int MAX_MEALS = 30;
    static final int MAX_ITEMS = 12;
    /** Höchstens so viele Lieblingsgerichte pro Woche im Essensplan. */
    static final int MAX_PER_WEEK = 4;

    private FavoriteService() {
    }

    // ------------------------------------------------------------------ Darstellung

    private static ObjectNode item(long userId, String foodRef, double grams, Map<String, JsonNode> cache) {
        JsonNode food = cache.computeIfAbsent(foodRef, ref -> {
            JsonNode f = FoodService.getFood(userId, ref);
            return f == null ? Json.node(null) : f;
        });
        if (food == null || food.isNull()) return null;
        ObjectNode it = Json.obj("foodRef", foodRef, "name", food.get("name"), "grams", Json.num(grams));
        it.setAll(FoodService.nutrientsFor(food, grams));
        return it;
    }

    /** Favorit mit aktuellen Namen und Nährwerten (Lebensmittel, die es nicht mehr gibt, fallen weg). */
    static ObjectNode view(long userId, ObjectNode fav, Map<String, JsonNode> cache) {
        if (FOOD.equals(Json.str(fav, "kind"))) {
            ObjectNode it = item(userId, fav.get("foodRef").asText(), fav.get("grams").asDouble(), cache);
            if (it == null) return null;
            it.put("id", fav.get("id").asLong());
            it.put("kind", FOOD);
            return it;
        }
        List<ObjectNode> items = new ArrayList<>();
        for (JsonNode raw : Json.arrOrEmpty(fav, "items")) {
            ObjectNode it = item(userId, raw.get("foodRef").asText(), raw.get("grams").asDouble(), cache);
            if (it != null) items.add(it);
        }
        return Json.obj("id", fav.get("id"), "kind", MEAL, "title", fav.get("title"), "meal", fav.get("meal"),
                "items", Json.arr(items), "totals", NutritionService.totalsOf(items));
    }

    public static ObjectNode list(long userId) {
        Map<String, JsonNode> cache = new HashMap<>();
        ArrayNode foods = Json.arr();
        ArrayNode meals = Json.arr();
        for (ObjectNode f : FavoriteRepository.list(userId)) {
            ObjectNode v = view(userId, f, cache);
            if (v == null) continue;
            (FOOD.equals(v.get("kind").asText()) ? foods : meals).add(v);
        }
        return Json.obj("foods", foods, "meals", meals, "maxFoods", MAX_FOODS, "maxMeals", MAX_MEALS);
    }

    // ------------------------------------------------------------------ Anlegen, ändern, löschen

    /** Übliche Menge: erste Portionsangabe des Lebensmittels, sonst 100 g. */
    private static double defaultGrams(JsonNode food) {
        JsonNode portion = Json.arrOrEmpty(food, "portions").path(0);
        double g = portion.path("grams").asDouble(0);
        return g > 0 ? g : 100;
    }

    /** Lebensmittel merken; ist es schon Favorit, wird nur die Menge aktualisiert. */
    public static ObjectNode addFood(long userId, JsonNode body) {
        String foodRef = Validate.text(body.get("foodRef"), "Lebensmittel", 100);
        JsonNode food = FoodService.getFood(userId, foodRef);
        if (food == null) throw HttpError.notFound("Lebensmittel nicht gefunden.");
        Double gramsIn = Validate.numberOpt(body.get("grams"), "Menge", 1, 3000);
        double grams = Math.round(gramsIn != null ? gramsIn : defaultGrams(food));
        for (ObjectNode f : FavoriteRepository.list(userId)) {
            if (FOOD.equals(Json.str(f, "kind")) && foodRef.equals(Json.str(f, "foodRef"))) {
                if (gramsIn != null) {
                    f.put("grams", grams);
                    FavoriteRepository.update(userId, f.get("id").asLong(), strip(f));
                }
                return view(userId, FavoriteRepository.get(userId, f.get("id").asLong()), new HashMap<>());
            }
        }
        if (FavoriteRepository.count(userId, FOOD) >= MAX_FOODS) throw HttpError.badRequest("Höchstens " + MAX_FOODS + " Lieblingslebensmittel.");
        long id = FavoriteRepository.add(userId, FOOD, Json.obj("foodRef", foodRef, "grams", grams));
        return view(userId, FavoriteRepository.get(userId, id), new HashMap<>());
    }

    /** Ohne id/kind/createdAt (stehen im Klartext daneben). */
    private static ObjectNode strip(ObjectNode f) {
        ObjectNode d = f.deepCopy();
        d.remove(List.of("id", "kind", "createdAt"));
        return d;
    }

    private static List<ObjectNode> validItems(long userId, JsonNode items) {
        ArrayNode list = Validate.array(items, "Zutaten", MAX_ITEMS, false);
        List<ObjectNode> out = new ArrayList<>();
        for (JsonNode it : list) {
            String ref = Validate.text(it.get("foodRef"), "Lebensmittel", 100);
            double grams = Math.round(Validate.number(it.get("grams"), "Menge", 1, 3000));
            if (FoodService.getFood(userId, ref) == null) throw HttpError.notFound("Lebensmittel nicht gefunden.");
            out.add(Json.obj("foodRef", ref, "grams", grams));
        }
        if (out.isEmpty()) throw HttpError.badRequest("Eine Mahlzeit braucht mindestens eine Zutat.");
        return out;
    }

    /**
     * Mahlzeit merken: entweder mit Zutaten ({ title, meal?, items: [{ foodRef, grams }] }) oder aus dem Tagebuch
     * ({ title, fromLog: { date, meal } } – alle Einträge dieser Mahlzeit mit Lebensmittel).
     */
    public static ObjectNode addMeal(long userId, JsonNode body) {
        if (FavoriteRepository.count(userId, MEAL) >= MAX_MEALS) throw HttpError.badRequest("Höchstens " + MAX_MEALS + " Lieblingsgerichte.");
        String title = Validate.text(body.get("title"), "Name des Gerichts").length(2, 60).get();
        String meal = Validate.oneOf(body.get("meal"), "Mahlzeit", Constants.MEALS, true);
        List<ObjectNode> items;
        if (body.has("fromLog")) {
            ObjectNode from = Validate.object(body.get("fromLog"), "Tagebuch");
            String date = Validate.isoDate(from.get("date"), "Datum");
            String fromMeal = Validate.oneOf(from.get("meal"), "Mahlzeit", Constants.MEALS);
            items = new ArrayList<>();
            for (ObjectNode e : NutritionRepository.listLogEntries(userId, date)) {
                if (!fromMeal.equals(Json.str(e, "meal")) || Json.str(e, "foodRef") == null) continue;
                if (items.size() < MAX_ITEMS) items.add(Json.obj("foodRef", e.get("foodRef"), "grams", Math.round(e.path("grams").asDouble(100))));
            }
            if (items.isEmpty()) throw HttpError.badRequest("In dieser Mahlzeit gibt es keine Einträge mit Lebensmitteln.");
            if (meal == null) meal = fromMeal;
        } else {
            items = validItems(userId, body.get("items"));
        }
        long id = FavoriteRepository.add(userId, MEAL, Json.obj("title", title, "meal", meal, "items", Json.arr(items)));
        return view(userId, FavoriteRepository.get(userId, id), new HashMap<>());
    }

    /** Name, Mahlzeit oder Menge ändern. */
    public static ObjectNode update(long userId, long id, JsonNode body) {
        ObjectNode f = FavoriteRepository.get(userId, id);
        if (f == null) throw HttpError.notFound("Favorit nicht gefunden.");
        if (FOOD.equals(Json.str(f, "kind"))) {
            Double grams = Validate.numberOpt(body.get("grams"), "Menge", 1, 3000);
            if (grams != null) f.put("grams", Math.round(grams));
        } else {
            if (body.has("title")) f.put("title", Validate.text(body.get("title"), "Name des Gerichts").length(2, 60).get());
            if (body.has("meal")) f.put("meal", Validate.oneOf(body.get("meal"), "Mahlzeit", Constants.MEALS, true));
            if (body.has("items")) f.set("items", Json.arr(validItems(userId, body.get("items"))));
        }
        FavoriteRepository.update(userId, id, strip(f));
        return view(userId, FavoriteRepository.get(userId, id), new HashMap<>());
    }

    public static void delete(long userId, long id) {
        if (!FavoriteRepository.delete(userId, id)) throw HttpError.notFound("Favorit nicht gefunden.");
    }

    /** Favorit ins Tagebuch eintragen ({ date, meal? }); liefert den neuen Tagesstand. */
    public static ObjectNode log(long userId, long id, JsonNode body) {
        ObjectNode f = FavoriteRepository.get(userId, id);
        if (f == null) throw HttpError.notFound("Favorit nicht gefunden.");
        String date = Validate.date(body.get("date"), "Datum").notAfter(Dates.todayIso()).get();
        String meal = Validate.oneOf(body.get("meal"), "Mahlzeit", Constants.MEALS, true);
        if (meal == null) meal = Json.str(f, "meal") != null ? f.get("meal").asText() : "snack";
        ObjectNode v = view(userId, f, new HashMap<>());
        List<ObjectNode> entries = new ArrayList<>();
        List<JsonNode> items = new ArrayList<>();
        if (v == null) throw HttpError.badRequest("Dieses Lebensmittel gibt es nicht mehr.");
        if (FOOD.equals(v.get("kind").asText())) items.add(v);
        else v.get("items").forEach(items::add);
        for (JsonNode it : items) {
            JsonNode food = FoodService.getFood(userId, it.get("foodRef").asText());
            double grams = it.get("grams").asDouble();
            ObjectNode e = Json.obj("date", date, "meal", meal, "source", "favorite", "foodRef", it.get("foodRef"), "name", food.get("name"),
                    "grams", Json.num(grams), "per100", food.get("per100"), "favoriteId", id);
            e.setAll(FoodService.nutrientsFor(food, grams));
            entries.add(e);
        }
        if (entries.isEmpty()) throw HttpError.badRequest("Diese Mahlzeit hat keine Zutaten mehr.");
        NutritionRepository.addLogEntries(userId, entries);
        ObjectNode day = NutritionService.dayOverview(userId, date);
        return Json.obj("added", entries.size(), "battery", day.get("battery"));
    }

    public static ArrayNode exportData(long userId) {
        return Json.arr(FavoriteRepository.list(userId));
    }

    // ------------------------------------------------------------------ Essensplan

    /** Ein Lieblingsgericht an einem Tag (0 = erster Tag des Plans) und einer Mahlzeit. */
    public record Pick(ObjectNode favorite, int day, String meal) {
        public long id() {
            return favorite.get("id").asLong();
        }

        public String title() {
            return favorite.get("title").asText();
        }
    }

    /** Erlaubte Lieblingsgerichte (alle Zutaten vorhanden und passend zu Ernährungsform und Ausschlüssen). */
    static List<ObjectNode> allowedMeals(long userId, String diet, List<String> exclude) {
        Map<String, JsonNode> cache = new HashMap<>();
        List<ObjectNode> out = new ArrayList<>();
        for (ObjectNode f : FavoriteRepository.list(userId)) {
            if (!MEAL.equals(Json.str(f, "kind"))) continue;
            boolean ok = Json.arrOrEmpty(f, "items").size() > 0;
            for (JsonNode it : Json.arrOrEmpty(f, "items")) {
                JsonNode food = cache.computeIfAbsent(it.get("foodRef").asText(), ref -> {
                    JsonNode x = FoodService.getFood(userId, ref);
                    return x == null ? Json.node(null) : x;
                });
                if (food.isNull() || !MealGenerator.foodAllowed(food, diet, exclude)) ok = false;
            }
            if (ok) out.add(f);
        }
        return out;
    }

    /** Erlaubte Lieblingslebensmittel (als Lebensmittel-Objekte für den Prompt). */
    public static List<ObjectNode> allowedFoods(long userId, String diet, List<String> exclude) {
        List<ObjectNode> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ObjectNode f : FavoriteRepository.list(userId)) {
            if (!FOOD.equals(Json.str(f, "kind")) || !seen.add(f.get("foodRef").asText())) continue;
            JsonNode food = FoodService.getFood(userId, f.get("foodRef").asText());
            if (food instanceof ObjectNode o && MealGenerator.foodAllowed(food, diet, exclude)) out.add(o);
        }
        return out;
    }

    /** Wie viele Wochen her ist ein Favorit zuletzt im Plan gewesen? (fehlt = noch nie) */
    static Map<Long, Integer> weeksSinceUse(long userId, String startDate) {
        Map<Long, Integer> out = new HashMap<>();
        for (ObjectNode plan : NutritionRepository.listMealPlans(userId)) {
            String start = Json.str(plan, "startDate");
            if (start == null || start.compareTo(startDate) >= 0) continue;
            int weeks = Math.max(1, (Dates.diffDays(start, startDate) + 6) / 7);
            for (JsonNode id : Json.arrOrEmpty(plan, "favoritesUsed")) out.merge(id.asLong(), weeks, Math::min);
        }
        return out;
    }

    /** Gerichte des letzten Plans vor startDate (damit die KI sie nicht gleich wiederholt). */
    public static List<String> previousTitles(long userId, String startDate) {
        ObjectNode latest = null;
        for (ObjectNode plan : NutritionRepository.listMealPlans(userId)) {
            String start = Json.str(plan, "startDate");
            if (start == null || start.compareTo(startDate) >= 0) continue;
            if (latest == null || start.compareTo(latest.get("startDate").asText()) > 0) latest = plan;
        }
        LinkedHashSet<String> titles = new LinkedHashSet<>();
        if (latest != null) {
            for (JsonNode d : Json.arrOrEmpty(latest, "days")) for (JsonNode m : Json.arrOrEmpty(d, "meals")) {
                String t = Json.str(m, "title");
                if (t != null && titles.size() < 28) titles.add(t);
            }
        }
        return new ArrayList<>(titles);
    }

    /** Wie viele Lieblingsgerichte diese Woche: etwa die Hälfte, mindestens eins, höchstens MAX_PER_WEEK. */
    static int perWeek(int count) {
        return count == 0 ? 0 : Math.max(1, Math.min(MAX_PER_WEEK, (count + 1) / 2));
    }

    /**
     * Wählt die Lieblingsgerichte für eine Woche: am längsten nicht verwendete zuerst, über die Woche verteilt,
     * mit einem Starttag, der jede Woche weiterrückt.
     */
    public static List<Pick> pickMeals(long userId, String startDate, String diet, List<String> exclude, List<String> mealTypes) {
        List<ObjectNode> meals = allowedMeals(userId, diet, exclude);
        int n = perWeek(meals.size());
        if (n == 0 || mealTypes.isEmpty()) return List.of();
        Map<Long, Integer> since = weeksSinceUse(userId, startDate);
        long week = java.time.LocalDate.parse(startDate).toEpochDay() / 7;
        meals.sort(Comparator.<ObjectNode>comparingInt(f -> -since.getOrDefault(f.get("id").asLong(), Integer.MAX_VALUE))
                .thenComparingLong(f -> Math.floorMod(f.get("id").asLong() * 31 + week, 97)));
        List<Pick> picks = new ArrayList<>();
        int offset = (int) Math.floorMod(week, 7);
        for (int k = 0; k < n; k++) {
            ObjectNode f = meals.get(k);
            int day = (offset + k * 7 / n) % 7;
            String wanted = Json.str(f, "meal");
            String meal = wanted != null && mealTypes.contains(wanted) ? wanted
                    : mealTypes.contains("dinner") ? "dinner" : mealTypes.contains("lunch") ? "lunch" : mealTypes.get(0);
            picks.add(new Pick(f, day, meal));
        }
        return picks;
    }

    private static double roundGrams(double g) {
        return g < 20 ? Math.max(1, Math.round(g)) : Math.max(5, Math.round(g / 5) * 5);
    }

    private static double kcalOf(long userId, JsonNode items, Map<String, JsonNode> cache) {
        double kcal = 0;
        for (JsonNode it : items) {
            String ref = it.has("foodId") ? it.get("foodId").asText() : it.path("foodRef").asText();
            JsonNode food = cache.computeIfAbsent(ref, r -> {
                JsonNode x = FoodService.getFood(userId, r);
                return x == null ? Json.node(null) : x;
            });
            if (!food.isNull()) kcal += food.path("per100").path("kcal").asDouble() * it.path("grams").asDouble() / 100;
        }
        return kcal;
    }

    /**
     * Setzt die gewählten Lieblingsgerichte in einen Rohplan (KI oder Vorlagen) ein. Hat die KI das Gericht schon an
     * dieser Stelle (gleicher Titel), bleibt es; sonst ersetzt der Favorit die Mahlzeit, skaliert auf deren Kalorien
     * (60–160 % der gespeicherten Portion, damit die Menge realistisch bleibt).
     *
     * @return IDs der eingesetzten Favoriten
     */
    public static List<Long> applyPicks(long userId, ObjectNode raw, List<Pick> picks) {
        List<Long> used = new ArrayList<>();
        JsonNode days = raw.get("days");
        if (days == null || !days.isArray()) return used;
        Map<String, JsonNode> cache = new HashMap<>();
        for (Pick p : picks) {
            if (p.day() >= days.size()) continue;
            ObjectNode slot = null;
            for (JsonNode m : Json.arrOrEmpty(days.get(p.day()), "meals")) {
                if (p.meal().equals(Json.str(m, "meal"))) {
                    slot = (ObjectNode) m;
                    break;
                }
            }
            if (slot == null) continue;
            if (!p.title().equalsIgnoreCase(String.valueOf(Json.str(slot, "title")))) {
                double slotKcal = kcalOf(userId, Json.arrOrEmpty(slot, "items"), cache);
                double favKcal = kcalOf(userId, p.favorite().get("items"), cache);
                double factor = favKcal > 0 && slotKcal > 0 ? Math.min(1.6, Math.max(0.6, slotKcal / favKcal)) : 1;
                ArrayNode items = Json.arr();
                for (JsonNode it : p.favorite().get("items")) {
                    items.add(Json.obj("foodId", it.get("foodRef"), "grams", roundGrams(it.get("grams").asDouble() * factor)));
                }
                slot.put("title", p.title());
                slot.set("items", items);
                slot.remove("recipeId");
            }
            slot.put("favoriteId", p.id());
            used.add(p.id());
        }
        return used;
    }

    /** Zeilen für den Prompt des Essensplans (leer, wenn es keine Favoriten gibt). */
    public static List<String> promptLines(List<Pick> picks, List<ObjectNode> foods, List<String> previousTitles, List<String> dates,
                                           Map<String, JsonNode> foodNames) {
        List<String> lines = new ArrayList<>();
        if (!picks.isEmpty()) {
            lines.add("Lieblingsgerichte des Nutzers – fest eingeplant. Übernimm an diesen Stellen Titel und Zutaten genau so");
            lines.add("(Mengen darfst du anpassen) und plane den Rest des Tages passend dazu:");
            for (Pick p : picks) {
                List<String> parts = new ArrayList<>();
                for (JsonNode it : p.favorite().get("items")) {
                    JsonNode food = foodNames.get(it.get("foodRef").asText());
                    parts.add(it.get("foodRef").asText() + (food != null ? " (" + food.path("name").asText() + ")" : "") + " " + it.get("grams").asText() + " g");
                }
                String date = p.day() < dates.size() ? dates.get(p.day()) : "Tag " + (p.day() + 1);
                lines.add("- " + date + ", " + p.meal() + ": " + p.title() + " – " + String.join(", ", parts));
            }
        }
        if (!foods.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (ObjectNode f : foods) names.add(f.get("ref").asText() + " (" + f.get("name").asText() + ")");
            lines.add("Lieblingslebensmittel – baue sie über die Woche verteilt ein, jedes etwa ein- bis dreimal, aber nicht in jede Mahlzeit: "
                    + String.join(", ", names) + ".");
        }
        if (!previousTitles.isEmpty()) {
            lines.add("Diese Gerichte gab es im letzten Plan – wiederhole sie diese Woche nicht (außer den fest eingeplanten Lieblingsgerichten): "
                    + String.join("; ", previousTitles) + ".");
        }
        return lines;
    }
}
