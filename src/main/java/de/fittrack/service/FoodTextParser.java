package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.service.food.FoodService;
import de.fittrack.service.food.LocalFoodProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tagebucheintrag in natürlicher Sprache (Erweiterung F2):
 * „Zwei Eier, eine Scheibe Vollkornbrot und 200 g Skyr“ → Lebensmittel der Datenbank mit Gramm.
 *
 * Wie beim Essensplan gilt „KI wählt, Server rechnet“: Die KI (oder ohne KI ein Stichwort-Abgleich)
 * ordnet nur Lebensmittel und Mengen zu, die Nährwerte rechnet der Server. Gespeichert wird erst,
 * wenn der Nutzer die Vorschau bestätigt.
 */
public final class FoodTextParser {

    public static final int MAX_TEXT = 500;
    private static final int MAX_ITEMS = 12;

    private FoodTextParser() {
    }

    /** Ein erkanntes Lebensmittel (vor dem Anreichern mit Nährwerten). */
    public record Match(String text, String foodRef, double grams) {
    }

    // ------------------------------------------------------------------ ohne KI: Stichwörter

    private static final Map<String, Double> NUMBER_WORDS = Map.ofEntries(
            Map.entry("ein", 1.0), Map.entry("eine", 1.0), Map.entry("einen", 1.0), Map.entry("einem", 1.0), Map.entry("einer", 1.0),
            Map.entry("zwei", 2.0), Map.entry("drei", 3.0), Map.entry("vier", 4.0), Map.entry("fuenf", 5.0), Map.entry("sechs", 6.0),
            Map.entry("halb", 0.5), Map.entry("halbe", 0.5), Map.entry("halben", 0.5), Map.entry("halbes", 0.5), Map.entry("paar", 2.0));

    /** Einheiten → Stichwort, das in der Portionsbezeichnung vorkommt (oder feste Gramm bei g/ml). */
    private static final Map<String, String> UNIT_PORTION = Map.ofEntries(
            Map.entry("scheibe", "Scheibe"), Map.entry("scheiben", "Scheibe"),
            Map.entry("glas", "Glas"), Map.entry("glaeser", "Glas"),
            Map.entry("becher", "Becher"), Map.entry("tasse", "Tasse"), Map.entry("tassen", "Tasse"),
            Map.entry("el", "EL"), Map.entry("essloeffel", "EL"), Map.entry("tl", "TL"), Map.entry("teeloeffel", "TL"),
            Map.entry("handvoll", "Handvoll"), Map.entry("stueck", "Stück"), Map.entry("portion", "Portion"), Map.entry("portionen", "Portion"),
            Map.entry("schale", "Schale"), Map.entry("riegel", "Riegel"), Map.entry("filet", "Filet"), Map.entry("dose", "Dose"));

    private static final Pattern SPLIT = Pattern.compile("\\s*(?:,|;|\\+|\\bund\\b|\\bmit\\b|\\bsowie\\b|\\n)\\s*", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern GRAMS = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(kg|g|gramm|ml|l)\\b");
    private static final Pattern NUMBER = Pattern.compile("^(\\d+(?:[.,]\\d+)?)\\s*(?:x\\s*)?");

    private static String normalize(String s) {
        return LocalFoodProvider.normalizeText(s);
    }

    /** Einfacher Plural/Fallabgleich: „eier“ → „ei“, „bananen“ → „banane“, „apfel“ bleibt. */
    private static List<String> variants(String word) {
        List<String> out = new ArrayList<>(List.of(word));
        for (String suffix : List.of("en", "er", "n", "e", "s")) {
            if (word.length() >= suffix.length() + 2 && word.endsWith(suffix)) out.add(word.substring(0, word.length() - suffix.length()));
        }
        return out;
    }

    /** Häufige Wörter, die nicht im Namen des Lebensmittels stehen. */
    private static final Map<String, String> SYNONYMS = Map.ofEntries(
            Map.entry("ei", "huehnerei"), Map.entry("eier", "huehnerei"), Map.entry("spiegelei", "huehnerei"), Map.entry("spiegeleier", "huehnerei"),
            Map.entry("ruehrei", "huehnerei"), Map.entry("brot", "vollkornbrot"), Map.entry("toastbrot", "vollkorntoast"),
            Map.entry("joghurt", "naturjoghurt"), Map.entry("quark", "magerquark"), Map.entry("haehnchen", "haehnchenbrust"),
            Map.entry("kaffee", "kaffee, schwarz"), Map.entry("milch", "milch 1,5"), Map.entry("wasser", "__none__"));

    /** Bestes Lebensmittel für einen Ausdruck wie „vollkornbrot“ (oder null). */
    static ObjectNode findFood(String phrase) {
        String p = phrase.trim();
        if (p.length() < 2) return null;
        String synonym = SYNONYMS.get(p);
        if (synonym != null) p = synonym;
        if (p.equals("__none__")) return null;
        List<ObjectNode> hits = LocalFoodProvider.search(p, 1);
        if (!hits.isEmpty()) return hits.get(0);
        // Wortweise mit Grundformen probieren, längstes Wort zuerst („griechischer joghurt“ → „joghurt“)
        List<String> words = new ArrayList<>(List.of(p.split("\\s+")));
        words.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String w : words) {
            // Kurze Wörter („ein“, „mit“) passen zufällig in viele Namen („Weintrauben“)
            if (w.length() < 4 || NUMBER_WORDS.containsKey(w)) continue;
            for (String v : variants(w)) {
                String target = SYNONYMS.getOrDefault(v, v);
                if (target.equals("__none__")) continue;
                hits = LocalFoodProvider.search(target, 1);
                if (!hits.isEmpty()) return hits.get(0);
            }
        }
        return null;
    }

    private static Double portionGrams(JsonNode food, String keyword) {
        for (JsonNode portion : Json.arrOrEmpty(food, "portions")) {
            String label = portion.get("label").asText();
            if (keyword == null || label.contains(keyword)) return portion.get("grams").asDouble();
        }
        return null;
    }

    /** Stichwort-Abgleich ohne KI: zerlegt den Text an Kommas und „und“, erkennt Mengen und Einheiten. */
    public static List<Match> parseWithoutAi(String text, List<String> unmatched) {
        List<Match> out = new ArrayList<>();
        for (String rawChunk : SPLIT.split(text)) {
            // Füllwörter am Anfang („dazu“, „etwas“, „noch“) zuerst entfernen, dann Menge und Einheit lesen
            String chunk = normalize(rawChunk).replaceFirst("^((dazu|noch|etwas|bisschen|ein bisschen|und)\\s+)+", "");
            if (chunk.isEmpty()) continue;
            if (out.size() >= MAX_ITEMS) break;
            Double grams = null;
            double amount = 1;
            String unitKeyword = null;

            Matcher g = GRAMS.matcher(chunk);
            if (g.find()) {
                double value = Js.toNumber(g.group(1).replace(',', '.'));
                String unit = g.group(2);
                grams = unit.equals("kg") || unit.equals("l") ? value * 1000 : value;
                chunk = (chunk.substring(0, g.start()) + " " + chunk.substring(g.end())).trim();
            } else {
                Matcher n = NUMBER.matcher(chunk);
                if (n.find()) {
                    amount = Js.toNumber(n.group(1).replace(',', '.'));
                    chunk = chunk.substring(n.end()).trim();
                } else {
                    String first = chunk.split("\\s+")[0];
                    if (NUMBER_WORDS.containsKey(first)) {
                        amount = NUMBER_WORDS.get(first);
                        chunk = chunk.substring(first.length()).trim();
                    }
                }
                String[] words = chunk.split("\\s+");
                if (words.length > 1 && UNIT_PORTION.containsKey(words[0])) {
                    unitKeyword = UNIT_PORTION.get(words[0]);
                    chunk = chunk.substring(words[0].length()).trim();
                }
            }

            ObjectNode food = findFood(chunk);
            if (food == null) {
                unmatched.add(rawChunk.trim());
                continue;
            }
            if (grams == null) {
                Double portion = portionGrams(food, unitKeyword);
                if (portion == null) portion = portionGrams(food, null);
                grams = amount * (portion != null ? portion : 100);
            }
            grams = (double) Math.max(1, Math.min(3000, Math.round(grams)));
            out.add(new Match(rawChunk.trim(), food.get("ref").asText(), grams));
        }
        return out;
    }

    // ------------------------------------------------------------------ Ergebnis

    /** Ergänzt die Treffer um Name und Nährwerte (rechnet der Server, nicht die KI). */
    public static ArrayNode enrich(long userId, List<Match> matches) {
        ArrayNode items = Json.arr();
        for (Match m : matches) {
            JsonNode food = FoodService.getFood(userId, m.foodRef());
            if (food == null) continue;
            ObjectNode item = Json.obj("text", m.text(), "foodRef", m.foodRef(), "name", food.get("name"), "grams", m.grams(),
                    "per100", food.get("per100"), "category", food.get("category"));
            item.setAll(FoodService.nutrientsFor(food, m.grams()));
            items.add(item);
        }
        return items;
    }

    /** Liste der erlaubten Lebensmittel für die KI (wie beim Essensplan: foodId als Enum). */
    public static List<ObjectNode> catalogForAi() {
        List<ObjectNode> foods = new ArrayList<>();
        for (JsonNode f : LocalFoodProvider.catalog().get("foods")) foods.add((ObjectNode) f);
        return foods;
    }
}
