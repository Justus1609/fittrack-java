package de.fittrack.service.food;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.config.BuildInfo;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * Open Food Facts (https://world.openfoodfacts.org): Produktdaten zu einem Barcode (EAN).
 *
 * - Kostenlos, ohne API-Key, Daten unter der Open Database License; die Quelle wird in der App genannt.
 * - Kennt deutsche Markenprodukte, die USDA nicht hat.
 * - Nährwerte pro 100 g; gefundene Produkte landen wie USDA-Treffer in food_cache.
 */
public final class OpenFoodFactsProvider {

    public static final String ID = "off";
    public static final String LABEL = "Open Food Facts";

    private static final Logger LOG = Logger.getLogger(OpenFoodFactsProvider.class.getName());
    private static final String DEFAULT_BASE = "https://world.openfoodfacts.org";
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final String FIELDS = "code,product_name,product_name_de,generic_name_de,brands,quantity,serving_quantity,serving_size,nutriments,categories_tags_de";

    private static volatile HttpClient http;

    private OpenFoodFactsProvider() {
    }

    /** Der Client entsteht erst bei der ersten Anfrage (spart den Thread, solange niemand scannt). */
    private static HttpClient client() {
        HttpClient c = http;
        if (c == null) {
            synchronized (OpenFoodFactsProvider.class) {
                if (http == null) http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build();
                c = http;
            }
        }
        return c;
    }

    /** Beim Herunterfahren der Anwendung: Client freigeben. */
    public static synchronized void shutdown() {
        de.fittrack.lib.HttpClients.close(http);
        http = null;
    }

    private static String base() {
        String b = AppConfig.get().food.offBaseUrl;
        return b != null ? b : DEFAULT_BASE;
    }

    /** EAN-8, EAN-13, UPC-A usw.: 8 bis 14 Ziffern. */
    public static boolean validBarcode(String code) {
        return code != null && code.matches("\\d{8,14}");
    }

    /** Produkt zu einem Barcode oder null, wenn Open Food Facts es nicht kennt. */
    public static ObjectNode getByBarcode(String barcode) {
        if (!validBarcode(barcode)) return null;
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + "/api/v2/product/" + barcode + ".json?fields=" + FIELDS))
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                // Open Food Facts bittet um einen sprechenden User-Agent
                .header("User-Agent", "FitTrack/" + BuildInfo.VERSION + " (Studienprojekt, lokale Demo)")
                .GET().build();
        HttpResponse<String> res;
        try {
            res = client().send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new HttpError(502, "Open Food Facts ist gerade nicht erreichbar.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HttpError(502, "Open Food Facts ist gerade nicht erreichbar.");
        }
        if (res.statusCode() == 404) return null;
        if (res.statusCode() == 429) throw new HttpError(429, "Open Food Facts bremst gerade (zu viele Anfragen). Bitte kurz warten.");
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            LOG.warning("[OFF] Produktabfrage → HTTP " + res.statusCode());
            throw new HttpError(502, "Open Food Facts ist gerade nicht erreichbar.");
        }
        JsonNode body;
        try {
            body = Json.parse(res.body());
        } catch (IllegalArgumentException e) {
            throw new HttpError(502, "Open Food Facts hat eine unerwartete Antwort geliefert.");
        }
        JsonNode product = body.get("product");
        if (body.path("status").asInt(1) == 0 || product == null || !product.isObject()) return null;
        return toFood(product, barcode);
    }

    private static Double num(JsonNode n, String key) {
        JsonNode v = n == null ? null : n.get(key);
        if (v == null || v.isNull()) return null;
        if (v.isNumber()) return Double.isFinite(v.doubleValue()) ? v.doubleValue() : null;
        if (v.isTextual()) {
            double d = Js.toNumber(v.textValue().replace(',', '.'));
            return Double.isFinite(d) ? d : null;
        }
        return null;
    }

    private static String text(JsonNode n, String key) {
        JsonNode v = n.get(key);
        if (v == null || !v.isTextual()) return null;
        String s = Js.trim(v.textValue());
        return s.isEmpty() ? null : s;
    }

    /** Wandelt ein Open-Food-Facts-Produkt in das gemeinsame Lebensmittel-Format um (null ohne Kalorienangabe). */
    public static ObjectNode toFood(JsonNode product, String barcode) {
        JsonNode n = product.get("nutriments");
        Double kcal = num(n, "energy-kcal_100g");
        Double protein = num(n, "proteins_100g");
        Double carbs = num(n, "carbohydrates_100g");
        Double fat = num(n, "fat_100g");
        Double fiber = num(n, "fiber_100g");
        if (kcal == null) {
            Double kj = num(n, "energy-kj_100g");
            if (kj == null) kj = num(n, "energy_100g");
            if (kj != null) kcal = kj / 4.184;
            else if (protein != null && carbs != null && fat != null) kcal = protein * 4 + carbs * 4 + fat * 9;
        }
        if (kcal == null) return null;

        String name = text(product, "product_name_de");
        if (name == null) name = text(product, "product_name");
        if (name == null) name = text(product, "generic_name_de");
        if (name == null) name = "Produkt " + barcode;
        String brands = text(product, "brands");
        if (brands != null) {
            String firstBrand = brands.split(",")[0].trim();
            if (!firstBrand.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(firstBrand.toLowerCase(Locale.ROOT))) name = name + " (" + firstBrand + ")";
        }
        String quantity = text(product, "quantity");

        String category = LABEL;
        JsonNode tags = product.get("categories_tags_de");
        if (tags != null && tags.isArray() && !tags.isEmpty()) {
            String last = tags.get(tags.size() - 1).asText();
            int colon = last.indexOf(':');
            String clean = (colon >= 0 ? last.substring(colon + 1) : last).replace('-', ' ');
            if (!clean.isBlank()) category = LABEL + " · " + clean.substring(0, 1).toUpperCase(Locale.ROOT) + clean.substring(1);
        }

        ArrayNode portions = Json.arr();
        Double serving = num(product, "serving_quantity");
        if (serving != null && serving >= 1 && serving <= 2000) {
            String size = text(product, "serving_size");
            portions.add(Json.obj("label", "1 Portion" + (size != null ? " (" + size + ")" : ""), "grams", Math.round(serving)));
        }
        return Json.obj(
                "ref", ID + ":" + barcode,
                "provider", ID,
                "providerId", barcode,
                "name", name,
                "category", category,
                "per100", Json.obj(
                        "kcal", Math.round(kcal),
                        "protein", Js.round1(protein == null ? 0 : protein),
                        "carbs", Js.round1(carbs == null ? 0 : carbs),
                        "fat", Js.round1(fat == null ? 0 : fat),
                        "fiber", Js.round1(fiber == null ? 0 : fiber)),
                "diet", null,
                "allergens", Json.arr(),
                "portions", portions,
                "source", LABEL,
                "barcode", barcode,
                "quantity", quantity);
    }
}
