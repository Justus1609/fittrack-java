package de.fittrack.service.food;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.NutritionRepository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Zentrale Stelle für Lebensmitteldaten (Port von server/services/food/index.js).
 * Kombiniert die eigenen Lebensmittel des Nutzers, die lokale Lebensmitteldatenbank (deutsch),
 * USDA FoodData Central (englisch, mit Key) und Open Food Facts (Barcodes, ohne Key).
 */
public final class FoodService {

    private FoodService() {
    }

    /** Welche Quellen aktiv sind (für Hinweise in der Oberfläche und den Admin-Bereich). */
    public static ObjectNode foodSources() {
        return Json.obj(
                "local", Json.obj("label", LocalFoodProvider.LABEL, "language", "de"),
                "usda", Json.obj("label", UsdaProvider.LABEL, "configured", UsdaProvider.configured(), "language", "en"),
                "off", Json.obj("label", OpenFoodFactsProvider.LABEL, "configured", true, "language", "de/en", "barcode", true));
    }

    static ObjectNode toCustomFood(JsonNode food) {
        JsonNode portion = food.get("portionGrams");
        ArrayNode portions = Json.arr();
        if (Json.truthy(portion)) portions.add(Json.obj("label", "1 Portion", "grams", portion));
        JsonNode diet = food.get("diet");
        return Json.obj(
                "ref", "custom:" + food.get("id").asText(),
                "provider", "custom",
                "providerId", food.get("id").asText(),
                "name", food.get("name"),
                "category", "Eigene Lebensmittel",
                "per100", food.get("per100"),
                "diet", diet == null || diet.isNull() ? "omni" : diet,
                "allergens", Json.arr(),
                "portions", portions,
                "source", "Eigenes Lebensmittel");
    }

    /**
     * Sucht in allen Quellen. USDA-Fehler blockieren die Suche nicht: Dann gibt es nur lokale
     * Treffer und "external" beschreibt das Problem.
     */
    public static ObjectNode searchFoods(long userId, String query) {
        String q = LocalFoodProvider.normalizeText(query);
        List<ObjectNode> local = new ArrayList<>();
        for (ObjectNode f : NutritionRepository.listCustomFoods(userId)) {
            if (LocalFoodProvider.normalizeText(Json.str(f, "name")).contains(q)) local.add(toCustomFood(f));
        }
        local.addAll(LocalFoodProvider.search(query));
        if (local.size() > 15) local = new ArrayList<>(local.subList(0, 15));

        ObjectNode external = Json.obj("provider", "usda", "label", UsdaProvider.LABEL, "status", "off");
        List<ObjectNode> usda = new ArrayList<>();
        if (UsdaProvider.configured() && q.length() >= 3) {
            UsdaProvider.SearchResult result = UsdaProvider.searchSafely(query, external);
            if (result != null) usda = result.foods().subList(0, Math.min(25, result.foods().size()));
        } else if (UsdaProvider.configured()) {
            external.put("status", "skipped"); // zu kurzer Suchbegriff
        }
        List<ObjectNode> foods = new ArrayList<>(local);
        foods.addAll(usda);
        return Json.obj("foods", Json.arr(foods), "external", external);
    }

    /** Lädt ein Lebensmittel anhand seiner Referenz „anbieter:id“ (z. B. „mock:haferflocken“, „off:4000417025005“). */
    public static JsonNode getFood(long userId, String ref) {
        String s = String.valueOf(ref);
        int colon = s.indexOf(':');
        String provider = colon < 0 ? s : s.substring(0, colon);
        String id = colon < 0 ? "" : s.substring(colon + 1);
        if (id.isEmpty()) return null;
        if (provider.equals("custom")) {
            double n = Js.toNumber(id);
            if (!Double.isFinite(n) || n != Math.rint(n)) return null;
            ObjectNode food = NutritionRepository.getCustomFood(userId, (long) n);
            return food == null ? null : toCustomFood(food);
        }
        if (provider.equals(LocalFoodProvider.ID)) return LocalFoodProvider.getById(id);
        if (provider.equals(UsdaProvider.ID)) {
            JsonNode cached = NutritionRepository.getCachedFood(provider, id);
            if (cached != null) return cached;
            ObjectNode food = UsdaProvider.getById(id);
            if (food != null) NutritionRepository.cacheFood(provider, id, food);
            return food;
        }
        if (provider.equals(OpenFoodFactsProvider.ID)) {
            if (!OpenFoodFactsProvider.validBarcode(id)) return null;
            JsonNode cached = NutritionRepository.getCachedFood(provider, id);
            if (cached != null) return cached;
            ObjectNode food = OpenFoodFactsProvider.getByBarcode(id);
            if (food != null) NutritionRepository.cacheFood(provider, id, food);
            return food;
        }
        return null;
    }

    /** Produkt zu einem gescannten Barcode (Open Food Facts, mit Zwischenspeicher) oder null. */
    public static JsonNode getByBarcode(long userId, String barcode) {
        return getFood(userId, OpenFoodFactsProvider.ID + ":" + barcode);
    }

    /**
     * „Zuletzt verwendet“: die häufigsten Lebensmittel aus dem eigenen Tagebuch der letzten Tage,
     * mit der zuletzt eingetragenen Menge als Portionsvorschlag.
     */
    public static List<ObjectNode> recentFoods(long userId, int days, int limit) {
        String today = Dates.todayIso();
        Map<String, ObjectNode> byRef = new LinkedHashMap<>();
        for (ObjectNode e : NutritionRepository.listLogEntries(userId, Dates.addDays(today, -(days - 1)), today)) {
            String ref = Json.str(e, "foodRef");
            if (ref == null || !Json.truthy(e.get("grams"))) continue;
            ObjectNode agg = byRef.get(ref);
            if (agg == null) {
                agg = Json.obj("ref", ref, "name", e.get("name"), "per100", e.get("per100"), "count", 0, "lastDate", e.get("date"), "lastGrams", e.get("grams"));
                byRef.put(ref, agg);
            }
            agg.put("count", agg.get("count").asInt() + 1);
            if (e.get("date").asText().compareTo(agg.get("lastDate").asText()) >= 0) {
                agg.set("lastDate", e.get("date"));
                agg.set("lastGrams", e.get("grams"));
            }
        }
        List<ObjectNode> sorted = new ArrayList<>(byRef.values());
        sorted.sort((a, b) -> {
            int c = Integer.compare(b.get("count").asInt(), a.get("count").asInt());
            return c != 0 ? c : b.get("lastDate").asText().compareTo(a.get("lastDate").asText());
        });
        List<ObjectNode> out = new ArrayList<>();
        for (ObjectNode agg : sorted) {
            if (out.size() >= limit) break;
            String ref = agg.get("ref").asText();
            JsonNode food = null;
            try {
                // Zwischengespeicherte und lokale Einträge sind sofort da; externe nicht extra nachladen
                if (!ref.startsWith(UsdaProvider.ID + ":") && !ref.startsWith(OpenFoodFactsProvider.ID + ":")) food = getFood(userId, ref);
                else food = NutritionRepository.getCachedFood(ref.substring(0, ref.indexOf(':')), ref.substring(ref.indexOf(':') + 1));
            } catch (RuntimeException ignored) {
                food = null;
            }
            ObjectNode item = food instanceof ObjectNode f ? f.deepCopy() : Json.obj(
                    "ref", ref, "provider", ref.substring(0, Math.max(0, ref.indexOf(':'))), "providerId", ref.substring(ref.indexOf(':') + 1),
                    "name", agg.get("name"), "category", "Zuletzt verwendet", "per100", agg.get("per100"), "diet", null, "allergens", Json.arr(),
                    "portions", Json.arr(), "source", "Eigenes Tagebuch");
            if (item.get("per100") == null || item.get("per100").isNull()) continue;
            ArrayNode portions = Json.arr();
            portions.add(Json.obj("label", "Wie zuletzt", "grams", agg.get("lastGrams")));
            for (JsonNode p : Json.arrOrEmpty(item, "portions")) portions.add(p);
            item.set("portions", portions);
            item.set("usage", Json.obj("count", agg.get("count"), "lastDate", agg.get("lastDate"), "lastGrams", agg.get("lastGrams")));
            out.add(item);
        }
        return out;
    }

    /** Nährwerte für eine Menge in Gramm – berechnet der Server, nicht der Browser oder die KI. */
    public static ObjectNode nutrientsFor(JsonNode food, double grams) {
        double f = grams / 100;
        JsonNode per100 = food.get("per100");
        return Json.obj(
                "kcal", Math.round(per100.get("kcal").asDouble() * f),
                "protein", Js.round1(per100.get("protein").asDouble() * f),
                "carbs", Js.round1(per100.get("carbs").asDouble() * f),
                "fat", Js.round1(per100.get("fat").asDouble() * f));
    }
}
