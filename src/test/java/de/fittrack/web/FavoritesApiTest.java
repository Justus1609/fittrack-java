package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Favoriten: Lebensmittel und Mahlzeiten merken, mit einem Tipp eintragen, im Essensplan mit Abwechslung. */
class FavoritesApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    private static JsonNode ok(ApiClient.Response res) {
        assertTrue(res.status() < 300, res.status() + " " + res.text());
        return res.data();
    }

    private static JsonNode meal(TestUsers.TestUser u, String title, String meal, String... refs) {
        com.fasterxml.jackson.databind.node.ArrayNode items = Json.arr();
        for (String r : refs) items.add(Json.obj("foodRef", r, "grams", 150));
        return ok(u.api().call("POST", "/nutrition/favorites/meals", Json.obj("title", title, "meal", meal, "items", items))).get("favorite");
    }

    @Test
    void merkenEintragenLoeschen() {
        TestUsers.TestUser u = TestUsers.create(base, "fav-basis@test.de");
        JsonNode oats = ok(u.api().call("POST", "/nutrition/favorites/foods", Json.obj("foodRef", "mock:haferflocken"))).get("favorite");
        assertTrue(oats.get("grams").asDouble() > 0, "übliche Portion als Menge");
        assertTrue(oats.get("kcal").asDouble() > 0);
        JsonNode again = ok(u.api().call("POST", "/nutrition/favorites/foods", Json.obj("foodRef", "mock:haferflocken", "grams", 80))).get("favorite");
        assertEquals(oats.get("id").asLong(), again.get("id").asLong(), "kein doppelter Favorit");
        assertEquals(80, again.get("grams").asInt());
        assertEquals(404, u.api().call("POST", "/nutrition/favorites/foods", Json.obj("foodRef", "mock:gibtsnicht")).status());

        // Mahlzeit aus dem Tagebuch
        String today = Dates.todayIso();
        ok(u.api().call("POST", "/nutrition/log", Json.obj("date", today, "meal", "breakfast", "foodRef", "mock:haferflocken", "grams", 60)));
        ok(u.api().call("POST", "/nutrition/log", Json.obj("date", today, "meal", "breakfast", "foodRef", "mock:banane", "grams", 120)));
        JsonNode porridge = ok(u.api().call("POST", "/nutrition/favorites/meals",
                Json.obj("title", "Porridge mit Banane", "fromLog", Json.obj("date", today, "meal", "breakfast")))).get("favorite");
        assertEquals(2, porridge.get("items").size());
        assertEquals("breakfast", porridge.get("meal").asText());
        assertEquals(400, u.api().call("POST", "/nutrition/favorites/meals",
                Json.obj("title", "Leer", "fromLog", Json.obj("date", today, "meal", "dinner"))).status());

        // Mit einem Tipp eintragen
        JsonNode logged = ok(u.api().call("POST", "/nutrition/favorites/" + porridge.get("id").asLong() + "/log", Json.obj("date", today)));
        assertEquals(2, logged.get("added").asInt());
        assertTrue(logged.get("battery").has("remaining"));
        JsonNode day = ok(u.api().call("GET", "/nutrition/day"));
        assertEquals(4, day.get("meals").get(0).get("items").size());

        // Ändern, Liste, Export, Löschen, fremder Zugriff
        JsonNode renamed = ok(u.api().call("PATCH", "/nutrition/favorites/" + porridge.get("id").asLong(), Json.obj("title", "Mein Porridge"))).get("favorite");
        assertEquals("Mein Porridge", renamed.get("title").asText());
        JsonNode list = ok(u.api().call("GET", "/nutrition/favorites"));
        assertEquals(1, list.get("foods").size());
        assertEquals(1, list.get("meals").size());
        assertEquals(2, ok(u.api().call("GET", "/profile/export")).get("favorites").size());
        TestUsers.TestUser other = TestUsers.create(base, "fav-fremd@test.de");
        assertEquals(404, other.api().call("DELETE", "/nutrition/favorites/" + oats.get("id").asLong()).status());
        ok(u.api().call("DELETE", "/nutrition/favorites/" + oats.get("id").asLong()));
        assertEquals(0, ok(u.api().call("GET", "/nutrition/favorites")).get("foods").size());
    }

    private static JsonNode plan(TestUsers.TestUser u, String start, Boolean favorites) {
        com.fasterxml.jackson.databind.node.ObjectNode body = Json.obj("startDate", start, "diet", "all", "mealsPerDay", 4);
        if (favorites != null) body.put("favorites", favorites);
        ApiClient.Response res = u.api().call("POST", "/nutrition/meal-plans/generate", body);
        JsonNode result = res.event("result");
        assertTrue(result != null, res.text());
        return result.get("plan");
    }

    private static Set<Long> favoriteMealsIn(JsonNode plan) {
        Set<Long> ids = new HashSet<>();
        for (JsonNode d : plan.get("days")) for (JsonNode m : d.get("meals")) if (m.has("favoriteId")) ids.add(m.get("favoriteId").asLong());
        return ids;
    }

    @Test
    void essensplanBautFavoritenMitAbwechslungEin() {
        TestUsers.TestUser u = TestUsers.create(base, "fav-plan@test.de");
        meal(u, "Linsen-Curry", "dinner", "mock:linsen", "mock:reis", "mock:spinat");
        meal(u, "Ofenkartoffeln mit Brokkoli", "dinner", "mock:kartoffeln", "mock:brokkoli");
        meal(u, "Nudeln mit Tomaten", "lunch", "mock:nudeln", "mock:tomaten");
        meal(u, "Couscous-Salat", "lunch", "mock:couscous", "mock:gurke", "mock:paprika");

        String monday = Dates.startOfWeek(Dates.todayIso());
        JsonNode week1 = plan(u, monday, null);
        Set<Long> used1 = favoriteMealsIn(week1);
        assertEquals(2, week1.get("favoritesUsed").size(), "4 Lieblingsgerichte → 2 pro Woche");
        assertEquals(used1.size(), week1.get("favoritesUsed").size());
        for (JsonNode d : week1.get("days")) for (JsonNode m : d.get("meals")) {
            if (!m.has("favoriteId")) continue;
            assertTrue(Set.of("Linsen-Curry", "Ofenkartoffeln mit Brokkoli", "Nudeln mit Tomaten", "Couscous-Salat").contains(m.get("title").asText()));
            assertTrue(m.get("totals").get("kcal").asDouble() > 100, "Portion auf die Mahlzeit skaliert");
        }

        // Nächste Woche: die beiden anderen
        JsonNode week2 = plan(u, Dates.addDays(monday, 7), null);
        Set<Long> used2 = favoriteMealsIn(week2);
        assertEquals(2, used2.size());
        for (long id : used2) assertFalse(used1.contains(id), "am längsten nicht verwendete zuerst");
        assertNotEquals(dayOf(week1), dayOf(week2), "Favoriten wandern über die Woche");

        // Ausgeschaltet: keine Favoriten
        assertTrue(favoriteMealsIn(plan(u, Dates.addDays(monday, 14), false)).isEmpty());
    }

    private static int dayOf(JsonNode plan) {
        for (int i = 0; i < plan.get("days").size(); i++) {
            for (JsonNode m : plan.get("days").get(i).get("meals")) if (m.has("favoriteId")) return i;
        }
        return -1;
    }
}
