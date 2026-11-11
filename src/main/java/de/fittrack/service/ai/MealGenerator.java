package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.Json;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Regelbasierter Essensplan-Generator („Vorlagen-Generator“, ohne KI) – Port von mealGenerator.js.
 *
 * Wählt Rezepte passend zu Ernährungsform und Ausschlüssen und skaliert die Portionen auf das
 * Kalorienziel der jeweiligen Mahlzeit. Ausgabeformat = KI-Format (siehe {@link Schemas}):
 * pro Mahlzeit nur Lebensmittel-Referenz + Gramm. Die Nährwerte rechnet danach der Server nach.
 */
public final class MealGenerator {

    private MealGenerator() {
    }

    /** Eine Mahlzeit mit ihrem Anteil am Tagesziel. */
    public record Share(String meal, double share) {
    }

    /** Verteilung des Tagesziels auf die Mahlzeiten. */
    public static final Map<Integer, List<Share>> MEAL_SPLITS = Map.of(
            3, List.of(new Share("breakfast", 0.3), new Share("lunch", 0.4), new Share("dinner", 0.3)),
            4, List.of(new Share("breakfast", 0.25), new Share("lunch", 0.35), new Share("dinner", 0.3), new Share("snack", 0.1)),
            5, List.of(new Share("breakfast", 0.25), new Share("snack", 0.1), new Share("lunch", 0.3), new Share("snack", 0.1),
                    new Share("dinner", 0.25)));

    public static List<Share> splitFor(int mealsPerDay) {
        List<Share> split = MEAL_SPLITS.get(mealsPerDay);
        return split != null ? split : MEAL_SPLITS.get(4);
    }

    private static final Map<String, Integer> DIET_RANK = Map.of("vegan", 0, "vegetarian", 1, "omni", 2);
    private static final Map<String, Integer> ALLOWED_RANK = Map.of("vegan", 0, "vegetarian", 1, "all", 2);

    /** Fehler, wenn es mit den Einschränkungen nicht genug Rezepte gibt (code NO_RECIPES im Original). */
    public static final class NoRecipesException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NoRecipesException() {
            super("Mit diesen Einschränkungen gibt es nicht genug passende Rezepte.");
        }
    }

    private static <T> List<T> shuffle(List<T> items, DoubleSupplier random) {
        List<T> a = new ArrayList<>(items);
        for (int i = a.size() - 1; i > 0; i -= 1) {
            int j = (int) Math.floor(random.getAsDouble() * (i + 1));
            T tmp = a.get(i);
            a.set(i, a.get(j));
            a.set(j, tmp);
        }
        return a;
    }

    private static double[] recipeNutrients(JsonNode items, Map<String, JsonNode> foodMap) {
        double kcal = 0;
        double protein = 0;
        for (JsonNode it : items) {
            JsonNode f = foodMap.get(it.get("food").asText());
            double grams = it.get("grams").asDouble();
            kcal += (f.get("per100").get("kcal").asDouble() * grams) / 100;
            protein += (f.get("per100").get("protein").asDouble() * grams) / 100;
        }
        return new double[] {kcal, protein};
    }

    /** Passt ein Lebensmittel zu Ernährungsform und Ausschlüssen? */
    public static boolean foodAllowed(JsonNode food, String diet, List<String> exclude) {
        Integer rank = DIET_RANK.get(Json.str(food, "diet"));
        Integer allowed = ALLOWED_RANK.get(diet);
        // undefined > x ist in JavaScript immer falsch
        if (rank != null && allowed != null && rank > allowed) return false;
        for (JsonNode a : Json.arrOrEmpty(food, "allergens")) if (exclude.contains(a.asText())) return false;
        return true;
    }

    private static boolean isAllowed(JsonNode recipe, Map<String, JsonNode> foodMap, String diet, List<String> exclude) {
        for (JsonNode it : recipe.get("items")) {
            JsonNode f = foodMap.get(it.get("food").asText());
            if (f == null || !foodAllowed(f, diet, exclude)) return false;
        }
        return true;
    }

    /** Skaliert ein Rezept auf ein Kalorienziel. Kleine Mengen (Öl, Samen) auf 1 g, sonst auf 5 g gerundet. */
    private static ArrayNode scaleRecipe(JsonNode recipe, double targetKcal, Map<String, JsonNode> foodMap) {
        double[] base = recipeNutrients(recipe.get("items"), foodMap);
        double factor = Math.min(2.2, Math.max(0.5, targetKcal / base[0]));
        ArrayNode out = Json.arr();
        for (JsonNode it : recipe.get("items")) {
            double scaled = it.get("grams").asDouble() * factor;
            double rounded = scaled < 20 ? Math.max(1, Math.round(scaled)) : Math.max(5, Math.round(scaled / 5) * 5);
            out.add(Json.obj("foodId", foodMap.get(it.get("food").asText()).get("ref").asText(), "grams", rounded));
        }
        return out;
    }

    private static int compareJs(double diff) {
        return diff < 0 ? -1 : diff > 0 ? 1 : 0;
    }

    /**
     * @param days        Ziele je Tag [{ date, kcal, protein }] (vom Server berechnet)
     * @param diet        all | vegetarian | vegan
     * @param mealsPerDay 3 | 4 | 5
     * @param exclude     Allergene, z. B. ["lactose", "nuts"]
     * @param catalog     { foods, recipes } aus der Lebensmitteldatenbank
     */
    public static ObjectNode generateMealPlan(List<? extends JsonNode> days, String diet, int mealsPerDay, List<String> exclude,
                                              JsonNode catalog, DoubleSupplier random) {
        Map<String, JsonNode> foodMap = new HashMap<>();
        for (JsonNode f : catalog.get("foods")) foodMap.put(f.get("providerId").asText(), f);
        List<String> excl = exclude == null ? List.of() : exclude;
        List<JsonNode> allowed = new ArrayList<>();
        for (JsonNode r : catalog.get("recipes")) if (isAllowed(r, foodMap, diet, excl)) allowed.add(r);
        List<Share> split = splitFor(mealsPerDay);

        // Pro Mahlzeitentyp eine gemischte Liste, die reihum verwendet wird → wenig Wiederholungen
        Map<String, List<JsonNode>> pools = new LinkedHashMap<>();
        Map<String, Integer> cursor = new HashMap<>();
        for (Share s : split) {
            if (!pools.containsKey(s.meal())) {
                List<JsonNode> matching = new ArrayList<>();
                for (JsonNode r : allowed) {
                    for (JsonNode m : r.get("meals")) {
                        if (m.asText().equals(s.meal())) {
                            matching.add(r);
                            break;
                        }
                    }
                }
                pools.put(s.meal(), shuffle(matching, random));
            }
            cursor.putIfAbsent(s.meal(), 0);
        }
        for (List<JsonNode> list : pools.values()) if (list.isEmpty()) throw new NoRecipesException();

        ArrayNode outDays = Json.arr();
        for (JsonNode target : days) {
            double targetKcal = target.get("kcal").asDouble();
            List<ObjectNode> meals = new ArrayList<>();
            for (Share s : split) {
                List<JsonNode> pool = pools.get(s.meal());
                JsonNode recipe = pool.get(cursor.get(s.meal()) % pool.size());
                cursor.put(s.meal(), cursor.get(s.meal()) + 1);
                meals.add(Json.obj("meal", s.meal(), "title", recipe.get("title").asText(), "recipeId", recipe.get("id").asText(),
                        "items", scaleRecipe(recipe, targetKcal * s.share(), foodMap)));
            }

            // Zu wenig Eiweiß? Dann einen Snack gegen den eiweißreichsten erlaubten Snack tauschen.
            double protein = 0;
            for (ObjectNode m : meals) {
                double mealProtein = 0;
                for (JsonNode it : m.get("items")) {
                    JsonNode f = foodMap.get(it.get("foodId").asText().split(":")[1]);
                    mealProtein = mealProtein + (f.get("per100").get("protein").asDouble() * it.get("grams").asDouble()) / 100;
                }
                protein = protein + mealProtein;
            }
            int snackIndex = -1;
            for (int i = 0; i < meals.size(); i++) {
                if (meals.get(i).get("meal").asText().equals("snack")) {
                    snackIndex = i;
                    break;
                }
            }
            if (protein < target.get("protein").asDouble() * 0.8 && snackIndex >= 0) {
                List<JsonNode> snacks = new ArrayList<>(pools.get("snack"));
                snacks.sort((a, b) -> {
                    double[] na = recipeNutrients(a.get("items"), foodMap);
                    double[] nb = recipeNutrients(b.get("items"), foodMap);
                    return compareJs(nb[1] / nb[0] - na[1] / na[0]);
                });
                JsonNode best = snacks.get(0);
                double share = split.get(snackIndex).share();
                meals.set(snackIndex, Json.obj("meal", "snack", "title", best.get("title").asText(), "recipeId", best.get("id").asText(),
                        "items", scaleRecipe(best, targetKcal * share, foodMap)));
            }
            outDays.add(Json.obj("date", target.get("date").asText(), "meals", Json.arr(meals)));
        }

        return Json.obj(
                "title", "Essensplan für " + outDays.size() + " Tage",
                "notes", "Portionen sind auf dein Tagesziel skaliert. An Trainingstagen sind sie etwas größer.",
                "days", outDays);
    }
}
