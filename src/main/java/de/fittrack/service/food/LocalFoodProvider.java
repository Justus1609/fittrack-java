package de.fittrack.service.food;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Deutsche Lebensmitteldatenbank (lokale JSON-Dateien, Nährwerte gerundet nach BLS/USDA) –
 * Port von server/services/food/mockProvider.js. Im Original heißt der Anbieter „mock“;
 * Referenzen wie "mock:haferflocken" bleiben deshalb gleich.
 */
public final class LocalFoodProvider {

    public static final String ID = "mock";
    public static final String LABEL = "Beispiel-Lebensmitteldatenbank";

    private static final ArrayNode FOODS = load("/food/foods.json");
    private static final ArrayNode RECIPES = load("/food/recipes.json");
    private static final Map<String, JsonNode> BY_ID = new HashMap<>();
    private static final Pattern JS_WHITESPACE = Pattern.compile("[\\s\\u000B\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+");

    static {
        for (JsonNode f : FOODS) BY_ID.put(f.get("id").asText(), f);
    }

    private LocalFoodProvider() {
    }

    private static ArrayNode load(String resource) {
        try (InputStream in = LocalFoodProvider.class.getResourceAsStream(resource)) {
            if (in == null) throw new IllegalStateException(resource + " fehlt im Klassenpfad");
            return (ArrayNode) Json.MAPPER.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Vereinheitlicht Text für die Suche (Umlaute, Groß-/Kleinschreibung, Akzente). */
    public static String normalizeText(String text) {
        String s = String.valueOf(text).toLowerCase(Locale.ROOT)
                .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss");
        return Js.trim(Js.stripAccents(s));
    }

    /** Einheitliches Format, das alle Anbieter zurückgeben. */
    static ObjectNode toFood(JsonNode raw) {
        JsonNode fiber = raw.get("fiber");
        return Json.obj(
                "ref", "mock:" + raw.get("id").asText(),
                "provider", "mock",
                "providerId", raw.get("id").asText(),
                "name", raw.get("name").asText(),
                "category", raw.get("category").asText(),
                "per100", Json.obj("kcal", raw.get("kcal"), "protein", raw.get("protein"), "carbs", raw.get("carbs"), "fat", raw.get("fat"),
                        "fiber", fiber == null || fiber.isNull() ? Json.num(0) : fiber),
                "diet", raw.get("diet"),
                "allergens", raw.has("allergens") && !raw.get("allergens").isNull() ? raw.get("allergens").deepCopy() : Json.arr(),
                "portions", raw.has("portions") && !raw.get("portions").isNull() ? raw.get("portions").deepCopy() : Json.arr(),
                "source", "Beispieldaten");
    }

    public static List<ObjectNode> search(String query, int limit) {
        String q = normalizeText(query);
        if (q.isEmpty()) return List.of();
        String[] words = JS_WHITESPACE.split(q);
        record Hit(JsonNode food, double score) {
        }
        List<Hit> hits = new ArrayList<>();
        for (JsonNode f : FOODS) {
            String name = normalizeText(f.get("name").asText());
            String category = normalizeText(f.get("category").asText());
            boolean all = true;
            for (String w : words) {
                if (!name.contains(w) && !category.contains(w)) {
                    all = false;
                    break;
                }
            }
            if (!all) continue;
            double score = (name.startsWith(q) ? 0 : 1) + (name.contains(q) ? 0 : 1) + name.length() / 100.0;
            hits.add(new Hit(f, score));
        }
        hits.sort(Comparator.comparingDouble(Hit::score));
        List<ObjectNode> out = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, hits.size()); i++) out.add(toFood(hits.get(i).food()));
        return out;
    }

    public static List<ObjectNode> search(String query) {
        return search(query, 25);
    }

    public static ObjectNode getById(String id) {
        JsonNode raw = BY_ID.get(id);
        return raw == null ? null : toFood(raw);
    }

    /** Alle Lebensmittel (im gemeinsamen Format) und Rezepte – für den Essensplan-Generator. */
    public static ObjectNode catalog() {
        ArrayNode foods = Json.arr();
        for (JsonNode f : FOODS) foods.add(toFood(f));
        return Json.obj("foods", foods, "recipes", RECIPES.deepCopy());
    }
}
