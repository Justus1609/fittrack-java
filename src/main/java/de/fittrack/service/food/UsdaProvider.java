package de.fittrack.service.food;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.NutritionRepository;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lebensmittel-API: USDA FoodData Central (https://fdc.nal.usda.gov) – Port von usdaProvider.js.
 *
 * - Kostenlos, Daten gemeinfrei (CC0), Quelle wird in der App genannt.
 * - Nur englische Namen: deutsche Suchbegriffe übersetzt {@link UsdaTerms}.
 * - Nährwerte gelten pro 100 g. Gefundene Lebensmittel werden in food_cache gespeichert.
 * - Der API-Key geht nur im Header an USDA (nicht in der URL, damit er in keinem Log landet).
 */
public final class UsdaProvider {

    public static final String ID = "usda";
    public static final String LABEL = "USDA FoodData Central";

    private static final Logger LOG = Logger.getLogger(UsdaProvider.class.getName());
    private static final String DEFAULT_API_BASE = "https://api.nal.usda.gov/fdc/v1";
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    // Markenprodukte („Branded“) sind US-Produkte und in Deutschland meist nicht erhältlich.
    private static final List<String> DATA_TYPES = List.of("Foundation", "SR Legacy", "Survey (FNDDS)");
    private static final int PAGE_SIZE = 25;

    /** Entsteht erst bei der ersten Anfrage und wird beim Herunterfahren geschlossen (kein Thread bleibt nach dem Redeploy). */
    private static HttpClient http;

    private static synchronized HttpClient client() {
        if (http == null) http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
        return http;
    }

    /** Beim Herunterfahren der Anwendung: Client freigeben (siehe {@link de.fittrack.lib.HttpClients#close}). */
    public static synchronized void shutdown() {
        de.fittrack.lib.HttpClients.close(http);
        http = null;
    }

    // Nährstoffe: ID (neu) bzw. Nummer (alt) laut FoodData Central
    private record Nutrient(int[] ids, List<String> numbers) {
    }

    private static final Nutrient KCAL = new Nutrient(new int[] {1008, 2047, 2048}, List.of("208", "957", "958"));
    private static final Nutrient KJ = new Nutrient(new int[] {1062}, List.of("268"));
    private static final Nutrient PROTEIN = new Nutrient(new int[] {1003}, List.of("203"));
    private static final Nutrient FAT = new Nutrient(new int[] {1004}, List.of("204"));
    private static final Nutrient CARBS = new Nutrient(new int[] {1005}, List.of("205"));
    private static final Nutrient FIBER = new Nutrient(new int[] {1079}, List.of("291"));

    private UsdaProvider() {
    }

    public static boolean configured() {
        return AppConfig.get().food.usdaConfigured();
    }

    private static String apiBase() {
        String base = AppConfig.get().food.usdaBaseUrl;
        return base != null ? base : DEFAULT_API_BASE;
    }

    // ------------------------------------------------------------------ HTTP

    private static JsonNode request(String path, JsonNode body) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(apiBase() + path))
                .timeout(TIMEOUT)
                .header("X-Api-Key", AppConfig.get().food.usdaApiKey())
                .header("Accept", "application/json");
        if (body != null) b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body)));
        else b.GET();
        HttpResponse<String> res;
        try {
            res = client().send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new HttpError(502, "USDA FoodData Central ist gerade nicht erreichbar.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HttpError(502, "USDA FoodData Central ist gerade nicht erreichbar.");
        }
        int status = res.statusCode();
        if (status == 404) return null;
        if (status < 200 || status >= 300) {
            LOG.warning("[USDA] " + path.split("\\?")[0] + " → HTTP " + status);
            if (status == 401 || status == 403) throw new HttpError(502, "USDA-Suche nicht verfügbar: Der API-Key wurde abgelehnt.");
            if (status == 429) throw new HttpError(429, "USDA-Abfragelimit erreicht. Bitte später erneut versuchen.");
            throw new HttpError(502, "USDA FoodData Central ist gerade nicht erreichbar.");
        }
        return Json.parse(res.body());
    }

    // ------------------------------------------------------------------ Umrechnung ins FitTrack-Format

    private static JsonNode valueOf(JsonNode hit) {
        if (hit == null) return null;
        JsonNode v = hit.get("value");
        if (v == null || v.isNull()) v = hit.get("amount");
        return v;
    }

    private static boolean finite(JsonNode v) {
        return v != null && v.isNumber() && Double.isFinite(v.doubleValue());
    }

    /** Liest einen Nährwert aus beiden USDA-Formaten (Suche: nutrientId/value, Details: nutrient.id/amount). */
    private static Double nutrient(JsonNode list, Nutrient n) {
        for (int id : n.ids()) {
            JsonNode hit = null;
            for (JsonNode x : list) {
                JsonNode nid = x.get("nutrientId");
                if (nid == null || nid.isNull()) nid = x.path("nutrient").get("id");
                if (nid != null && nid.isNumber() && nid.doubleValue() == id) {
                    hit = x;
                    break;
                }
            }
            JsonNode value = valueOf(hit);
            if (finite(value)) return value.doubleValue();
        }
        JsonNode hit = null;
        for (JsonNode x : list) {
            JsonNode num = x.get("nutrientNumber");
            if (num == null || num.isNull()) num = x.path("nutrient").get("number");
            if (num == null || num.isNull()) num = x.get("number");
            if (n.numbers().contains(Js.text(num))) {
                hit = x;
                break;
            }
        }
        JsonNode value = valueOf(hit);
        return finite(value) ? value.doubleValue() : null;
    }

    private static final Pattern WS = Pattern.compile("[\\s\\u000B\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+");

    /** „OATS, ROLLED“ → „Oats, rolled“ (manche Einträge sind komplett großgeschrieben). */
    private static String cleanName(JsonNode text) {
        String raw = text == null || text.isNull() || text.isMissingNode() ? "" : Js.text(text);
        String name = WS.matcher(Js.trim(raw)).replaceAll(" ");
        if (name.equals(name.toUpperCase(Locale.ROOT))) {
            return name.isEmpty() ? "" : name.substring(0, 1) + name.substring(1).toLowerCase(Locale.ROOT);
        }
        return name;
    }

    // Nur einfache Angaben übersetzen („1 cup“ → „1 Tasse“); längere bleiben englisch statt halb übersetzt.
    private static final Map<String, String> PORTION_UNITS = Map.ofEntries(
            Map.entry("cup", "Tasse"), Map.entry("cups", "Tassen"), Map.entry("tbsp", "EL"), Map.entry("tablespoon", "EL"),
            Map.entry("tsp", "TL"), Map.entry("teaspoon", "TL"), Map.entry("slice", "Scheibe"), Map.entry("slices", "Scheiben"),
            Map.entry("piece", "Stück"), Map.entry("pieces", "Stück"), Map.entry("serving", "Portion"),
            Map.entry("large", "großes Stück"), Map.entry("medium", "mittleres Stück"), Map.entry("small", "kleines Stück"));
    private static final Pattern PORTION = Pattern.compile(
            "^(\\d+(?:[.,/]\\d+)?)[\\s\\u000B\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+([a-z]+)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FOUR_DIGITS = Pattern.compile("^\\d{4,}$");
    private static final Pattern NOT_SPECIFIED = Pattern.compile("not specified|guideline", Pattern.CASE_INSENSITIVE);

    private static String translatePortion(String label) {
        Matcher m = PORTION.matcher(label);
        String unit = m.find() ? PORTION_UNITS.get(m.group(2).toLowerCase(Locale.ROOT)) : null;
        return unit != null ? m.group(1) + " " + unit : label;
    }

    private static boolean truthyText(JsonNode v) {
        return Json.truthy(v);
    }

    /** Portionen aus foodMeasures (Suche) bzw. foodPortions (Details); höchstens 4, ohne Platzhalter. */
    private static ArrayNode portionsOf(JsonNode raw) {
        JsonNode list = raw.get("foodMeasures");
        if (list == null || list.isNull()) list = raw.get("foodPortions");
        record Portion(String label, double grams, double order) {
        }
        List<Portion> portions = new ArrayList<>();
        if (list != null && list.isArray()) {
            for (JsonNode p : list) {
                JsonNode unitName = p.path("measureUnit").get("name");
                String unit = Json.truthy(unitName) && !"undetermined".equals(unitName.asText()) ? unitName.asText() : "";
                String label;
                if (truthyText(p.get("disseminationText"))) label = Js.text(p.get("disseminationText"));
                else if (truthyText(p.get("portionDescription"))) label = Js.text(p.get("portionDescription"));
                else {
                    List<String> parts = new ArrayList<>();
                    for (JsonNode x : new JsonNode[] {p.get("amount"), unit.isEmpty() ? null : Json.node(unit), p.get("modifier")}) {
                        if (Json.truthy(x) && !FOUR_DIGITS.matcher(Js.text(x)).find()) parts.add(Js.text(x));
                    }
                    label = String.join(" ", parts);
                }
                JsonNode gramWeight = p.get("gramWeight");
                double grams = finite(gramWeight) ? Math.round(gramWeight.doubleValue()) : Double.NaN;
                JsonNode order = p.get("rank");
                if (order == null || order.isNull()) order = p.get("sequenceNumber");
                double ord = order == null || order.isNull() ? 99 : order.asDouble();
                portions.add(new Portion(translatePortion(Js.trim(label)), grams, ord));
            }
        }
        List<Portion> filtered = new ArrayList<>();
        for (Portion p : portions) {
            if (!p.label().isEmpty() && p.grams() >= 1 && p.grams() <= 2000 && !NOT_SPECIFIED.matcher(p.label()).find()) filtered.add(p);
        }
        filtered.sort(Comparator.comparingDouble(Portion::order));
        Set<String> seen = new HashSet<>();
        ArrayNode out = Json.arr();
        for (Portion p : filtered) {
            if (!seen.add(p.label())) continue;
            if (out.size() >= 4) break;
            out.add(Json.obj("label", p.label(), "grams", p.grams()));
        }
        return out;
    }

    private static final Pattern NOT_INCLUDED = Pattern.compile("not included", Pattern.CASE_INSENSITIVE);

    private static String categoryOf(JsonNode raw) {
        JsonNode fc = raw.get("foodCategory");
        String category;
        if (fc != null && fc.isTextual()) category = fc.textValue();
        else {
            JsonNode d = fc == null ? null : fc.get("description");
            if (d == null || d.isNull()) d = raw.path("wweiaFoodCategory").get("wweiaFoodCategoryDescription");
            category = d == null || d.isNull() || d.isMissingNode() ? null : Js.text(d);
        }
        if (category != null && !category.isEmpty() && !NOT_INCLUDED.matcher(category).find()) return category;
        JsonNode dataType = raw.get("dataType");
        return dataType == null || dataType.isNull() ? "USDA" : Js.text(dataType);
    }

    /** Wandelt einen USDA-Eintrag in das gemeinsame Lebensmittel-Format um (null, wenn Nährwerte fehlen). */
    public static ObjectNode toFood(JsonNode raw) {
        if (raw == null || !Json.truthy(raw.get("fdcId"))) return null;
        JsonNode list = raw.get("foodNutrients");
        if (list == null || !list.isArray()) list = Json.arr();
        Double protein = nutrient(list, PROTEIN);
        Double fat = nutrient(list, FAT);
        Double carbs = nutrient(list, CARBS);
        Double kcal = nutrient(list, KCAL);
        if (kcal == null) {
            Double kj = nutrient(list, KJ);
            if (kj != null) kcal = kj / 4.184;
            else if (protein != null && fat != null && carbs != null) kcal = protein * 4 + carbs * 4 + fat * 9;
        }
        if (kcal == null || (protein == null && fat == null && carbs == null)) return null;
        Double fiber = nutrient(list, FIBER);
        String fdcId = Js.text(raw.get("fdcId"));
        return Json.obj(
                "ref", "usda:" + fdcId,
                "provider", "usda",
                "providerId", fdcId,
                "name", cleanName(raw.get("description")),
                "category", "USDA · " + categoryOf(raw),
                "per100", Json.obj(
                        "kcal", Math.round(kcal),
                        "protein", Js.round1(protein == null ? 0 : protein),
                        "carbs", Js.round1(carbs == null ? 0 : carbs),
                        "fat", Js.round1(fat == null ? 0 : fat),
                        "fiber", Js.round1(fiber == null ? 0 : fiber)),
                "diet", null,
                "allergens", Json.arr(),
                "portions", portionsOf(raw),
                "source", "USDA FoodData Central");
    }

    // ------------------------------------------------------------------ Sortierung

    private static String stem(String w) {
        return w.replaceFirst("(es|s)$", "");
    }

    private static List<String> wordsOf(String text) {
        List<String> out = new ArrayList<>();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^a-z]+")) if (!w.isEmpty()) out.add(stem(w));
        return out;
    }

    /**
     * Sortiert die Treffer: zuerst alle Suchwörter enthalten, dann Hauptbegriff passt genau
     * (USDA-Namen sind „Hauptbegriff, Zusatz“), dann Name beginnt mit dem Suchwort.
     */
    private static List<ObjectNode> rank(List<ObjectNode> foods, String query) {
        List<String> terms = wordsOf(query);
        String head = String.join(" ", terms);
        record Ranked(ObjectNode food, int[] key) {
        }
        List<Ranked> ranked = new ArrayList<>();
        for (int index = 0; index < foods.size(); index++) {
            ObjectNode food = foods.get(index);
            String name = food.get("name").asText();
            List<String> words = wordsOf(name);
            int matched = 0;
            for (String t : terms) if (words.contains(t)) matched++;
            int exactHead = String.join(" ", wordsOf(name.split(",", -1)[0])).equals(head) ? 0 : 1;
            String firstWord = words.isEmpty() ? null : words.get(0);
            String firstTerm = terms.isEmpty() ? null : terms.get(0);
            int leading = java.util.Objects.equals(firstWord, firstTerm) ? 0 : 1;
            ranked.add(new Ranked(food, new int[] {-matched, exactHead, leading, index}));
        }
        ranked.sort((a, b) -> {
            for (int i = 0; i < a.key().length; i++) {
                int diff = a.key()[i] - b.key()[i];
                if (diff != 0) return diff;
            }
            return 0;
        });
        List<ObjectNode> out = new ArrayList<>();
        for (Ranked r : ranked) out.add(r.food());
        return out;
    }

    // ------------------------------------------------------------------ Anbieter

    /** Ergebnis einer Suche. */
    public record SearchResult(List<ObjectNode> foods, String query, boolean translated) {
    }

    // Suchergebnisse 24 h im Arbeitsspeicher, damit Tippen nicht dauernd das Abfragelimit belastet
    private static final long SEARCH_TTL_MS = 24L * 60 * 60 * 1000;
    private record Cached(List<ObjectNode> foods, long expires) {
    }

    private static final Map<String, Cached> SEARCH_CACHE = new LinkedHashMap<>();

    public static SearchResult search(String input) {
        UsdaTerms.Query q = UsdaTerms.toUsdaQuery(input);
        synchronized (SEARCH_CACHE) {
            Cached cached = SEARCH_CACHE.get(q.query());
            if (cached != null && cached.expires() > System.currentTimeMillis()) return new SearchResult(cached.foods(), q.query(), q.translated());
        }
        JsonNode data = request("/foods/search", Json.obj("query", q.query(), "dataType", Json.arr(DATA_TYPES), "pageSize", PAGE_SIZE));
        List<ObjectNode> converted = new ArrayList<>();
        JsonNode list = data == null ? null : data.get("foods");
        if (list != null && list.isArray()) {
            for (JsonNode raw : list) {
                ObjectNode food = toFood(raw);
                if (food != null) converted.add(food);
            }
        }
        List<ObjectNode> foods = rank(converted, q.query());
        for (ObjectNode food : foods) NutritionRepository.cacheFood(ID, food.get("providerId").asText(), food);
        synchronized (SEARCH_CACHE) {
            if (SEARCH_CACHE.size() >= 300) {
                Iterator<String> it = SEARCH_CACHE.keySet().iterator();
                it.next();
                it.remove();
            }
            SEARCH_CACHE.put(q.query(), new Cached(foods, System.currentTimeMillis() + SEARCH_TTL_MS));
        }
        return new SearchResult(foods, q.query(), q.translated());
    }

    /**
     * Suche, bei der Fehler die lokale Suche nicht blockieren: Status und Grund landen in external.
     * @return Ergebnis oder null bei Fehlern
     */
    static SearchResult searchSafely(String query, ObjectNode external) {
        try {
            SearchResult result = search(query);
            external.put("status", "ok");
            external.put("query", result.query());
            external.put("translated", result.translated());
            return result;
        } catch (HttpError e) {
            external.put("status", "error");
            external.put("message", e.getMessage());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "[USDA] Suche fehlgeschlagen", e);
            external.put("status", "error");
            external.put("message", "USDA-Suche fehlgeschlagen.");
        }
        return null;
    }

    public static ObjectNode getById(String id) {
        if (!String.valueOf(id).matches("^\\d{1,10}$")) return null;
        return toFood(request("/food/" + id, null));
    }

    /** Nur für Tests: Zwischenspeicher leeren. */
    public static void clearCache() {
        synchronized (SEARCH_CACHE) {
            SEARCH_CACHE.clear();
        }
    }
}
