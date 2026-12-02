package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rezepte aus dem Kühlschrank (ohne KI): passende Rezepte, Resteküche, offene Nährwerte des Tages. */
class FridgeApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    private static ApiClient.Response suggest(TestUsers.TestUser u, String meal, Object fridge, Object... extra) {
        var body = Json.obj("date", Dates.todayIso(), "meal", meal, "fridge", fridge);
        for (int i = 0; i + 1 < extra.length; i += 2) body.set((String) extra[i], Json.node(extra[i + 1]));
        return u.api().call("POST", "/nutrition/fridge/suggest", body);
    }

    private static JsonNode recipe(JsonNode res, String recipeId) {
        for (JsonNode r : res.get("recipes")) if (recipeId.equals(r.get("recipeId").asText())) return r;
        return null;
    }

    private static JsonNode item(JsonNode recipe, String ref) {
        for (JsonNode it : recipe.get("items")) if (ref.equals(it.get("ref").asText())) return it;
        return null;
    }

    @Test
    void passendeRezepteUndResteKueche() {
        TestUsers.TestUser u = TestUsers.create(base, "kuehlschrank@test.de");
        JsonNode start = u.api().call("GET", "/nutrition/fridge").data();
        assertTrue(start.get("foods").size() > 100);
        assertEquals(0, start.get("saved").get("items").size());

        ApiClient.Response res = suggest(u, "dinner", Json.arrOf("haehnchenbrust", "reis", "brokkoli", "paprika"));
        assertEquals(200, res.status(), res.text());
        JsonNode data = res.data();
        assertEquals("templates", data.get("source").asText(), "ohne KI-Freigabe");
        assertEquals(30, data.get("share").asInt(), "Abendessen = 30 % des noch Offenen, solange nichts eingetragen ist");
        double remaining = data.get("remaining").get("kcal").asDouble();
        double target = data.get("target").get("kcal").asDouble();
        assertEquals(Math.round(remaining * 0.3), target, 1);
        assertTrue(data.get("recipes").size() >= 2, data.get("recipes").toString());

        JsonNode bowl = recipe(data, "chicken-bowl");
        assertNotNull(bowl, "alle Zutaten da: das Rezept muss dabei sein");
        assertTrue(bowl.get("title").asText().contains("Hähnchen"), bowl.toString());
        assertEquals("fridge", item(bowl, "mock:haehnchenbrust").get("status").asText());
        assertEquals("pantry", item(bowl, "mock:rapsoel").get("status").asText(), "Öl ist Vorrat");
        assertEquals(0, bowl.get("missing").size());
        double kcal = bowl.get("totals").get("kcal").asDouble();
        assertTrue(Math.abs(kcal / target - 1) < 0.15, kcal + " statt " + target);
        assertNotNull(bowl.get("fit").get("protein"));

        assertEquals(null, recipe(data, "leftovers"), "Resteküche wäre hier nur eine Kopie der Bowl");
        JsonNode other = suggest(u, "dinner", Json.arrOf("putenbrust", "quinoa", "zucchini", "karotten")).data();
        JsonNode leftovers = recipe(other, "leftovers");
        assertNotNull(leftovers, "Resteküche aus den vorhandenen Zutaten");
        for (JsonNode it : leftovers.get("items")) assertFalse("missing".equals(it.get("status").asText()), it.toString());
        assertTrue(leftovers.get("steps").size() >= 2);

        // Der Kühlschrank ist gespeichert
        JsonNode saved = u.api().call("GET", "/nutrition/fridge").data().get("saved");
        assertEquals(4, saved.get("items").size());
        assertTrue(saved.get("items").toString().contains("quinoa"), "zuletzt verwendeter Kühlschrank");
        assertEquals("all", saved.get("diet").asText());
    }

    @Test
    void offeneNaehrwerteDesTagesZaehlen() {
        TestUsers.TestUser u = TestUsers.create(base, "kuehlschrank-tag@test.de");
        String today = Dates.todayIso();
        JsonNode before = suggest(u, "dinner", Json.arrOf("ei", "spinat", "vollkornbrot")).data();
        assertEquals(201, u.api().call("POST", "/nutrition/log", Json.obj("date", today, "meal", "lunch",
                "foodRef", "mock:haehnchenbrust", "grams", 300)).status());
        JsonNode after = suggest(u, "dinner", Json.arrOf("ei", "spinat", "vollkornbrot")).data();
        assertTrue(after.get("remaining").get("protein").asDouble() < before.get("remaining").get("protein").asDouble() - 60);
        // Mittag ist eingetragen: Abendessen bekommt 30 / (25 + 30 + 10) = 46 % vom Rest
        assertEquals(46, after.get("share").asInt());
        assertFalse(after.get("openMeals").toString().contains("lunch"));

        // Kalorienziel erreicht: nur noch leichte Ideen
        assertEquals(201, u.api().call("POST", "/nutrition/log", Json.obj("date", today, "meal", "snack",
                "quick", Json.obj("name", "Torte", "kcal", 4000))).status());
        JsonNode light = suggest(u, "snack", Json.arrOf("skyr", "beeren", "magerquark")).data();
        assertTrue(light.get("light").asBoolean());
        assertEquals(0, light.get("remaining").get("kcal").asLong());
        assertEquals(150, light.get("target").get("kcal").asLong());
        assertTrue(light.get("recipes").size() > 0);
    }

    @Test
    void ernaehrungsformUndPruefungen() {
        TestUsers.TestUser u = TestUsers.create(base, "kuehlschrank-vegan@test.de");
        JsonNode vegan = suggest(u, "dinner", Json.arrOf("haehnchenbrust", "tofu", "reis", "brokkoli", "paprika"), "diet", "vegan").data();
        for (JsonNode r : vegan.get("recipes")) {
            assertEquals(null, item(r, "mock:haehnchenbrust"), "vegan: kein Hähnchen in " + r.get("title").asText());
        }
        assertEquals("vegan", u.api().call("GET", "/nutrition/fridge").data().get("saved").get("diet").asText());

        assertEquals(400, suggest(u, "dinner", Json.arrOf("kryptonit")).status());
        assertEquals(400, suggest(u, "dinner", Json.arr()).status());
        assertEquals(400, suggest(u, "mitternacht", Json.arrOf("ei")).status());
        assertEquals(400, u.api().call("POST", "/nutrition/fridge/suggest", Json.obj("date", Dates.addDays(Dates.todayIso(), 1),
                "meal", "lunch", "fridge", Json.arrOf("ei"))).status());

        ApiClient.Response put = u.api().call("PUT", "/nutrition/fridge", Json.obj("fridge", Json.arrOf("ei", "ei", "milch-15"),
                "diet", "vegetarian", "exclude", Json.arrOf("lactose")));
        assertEquals(200, put.status(), put.text());
        assertEquals(2, put.data().get("saved").get("items").size(), "doppelte Zutaten zählen einmal");
        assertEquals("lactose", put.data().get("saved").get("exclude").get(0).asText());
        assertEquals(400, u.api().call("PUT", "/nutrition/fridge", Json.obj("fridge", Json.arrOf("ei"), "diet", "paleo")).status());
    }
}
