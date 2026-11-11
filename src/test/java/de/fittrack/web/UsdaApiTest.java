package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.service.food.UsdaProvider;
import de.fittrack.service.food.UsdaTerms;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Port von server/tests/usda.test.js: Lebensmittel-API mit nachgebautem USDA-Server (keine echten Anfragen). */
class UsdaApiTest {

    /** Eine gespeicherte Anfrage an den nachgebauten Server. */
    record Call(String method, String path, String apiKey, JsonNode body) {
    }

    /** Antwort: Status + JSON, oder status -1 = Verbindung ohne Antwort schließen (offline). */
    record Reply(int status, JsonNode json) {
    }

    private static final List<Call> CALLS = Collections.synchronizedList(new ArrayList<>());
    private static volatile Function<String, Reply> handler = path -> new Reply(404, Json.obj());
    private static String base;
    private static int counter;

    @BeforeAll
    static void start() throws Exception {
        HttpServer usda = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        usda.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            CALLS.add(new Call(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestHeaders().getFirst("X-Api-Key"),
                    body.isEmpty() ? null : Json.parse(body)));
            Reply reply = handler.apply(ex.getRequestURI().getPath());
            if (reply.status() < 0) {
                ex.close();
                return;
            }
            byte[] bytes = Json.stringify(reply.json()).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(reply.status(), bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        usda.start();
        base = TestServer.start(Map.of("USDA_API_KEY", "usda-test-key-nicht-echt",
                "USDA_BASE_URL", "http://127.0.0.1:" + usda.getAddress().getPort() + "/fdc/v1"));
    }

    @BeforeEach
    void reset() {
        CALLS.clear();
        UsdaProvider.clearCache();
        handler = path -> new Reply(404, Json.obj());
    }

    // Auszüge aus echten USDA-Antworten (Format der Suche: nutrientId/value)
    private static ArrayNode nutrients(double kcal, double protein, double fat, double carbs, double fiber, int energyId) {
        return Json.arrOf(
                Json.obj("nutrientId", energyId, "nutrientNumber", energyId == 1008 ? "208" : "957", "unitName", "KCAL", "value", kcal),
                Json.obj("nutrientId", 1003, "nutrientNumber", "203", "unitName", "G", "value", protein),
                Json.obj("nutrientId", 1004, "nutrientNumber", "204", "unitName", "G", "value", fat),
                Json.obj("nutrientId", 1005, "nutrientNumber", "205", "unitName", "G", "value", carbs),
                Json.obj("nutrientId", 1079, "nutrientNumber", "291", "unitName", "G", "value", fiber));
    }

    private static final ObjectNode SEARCH_OATS = Json.obj("totalHits", 3, "foods", Json.arrOf(
            Json.obj("fdcId", 173576, "description", "Oil, oat", "dataType", "SR Legacy", "foodCategory", "Fats and Oils",
                    "foodNutrients", nutrients(884, 0, 100, 0, 0, 1008), "foodMeasures", Json.arr()),
            Json.obj("fdcId", 2708489, "description", "Oats, raw", "dataType", "Survey (FNDDS)", "foodCategory", "Not included in a food category",
                    "foodNutrients", nutrients(379, 13.15, 6.52, 67.7, 10.1, 1008),
                    "foodMeasures", Json.arrOf(
                            Json.obj("disseminationText", "Quantity not specified", "gramWeight", 10, "rank", 2),
                            Json.obj("disseminationText", "1 cup", "gramWeight", 80, "rank", 1))),
            Json.obj("fdcId", 2779253, "description", "Oats, puffed", "dataType", "Foundation", "foodCategory", "Cereal Grains and Pasta",
                    "foodNutrients", nutrients(402.11, 14.6, 6.85, 70.6, 8.79, 2047))));

    // Detailformat (nutrient.id/amount), z. B. für Einträge, die noch nicht zwischengespeichert sind
    private static final ObjectNode DETAIL_RICE = Json.obj("fdcId", 169756, "description", "RICE, WHITE, LONG-GRAIN, COOKED",
            "dataType", "SR Legacy", "foodCategory", Json.obj("description", "Cereal Grains and Pasta"),
            "foodNutrients", Json.arrOf(
                    Json.obj("nutrient", Json.obj("id", 1062, "number", "268", "unitName", "kJ"), "amount", 544),
                    Json.obj("nutrient", Json.obj("id", 1003, "number", "203", "unitName", "g"), "amount", 2.69),
                    Json.obj("nutrient", Json.obj("id", 1004, "number", "204", "unitName", "g"), "amount", 0.28),
                    Json.obj("nutrient", Json.obj("id", 1005, "number", "205", "unitName", "g"), "amount", 28.2)),
            "foodPortions", Json.arrOf(Json.obj("amount", 1, "modifier", "cup", "gramWeight", 158,
                    "measureUnit", Json.obj("name", "undetermined"), "sequenceNumber", 1)));

    private static ApiClient newUser() {
        ApiClient api = new ApiClient(base);
        counter++;
        api.call("POST", "/auth/register", Json.obj("name", "USDA Test", "email", "usda" + counter + "@test.de", "password", "sicher12345",
                "birthDate", "1995-05-05", "sex", "female", "heightCm", 170, "weightKg", 62, "activityLevel", "light",
                "nutritionGoal", "maintain", "consent", true));
        return api;
    }

    @Test
    void deutscheSuchbegriffeWerdenFuerUsdaUebersetzt() {
        assertEquals(new UsdaTerms.Query("oats", true), UsdaTerms.toUsdaQuery("Haferflocken"));
        assertEquals(new UsdaTerms.Query("chicken breast raw", true), UsdaTerms.toUsdaQuery("Hähnchenbrust roh"));
        assertEquals("bananas", UsdaTerms.toUsdaQuery("Bananen").query());
        assertEquals("skyr", UsdaTerms.toUsdaQuery("Skyr natur").query());
        assertEquals(new UsdaTerms.Query("peanut butter", false), UsdaTerms.toUsdaQuery("peanut butter"));
    }

    @Test
    void usdaEintraegeWerdenInsFitTrackFormatUmgerechnet() {
        ObjectNode oats = UsdaProvider.toFood(SEARCH_OATS.get("foods").get(1));
        assertEquals("usda:2708489", oats.get("ref").asText());
        assertEquals(Json.obj("kcal", 379, "protein", 13.2, "carbs", 67.7, "fat", 6.5, "fiber", 10.1), oats.get("per100"));
        assertEquals("USDA · Survey (FNDDS)", oats.get("category").asText());
        assertEquals(Json.arrOf(Json.obj("label", "1 Tasse", "grams", 80)), oats.get("portions")); // Platzhalter entfernt, übersetzt

        assertEquals(402, UsdaProvider.toFood(SEARCH_OATS.get("foods").get(2)).get("per100").get("kcal").asInt()); // Foundation: Energie nach Atwater

        ObjectNode rice = UsdaProvider.toFood(DETAIL_RICE);
        assertEquals("Rice, white, long-grain, cooked", rice.get("name").asText());
        assertEquals(130, rice.get("per100").get("kcal").asInt()); // nur kJ angegeben: 544 / 4,184
        assertEquals(Json.arrOf(Json.obj("label", "1 Tasse", "grams", 158)), rice.get("portions"));

        assertNull(UsdaProvider.toFood(Json.obj("fdcId", 1, "description", "Ohne Werte", "foodNutrients", Json.arr())));
    }

    @Test
    void sucheEigeneTrefferZuerstDannUsdaKeyNurImHeaderMarkenprodukteAusgeschlossen() {
        ApiClient api = newUser();
        handler = path -> new Reply(200, SEARCH_OATS);
        ApiClient.Response res = api.call("GET", "/nutrition/foods/search?q=Haferflocken");
        assertEquals(200, res.status(), res.text());
        assertEquals("mock:haferflocken", res.data().get("foods").get(0).get("ref").asText());
        List<String> usda = new ArrayList<>();
        for (JsonNode f : res.data().get("foods")) if ("usda".equals(f.get("provider").asText())) usda.add(f.get("name").asText());
        assertEquals(List.of("Oats, raw", "Oats, puffed", "Oil, oat"), usda); // passendste zuerst
        assertEquals(Json.obj("provider", "usda", "label", "USDA FoodData Central", "status", "ok", "query", "oats", "translated", true),
                res.data().get("external"));

        assertEquals(1, CALLS.size());
        Call call = CALLS.get(0);
        assertEquals("/fdc/v1/foods/search", call.path());
        assertEquals("POST", call.method());
        assertEquals("usda-test-key-nicht-echt", call.apiKey());
        assertFalse(call.path().contains("usda-test-key"));
        assertEquals("oats", call.body().get("query").asText());
        assertFalse(call.body().get("dataType").toString().contains("Branded"));

        // Gleiche Suche noch einmal: kommt aus dem Zwischenspeicher
        api.call("GET", "/nutrition/foods/search?q=haferflocken");
        assertEquals(1, CALLS.size());
    }

    @Test
    void usdaLebensmittelInsTagebuchNaehrwerteAusDemZwischenspeicher() {
        ApiClient api = newUser();
        handler = path -> new Reply(200, SEARCH_OATS);
        api.call("GET", "/nutrition/foods/search?q=oats");
        int calls = CALLS.size();
        String date = Dates.todayIso();
        ApiClient.Response added = api.call("POST", "/nutrition/log", Json.obj("date", date, "meal", "breakfast", "foodRef", "usda:2708489", "grams", 50));
        assertEquals(201, added.status(), added.text());
        assertEquals(calls, CALLS.size());
        assertEquals(190, api.call("GET", "/nutrition/day?date=" + date).data().get("totals").get("kcal").asInt()); // 379 kcal × 0,5
    }

    @Test
    void nichtZwischengespeicherteUsdaEintraegeWerdenEinzelnGeladen() {
        ApiClient api = newUser();
        handler = path -> path.endsWith("/food/169756") ? new Reply(200, DETAIL_RICE) : new Reply(404, Json.obj());
        ApiClient.Response res = api.call("GET", "/nutrition/foods/usda:169756");
        assertEquals(200, res.status(), res.text());
        assertEquals(130, res.data().get("food").get("per100").get("kcal").asInt());
        assertEquals("GET", CALLS.get(0).method());

        ApiClient.Response invalid = api.call("GET", "/nutrition/foods/usda:abc");
        assertEquals(404, invalid.status());
        assertEquals(1, CALLS.size()); // ungültige ID geht gar nicht erst an USDA
    }

    @Test
    void usdaFehlerSucheLiefertTrotzdemEigeneTrefferUndNenntDenGrund() {
        ApiClient api = newUser();
        handler = path -> new Reply(403, Json.obj());
        ApiClient.Response denied = api.call("GET", "/nutrition/foods/search?q=Banane");
        assertEquals(200, denied.status());
        boolean hasBanana = false;
        for (JsonNode f : denied.data().get("foods")) if ("mock:banane".equals(f.get("ref").asText())) hasBanana = true;
        assertTrue(hasBanana);
        assertEquals("error", denied.data().get("external").get("status").asText());
        assertTrue(denied.data().get("external").get("message").asText().contains("API-Key"));

        handler = path -> new Reply(429, Json.obj());
        assertTrue(api.call("GET", "/nutrition/foods/search?q=Apfel").data().get("external").get("message").asText().contains("Abfragelimit"));

        handler = path -> new Reply(-1, null);
        assertTrue(api.call("GET", "/nutrition/foods/search?q=Reis").data().get("external").get("message").asText().contains("nicht erreichbar"));
    }
}
