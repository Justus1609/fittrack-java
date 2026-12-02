package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.service.PlanWeatherService;
import de.fittrack.service.WeatherService;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.FakeWeatherServer;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Trainingsplan und Wetter: drinnen/draußen, Vorhersage (Open-Meteo nachgebaut), Verschieben und Erfahrungswerte. */
class WeatherApiTest {

    private static FakeWeatherServer fake;
    private static String base;

    @BeforeAll
    static void start() throws Exception {
        fake = new FakeWeatherServer();
        base = TestServer.start(Map.of("WEATHER_BASE_URL", fake.url()));
    }

    @BeforeEach
    void reset() {
        fake.reset();
        WeatherService.clearCache();
    }

    private static final ObjectNode BERLIN = Json.obj("name", "Berlin", "lat", 52.52437, "lon", 13.41053);

    private static JsonNode generate(TestUsers.TestUser u, String environment) {
        String today = Dates.todayIso();
        ObjectNode body = Json.obj("goal", "10k", "level", "beginner", "startDate", Dates.addDays(today, -Dates.weekdayIndex(today)),
                "days", Json.arrOf(1, 3, 5, 6), "weeks", 8);
        if (environment != null) body.put("environment", environment);
        ApiClient.Response res = u.api().call("POST", "/training/plans/generate", body);
        assertEquals(200, res.status(), res.text());
        for (JsonNode e : res.data()) if ("result".equals(e.path("type").asText())) return e.get("plan");
        fail(res.text());
        return null;
    }

    private static JsonNode refresh(TestUsers.TestUser u, long planId) {
        WeatherService.clearCache();
        ApiClient.Response res = u.api().call("POST", "/training/plans/" + planId + "/weather", Json.obj());
        assertEquals(200, res.status(), res.text());
        return res.data();
    }

    private static JsonNode session(JsonNode plan, long id) {
        for (JsonNode s : plan.get("sessions")) if (s.get("id").asLong() == id) return s;
        return null;
    }

    /** Erste geplante Laufeinheit zwischen from und to Tagen ab heute (oder null). */
    private static JsonNode runBetween(JsonNode plan, int from, int to) {
        String today = Dates.todayIso();
        for (JsonNode s : plan.get("sessions")) {
            String d = s.get("date").asText();
            if ("run".equals(s.get("sport").asText()) && !"race".equals(s.path("type").asText())
                    && d.compareTo(Dates.addDays(today, from)) >= 0 && d.compareTo(Dates.addDays(today, to)) <= 0) return s;
        }
        return null;
    }

    @Test
    void ortSuchenSpeichernUndLoeschen() {
        TestUsers.TestUser u = TestUsers.create(base, "wetter-ort@test.de");
        JsonNode places = u.api().call("GET", "/weather/places?q=Berlin").data().get("places");
        assertEquals("Berlin, Deutschland", places.get(0).get("label").asText(), "Region gleich Name: nur einmal");
        assertEquals(52.52, places.get(0).get("lat").asDouble(), 1e-9);
        assertEquals(400, u.api().call("GET", "/weather/places?q=B").status());

        assertTrue(u.api().call("GET", "/weather/location").data().get("location").isNull());
        JsonNode saved = u.api().call("PUT", "/weather/location", BERLIN).data().get("location");
        assertEquals(52.52, saved.get("lat").asDouble(), 1e-9, "auf rund 1 km gerundet");
        assertEquals(13.41, saved.get("lon").asDouble(), 1e-9);
        assertEquals("Berlin", u.api().call("GET", "/weather/location").data().get("location").get("name").asText());
        assertEquals(400, u.api().call("PUT", "/weather/location", Json.obj("name", "Nirgendwo", "lat", 120, "lon", 0)).status());

        JsonNode forecast = u.api().call("GET", "/weather/forecast?sport=bike").data();
        assertEquals(16, forecast.get("days").size());
        assertEquals("good", forecast.get("days").get(0).get("status").asText());
        assertTrue(fake.calls.get(fake.calls.size() - 1).contains("latitude=52.5&longitude=13.4"), "an Open-Meteo nur auf 0,1° gerundet");
        assertEquals(400, u.api().call("GET", "/weather/forecast?sport=swim").status());

        assertEquals(200, u.api().call("DELETE", "/weather/location").status());
        assertTrue(u.api().call("GET", "/weather/location").data().get("location").isNull());
        assertEquals(400, u.api().call("GET", "/weather/forecast").status(), "ohne Ort keine Vorhersage");
        assertEquals(401, new ApiClient(base).call("GET", "/weather/places?q=Berlin").status());
    }

    @Test
    void drinnenUndDraussenWechseltBeiSchlechtemWetterNachDrinnen() {
        TestUsers.TestUser u = TestUsers.create(base, "wetter-beides@test.de");
        u.api().call("PUT", "/weather/location", BERLIN);
        JsonNode plan = generate(u, "both");
        long planId = plan.get("id").asLong();
        assertEquals("both", plan.get("params").get("environment").asText());
        JsonNode weather = plan.get("weather");
        assertEquals("ok", weather.get("status").asText(), weather.toString());
        assertEquals("Berlin", weather.get("location").asText());
        assertEquals(16, weather.get("days").size());
        assertEquals(8, weather.get("climate").size(), "Erfahrungswerte für jede Planwoche");
        for (JsonNode s : plan.get("sessions")) {
            if ("run".equals(s.get("sport").asText())) assertEquals("outdoor", s.get("place").asText());
        }

        JsonNode soon = runBetween(plan, 0, PlanWeatherService.ADJUST_DAYS - 1);
        JsonNode later = runBetween(plan, PlanWeatherService.ADJUST_DAYS, WeatherService.FORECAST_DAYS - 1);
        assertNotNull(soon);
        assertNotNull(later);
        fake.set(soon.get("date").asText(), FakeWeatherServer.STORM);
        fake.set(later.get("date").asText(), FakeWeatherServer.STORM);
        JsonNode res = refresh(u, planId);
        JsonNode s1 = session(res.get("plan"), soon.get("id").asLong());
        assertEquals("indoor", s1.get("place").asText());
        assertTrue(s1.get("weatherNote").asText().contains("Gewitter"), s1.toString());
        assertTrue(s1.get("weatherNote").asText().contains("Laufband"));
        assertEquals(soon.get("date").asText(), s1.get("date").asText(), "drinnen statt verschieben");
        assertEquals("bad", s1.get("weather").get("status").asText());
        JsonNode s2 = session(res.get("plan"), later.get("id").asLong());
        assertEquals("bad", s2.get("weather").get("status").asText(), "Tendenz wird angezeigt");
        assertEquals("outdoor", s2.get("place").asText(), "ab Tag 8 wird noch nicht umgeplant");
        assertEquals(1, res.get("changes").size());
        assertEquals("indoor", res.get("changes").get(0).get("type").asText());
        assertEquals(1, res.get("plan").get("weather").get("log").size());

        // Wetter wird besser: wieder draußen
        fake.set(soon.get("date").asText(), FakeWeatherServer.GOOD);
        JsonNode better = refresh(u, planId);
        assertEquals("outdoor", session(better.get("plan"), soon.get("id").asLong()).get("place").asText());
        assertEquals("outdoor", better.get("changes").get(0).get("type").asText());
    }

    @Test
    void nurDraussenVerschiebtAufEinenBesserenTagDerWoche() {
        TestUsers.TestUser u = TestUsers.create(base, "wetter-draussen@test.de");
        u.api().call("PUT", "/weather/location", BERLIN);
        String today = Dates.todayIso();
        long planId = u.api().call("POST", "/training/plans", Json.obj("title", "Draußen", "startDate", today, "endDate", Dates.addDays(today, 30)))
                .data().get("plan").get("id").asLong();
        // Ein Tag in den nächsten Tagen, an dem auch der Folgetag zur selben Woche gehört
        String day = null;
        for (int i = 1; i <= 5 && day == null; i++) if (Dates.weekdayIndex(Dates.addDays(today, i)) <= 5) day = Dates.addDays(today, i);
        long sessionId = u.api().call("POST", "/training/plans/" + planId + "/sessions", Json.obj("date", day, "sport", "run",
                "title", "Langer Lauf", "durationMin", 70, "intensity", "locker")).data().get("session").get("id").asLong();
        JsonNode patched = u.api().call("PATCH", "/training/plans/" + planId, Json.obj("environment", "outdoor")).data().get("plan");
        assertEquals("outdoor", session(patched, sessionId).get("place").asText(), "Trainingsort auch nachträglich");

        fake.set(day, FakeWeatherServer.RAIN);
        JsonNode res = refresh(u, planId);
        JsonNode moved = session(res.get("plan"), sessionId);
        assertEquals(Dates.addDays(day, 1), moved.get("date").asText(), "nächster freier Tag, bei Gleichstand der spätere");
        assertEquals(day, moved.get("weatherMove").get("from").asText());
        assertTrue(moved.get("weatherNote").asText().contains("Regen"), moved.toString());
        assertEquals("good", moved.get("weather").get("status").asText());
        assertTrue(res.get("changes").get(0).get("text").asText().contains("verschoben"));

        // Die ganze Woche Regen: bleibt, mit Hinweis
        for (int i = 0; i < 7; i++) fake.set(Dates.addDays(day, i - 6), FakeWeatherServer.RAIN);
        for (int i = 0; i < 7; i++) fake.set(Dates.addDays(day, i), FakeWeatherServer.RAIN);
        JsonNode rainy = session(refresh(u, planId).get("plan"), sessionId);
        assertEquals(Dates.addDays(day, 1), rainy.get("date").asText());
        assertTrue(rainy.get("weatherNote").asText().contains("kein besserer freier Tag"), rainy.toString());

        // Von Hand verschoben: das Wetter lässt die Einheit in Ruhe
        u.api().call("PATCH", "/training/sessions/" + sessionId, Json.obj("date", Dates.addDays(day, 2)));
        JsonNode locked = session(refresh(u, planId).get("plan"), sessionId);
        assertEquals(Dates.addDays(day, 2), locked.get("date").asText());
        assertTrue(locked.get("weatherLocked").asBoolean());
    }

    @Test
    void nurDrinnenOhneOrtUndFehler() {
        TestUsers.TestUser u = TestUsers.create(base, "wetter-drinnen@test.de");
        JsonNode indoor = generate(u, "indoor");
        for (JsonNode s : indoor.get("sessions")) {
            if ("run".equals(s.get("sport").asText())) assertEquals("indoor", s.get("place").asText());
            if ("strength".equals(s.get("sport").asText())) assertFalse(s.has("place"));
        }
        assertFalse(indoor.has("weather"));
        assertEquals(0, fake.calls.size(), "drinnen: keine Wetterabfrage");
        assertEquals(400, u.api().call("POST", "/training/plans/" + indoor.get("id").asLong() + "/weather", Json.obj()).status());

        JsonNode noPlace = generate(u, "both");
        assertEquals("no-location", noPlace.get("weather").get("status").asText());

        u.api().call("PUT", "/weather/location", BERLIN);
        fake.failForecast = true;
        JsonNode failed = refresh(u, noPlace.get("id").asLong()).get("plan").get("weather");
        assertEquals("error", failed.get("status").asText());
        assertTrue(failed.get("message").asText().contains("nicht erreichbar"));

        assertEquals(400, u.api().call("POST", "/training/plans/generate", Json.obj("goal", "10k", "level", "beginner",
                "startDate", Dates.todayIso(), "days", Json.arrOf(1, 3, 5), "environment", "balkon")).status());
        JsonNode legacy = generate(u, null);
        assertNull(legacy.get("params").get("environment"), "ohne Angabe wie bisher");
    }

    @Test
    void bewertungUndErfahrungswerte() {
        WeatherService.Day thunder = new WeatherService.Day("2026-07-01", 95, 25.0, 15.0, 3.0, 60, 20.0, 30.0);
        assertEquals("bad", WeatherService.assess(thunder, "run").status());
        WeatherService.Day showers = new WeatherService.Day("2026-07-01", 80, 18.0, 10.0, 5.0, 70, 15.0, 30.0);
        assertEquals("fair", WeatherService.assess(showers, "run").status(), "Laufen verträgt Schauer");
        assertEquals("bad", WeatherService.assess(showers, "bike").status(), "Radfahren nicht");
        WeatherService.Day windy = new WeatherService.Day("2026-07-01", 3, 14.0, 8.0, 0.0, 10, 30.0, 55.0);
        assertEquals("fair", WeatherService.assess(windy, "run").status());
        assertEquals("bad", WeatherService.assess(windy, "bike").status());
        WeatherService.Day heat = new WeatherService.Day("2026-07-01", 0, 34.0, 20.0, 0.0, 0, 10.0, 15.0);
        assertTrue(WeatherService.assess(heat, "walk").reasons().get(0).startsWith("Hitze"));
        WeatherService.Day unlikely = new WeatherService.Day("2026-07-01", 61, 15.0, 8.0, 9.0, 20, 10.0, 15.0);
        assertEquals("good", WeatherService.assess(unlikely, "run").status(), "Regen unwahrscheinlich");

        assertTrue(PlanWeatherService.promptLines("indoor", null).get(0).contains("nur drinnen"));
        assertEquals(List.of(), PlanWeatherService.promptLines(null, null));
        assertEquals("Laufband", PlanWeatherService.indoorLabel("run"));

        // Erfahrungswerte: im Winter regnet es im nachgebauten Archiv an jedem zweiten Tag
        TestUsers.TestUser u = TestUsers.create(base, "wetter-klima@test.de");
        u.api().call("PUT", "/weather/location", BERLIN);
        var climate = WeatherService.climate(52.52, 13.41);
        assertTrue(climate.get(3).outdoorShare() < 0.7 && climate.get(3).outdoorShare() > 0.3, "Januar");
        assertTrue(climate.get(3).goodShare() <= climate.get(3).outdoorShare(), "ohne Einschränkung ist eine Teilmenge");
        assertEquals(1.0, climate.get(27).outdoorShare(), 1e-9, "Juli");
        var weeks = PlanWeatherService.climateWeeks(new WeatherService.Place("Berlin", 52.52, 13.41), "2027-01-04", 4);
        assertEquals(4, weeks.size());
        assertNotNull(PlanWeatherService.climateHint("outdoor", weeks), "Winter, nur draußen: Hinweis");
        assertNull(PlanWeatherService.climateHint("both", weeks));
        assertTrue(PlanWeatherService.promptLines("outdoor", weeks).get(1).contains("Jan"), PlanWeatherService.promptLines("outdoor", weeks).toString());
    }

    @Test
    void wetterWidgetJetztStundenUndSiebenTage() {
        TestUsers.TestUser u = TestUsers.create(base, "wetter-widget@test.de");
        JsonNode none = u.api().call("GET", "/weather/now").data();
        assertTrue(none.get("enabled").asBoolean());
        assertTrue(none.get("location").isNull(), "ohne Ort keine Abfrage");
        u.api().call("PUT", "/weather/location", BERLIN);
        JsonNode w = u.api().call("GET", "/weather/now").data();
        assertEquals("Berlin", w.get("location").get("name").asText());
        assertEquals(14, w.get("current").get("temp").asInt(), "gerundet");
        assertEquals(13, w.get("current").get("feelsLike").asInt());
        assertEquals("Teils bewölkt", w.get("current").get("label").asText());
        assertTrue(java.util.Set.of("cloud-sun", "cloud-moon").contains(w.get("current").get("icon").asText()));
        assertTrue(w.get("hours").size() >= 6 && w.get("hours").size() <= 8, "alle drei Stunden bis morgen");
        assertTrue(w.get("hours").get(0).get("time").asText().matches("\\d\\d:00"));
        assertEquals(7, w.get("days").size());
        assertEquals(Dates.todayIso(), w.get("days").get(0).get("date").asText());
        assertTrue(w.get("days").get(0).has("status"), "Bewertung fürs Training draußen");
        // Zwischenspeicher: zweiter Aufruf ohne neue Anfrage an den Wetterdienst
        long calls = fake.calls.stream().filter(c -> c.contains("current=")).count();
        u.api().call("GET", "/weather/now");
        assertEquals(calls, fake.calls.stream().filter(c -> c.contains("current=")).count());
    }
}
