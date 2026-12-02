package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.PlanRepository;
import de.fittrack.service.CalendarImportService;
import de.fittrack.service.TrainingService;
import de.fittrack.service.ai.StreamSignal;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kalender-Import: verbinden, Sporttermine erkennen, freie Zeiten, Plan anpassen, Connect-Vorschläge. */
class CalendarImportApiTest {

    private static String base;
    private static HttpServer calendars;
    private static final Map<String, String> FILES = new ConcurrentHashMap<>();
    private static final DateTimeFormatter D = DateTimeFormatter.BASIC_ISO_DATE;
    /** Montag der nächsten Woche: alle Testtage liegen in der Zukunft. */
    private static final String MONDAY = Dates.addDays(Dates.startOfWeek(Dates.todayIso()), 7);

    @BeforeAll
    static void start() throws Exception {
        calendars = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        calendars.createContext("/cal/", ex -> {
            String name = ex.getRequestURI().getPath().substring(5);
            String body = FILES.get(name);
            byte[] bytes = body == null ? "nicht da".getBytes(StandardCharsets.UTF_8) : body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/calendar");
            ex.sendResponseHeaders(body == null ? 404 : 200, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        });
        calendars.start();
        base = TestServer.start(Map.of("CALENDAR_ALLOW_PRIVATE", "true", "WEATHER_ENABLED", "false"));
    }

    @AfterAll
    static void stop() {
        calendars.stop(0);
    }

    @BeforeEach
    void reset() {
        CalendarImportService.clearCache();
    }

    private static String day(int offset) {
        return LocalDate.parse(Dates.addDays(MONDAY, offset)).format(D);
    }

    /** Fußball dienstags 19:00–20:30 (wöchentlich), Mittwoch ganztägig belegt (Workshop 06–22 Uhr), Zahnarzt Donnerstag 10 Uhr. */
    private static String ics() {
        return "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n"
                + "BEGIN:VEVENT\r\nUID:fb\r\nSUMMARY:Fußballtraining\r\nDTSTART:" + day(1) + "T190000\r\nDTEND:" + day(1) + "T203000\r\n"
                + "RRULE:FREQ=WEEKLY;COUNT=6\r\nEND:VEVENT\r\n"
                + "BEGIN:VEVENT\r\nUID:ws\r\nSUMMARY:Workshop\r\nDTSTART:" + day(2) + "T060000\r\nDTEND:" + day(2) + "T220000\r\nEND:VEVENT\r\n"
                + "BEGIN:VEVENT\r\nUID:za\r\nSUMMARY:Zahnarzt\r\nDTSTART:" + day(3) + "T100000\r\nDTEND:" + day(3) + "T110000\r\nEND:VEVENT\r\n"
                + "END:VCALENDAR\r\n";
    }

    private static String url(String name) {
        return "http://127.0.0.1:" + calendars.getAddress().getPort() + "/cal/" + name;
    }

    private static JsonNode ok(ApiClient.Response res) {
        assertTrue(res.status() < 300, res.status() + " " + res.text());
        return res.data();
    }

    private static TestUsers.TestUser withCalendar(String email) {
        TestUsers.TestUser u = TestUsers.create(base, email);
        FILES.put(email, ics());
        ok(u.api().call("POST", "/calendar-import", Json.obj("url", url(email), "name", "Mein Kalender")));
        return u;
    }

    @Test
    void verbindenUndTermineErkennen() {
        TestUsers.TestUser u = TestUsers.create(base, "cal-basis@test.de");
        assertEquals(0, ok(u.api().call("GET", "/calendar-import")).get("sources").size());
        assertEquals(400, u.api().call("POST", "/calendar-import", Json.obj("url", "ftp://example.org/x.ics")).status());
        assertEquals(400, u.api().call("POST", "/calendar-import", Json.obj("url", url("gibtsnicht"))).status(), "404");
        FILES.put("kein-kalender", "<html>Hallo</html>");
        assertEquals(400, u.api().call("POST", "/calendar-import", Json.obj("url", url("kein-kalender"))).status());

        FILES.put("cal-basis", ics());
        JsonNode over = ok(u.api().call("POST", "/calendar-import", Json.obj("url", url("cal-basis"), "name", "Privat")));
        assertEquals(1, over.get("sources").size());
        assertEquals("Privat", over.get("sources").get(0).get("name").asText());
        assertFalse(over.toString().contains("/cal/"), "Link geht nicht an den Browser zurück");
        JsonNode sport = over.get("sport").get(0);
        assertEquals("Fußballtraining", sport.get("title").asText());
        assertEquals("other", sport.get("sport").asText());
        assertEquals(1, sport.get("weekday").asInt(), "Dienstag");
        assertTrue(sport.get("recurring").asBoolean());

        JsonNode events = ok(u.api().call("GET", "/calendar-import/events?from=" + MONDAY + "&to=" + Dates.addDays(MONDAY, 6)));
        assertEquals(3, events.get("events").size());
        assertEquals("19:00", events.get("events").get(0).get("start").asText());

        // Datei hochladen, Zeitfenster, Löschen
        ok(u.api().call("POST", "/calendar-import", Json.obj("ics", ics(), "name", "Export")));
        assertEquals(400, u.api().call("POST", "/calendar-import", Json.obj("ics", "kein Kalender")).status());
        JsonNode win = ok(u.api().call("PUT", "/calendar-import/window", Json.obj("start", "07:00", "end", "20:00")));
        assertEquals("07:00", win.get("window").get("start").asText());
        assertEquals(400, u.api().call("PUT", "/calendar-import/window", Json.obj("start", "19:00", "end", "20:00")).status(), "zu kurz");
        long id = win.get("sources").get(1).get("id").asLong();
        assertEquals(1, ok(u.api().call("DELETE", "/calendar-import/" + id)).get("sources").size());
        TestUsers.TestUser other = TestUsers.create(base, "cal-fremd@test.de");
        assertEquals(404, other.api().call("DELETE", "/calendar-import/" + win.get("sources").get(0).get("id").asLong()).status());

        // Hinweise für den Plan-Generator
        JsonNode hints = ok(u.api().call("GET", "/calendar-import/weekdays"));
        assertTrue(hints.get("connected").asBoolean());
        assertEquals(7, hints.get("days").size());
        assertEquals(1, hints.get("sport").size());
    }

    @Test
    void planWirdAnDenKalenderAngepasst() {
        TestUsers.TestUser u = withCalendar("cal-fit@test.de");
        long plan = TrainingService.createManualPlan(u.id(), "Plan", null, Dates.todayIso(), Dates.addDays(MONDAY, 13), null).get("id").asLong();
        long hard = TrainingService.addManualSession(u.id(), plan, Json.obj("date", Dates.addDays(MONDAY, 1), "sport", "run", "title", "Intervalle",
                "durationMin", 50, "intensity", "hart")).get("id").asLong();
        long workshop = TrainingService.addManualSession(u.id(), plan, Json.obj("date", Dates.addDays(MONDAY, 2), "sport", "run", "title", "Dauerlauf",
                "durationMin", 60, "intensity", "locker")).get("id").asLong();
        long normal = TrainingService.addManualSession(u.id(), plan, Json.obj("date", Dates.addDays(MONDAY, 3), "sport", "bike", "title", "Rad",
                "durationMin", 90, "intensity", "mittel")).get("id").asLong();

        JsonNode preview = ok(u.api().call("POST", "/calendar-import/fit/" + plan, Json.obj("weeks", 3)));
        assertFalse(preview.get("applied").asBoolean());
        assertEquals(Dates.addDays(MONDAY, 1), PlanRepository.getSession(u.id(), hard).get("date").asText(), "Vorschau ändert nichts");
        assertEquals(1, preview.get("summary").get("timed").asInt(), preview.toString());
        assertEquals(2, preview.get("summary").get("moved").asInt(), preview.toString());

        ok(u.api().call("POST", "/calendar-import/fit/" + plan, Json.obj("weeks", 3, "apply", true)));
        ObjectNode h = PlanRepository.getSession(u.id(), hard);
        assertNotEquals(Dates.addDays(MONDAY, 1), h.get("date").asText(), "harte Einheit nicht am Fußballtag");
        assertNotEquals(Dates.addDays(MONDAY, 2), h.get("date").asText(), "und nicht am Tag danach");
        assertTrue(h.get("calendarNote").asText().contains("Fußballtraining"));
        assertNotEquals(Dates.addDays(MONDAY, 2), PlanRepository.getSession(u.id(), workshop).get("date").asText(), "Workshop-Tag ist voll");
        assertEquals("17:00", PlanRepository.getSession(u.id(), normal).get("time").asText(), "werktags ab 17 Uhr");
        assertTrue(TrainingService.subscriptionCalendar(u.id(), "07:00").contains("T170000"), "Uhrzeit im Kalender-Abo");
        // Fremder Plan
        assertEquals(404, TestUsers.create(base, "cal-fit-fremd@test.de").api().call("POST", "/calendar-import/fit/" + plan, Json.obj()).status());
    }

    @Test
    void neuerPlanBerueksichtigtDenKalender() throws Exception {
        TestUsers.TestUser u = withCalendar("cal-gen@test.de");
        ObjectNode plan = TrainingService.generatePlan(u.id(), new TrainingService.GenerateInput("10k", "intermediate", MONDAY, null, 4, List.of(1, 3, 5)),
                p -> { }, new StreamSignal(), false);
        assertTrue(plan.has("calendarFit"), "nach dem Erstellen angepasst");
        for (JsonNode s : plan.get("sessions")) {
            if (s.get("date").asText().equals(Dates.addDays(MONDAY, 1))) {
                assertFalse("hart".equals(s.path("intensity").asText()), "keine harte Einheit am Fußballtag");
            }
        }
        long withTime = 0;
        for (JsonNode s : plan.get("sessions")) if (s.hasNonNull("time")) withTime++;
        assertTrue(withTime > 0, "Einheiten haben Uhrzeiten");
    }

    @Test
    void connectVorschlaegeMitBeidenKalendern() {
        TestUsers.TestUser a = withCalendar("cal-con-a@test.de");
        TestUsers.TestUser b = withCalendar("cal-con-b@test.de");
        String code = ok(a.api().call("POST", "/connect/invite")).get("code").asText();
        ok(b.api().call("POST", "/connect/invite/" + code + "/accept", Json.obj()));
        long id = ok(a.api().call("GET", "/connect")).get("friends").get(0).get("id").asLong();
        JsonNode s = ok(a.api().call("GET", "/connect/friends/" + id + "/suggestions?sport=run"));
        assertTrue(s.get("calendar").asBoolean());
        assertTrue(s.get("friendCalendar").asBoolean());
        boolean common = false;
        for (JsonNode d : s.get("suggestions")) {
            assertNotEquals(Dates.addDays(MONDAY, 2), d.get("date").asText(), "Workshop-Tag hat keine gemeinsame Stunde");
            common |= d.get("reasons").toString().contains("beide ab");
        }
        assertTrue(common, s.toString());
    }
}
