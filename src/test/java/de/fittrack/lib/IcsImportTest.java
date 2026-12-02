package de.fittrack.lib;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** iCalendar lesen: Wiederholungen, Ausnahmen, Zeitzonen, ganztägige, geänderte und abgesagte Termine. */
class IcsImportTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 11, 16, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 14, 0, 0);

    private static String cal(String... events) {
        return "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Test//DE\r\n" + String.join("", events) + "END:VCALENDAR\r\n";
    }

    private static String event(String... lines) {
        return "BEGIN:VEVENT\r\n" + String.join("\r\n", lines) + "\r\nEND:VEVENT\r\n";
    }

    @Test
    void woechentlicheSerieMitAusnahmeUndGeaendertemTermin() {
        String ics = cal(
                event("UID:fussball", "SUMMARY:Fußballtraining", "DTSTART;TZID=Europe/Berlin:20261103T190000",
                        "DTEND;TZID=Europe/Berlin:20261103T203000", "RRULE:FREQ=WEEKLY;BYDAY=TU,TH",
                        "EXDATE;TZID=Europe/Berlin:20261119T190000"),
                // Am 24.11. eine Stunde später
                event("UID:fussball", "SUMMARY:Fußballtraining (verlegt)", "RECURRENCE-ID;TZID=Europe/Berlin:20261124T190000",
                        "DTSTART;TZID=Europe/Berlin:20261124T200000", "DTEND;TZID=Europe/Berlin:20261124T213000"));
        List<IcsImport.Occurrence> o = IcsImport.parse(ics, FROM, TO, BERLIN);
        List<String> starts = o.stream().map(x -> x.start().toString()).toList();
        assertTrue(starts.contains("2026-11-17T19:00"), starts.toString());
        assertFalse(starts.contains("2026-11-19T19:00"), "EXDATE");
        assertFalse(starts.contains("2026-11-24T19:00"), "durch RECURRENCE-ID ersetzt");
        assertTrue(starts.contains("2026-11-24T20:00"));
        assertTrue(starts.contains("2026-12-10T19:00"));
        assertEquals(90, o.get(0).minutes());
        assertEquals(7, o.size(), starts.toString());
    }

    @Test
    void utcZeitzonenGanztaegigDauerUndFaltung() {
        String ics = cal(
                event("UID:a", "SUMMARY:Zahnarzt", "DTSTART:20261118T090000Z", "DURATION:PT45M"),
                event("UID:b", "SUMMARY:Urlaub", "DTSTART;VALUE=DATE:20261201", "DTEND;VALUE=DATE:20261204"),
                event("UID:c", "SUMMARY:Konzert mit sehr langem Titel", " der weitergeht", "DTSTART;TZID=America/New_York:20261120T130000",
                        "DTEND;TZID=America/New_York:20261120T150000"),
                event("UID:d", "SUMMARY:Abgesagt", "STATUS:CANCELLED", "DTSTART:20261118T120000Z"),
                event("UID:e", "SUMMARY:Erinnerung", "TRANSP:TRANSPARENT", "DTSTART:20261118T120000Z"),
                event("UID:f", "SUMMARY:Lauftreff\\, Park", "DTSTART;TZID=Europe/Berlin:20261116T180000", "DTEND;TZID=Europe/Berlin:20261116T190000",
                        "RRULE:FREQ=DAILY;INTERVAL=2;COUNT=3"));
        List<IcsImport.Occurrence> o = IcsImport.parse(ics, FROM, TO, BERLIN);
        IcsImport.Occurrence dentist = o.stream().filter(x -> x.summary().equals("Zahnarzt")).findFirst().orElseThrow();
        assertEquals("2026-11-18T10:00", dentist.start().toString(), "UTC → Berlin (Winterzeit +1)");
        assertEquals(45, dentist.minutes());
        IcsImport.Occurrence holiday = o.stream().filter(x -> x.summary().equals("Urlaub")).findFirst().orElseThrow();
        assertTrue(holiday.allDay());
        assertEquals(3 * 24 * 60, holiday.minutes());
        IcsImport.Occurrence concert = o.stream().filter(x -> x.summary().startsWith("Konzert")).findFirst().orElseThrow();
        assertEquals("Konzert mit sehr langem Titelder weitergeht", concert.summary(), "gefaltete Zeile");
        assertEquals("2026-11-20T19:00", concert.start().toString(), "New York → Berlin");
        assertFalse(o.stream().anyMatch(x -> x.summary().equals("Abgesagt")));
        assertTrue(o.stream().filter(x -> x.summary().equals("Erinnerung")).findFirst().orElseThrow().free());
        assertEquals(List.of("2026-11-16T18:00", "2026-11-18T18:00", "2026-11-20T18:00"),
                o.stream().filter(x -> x.summary().equals("Lauftreff, Park")).map(x -> x.start().toString()).toList());
    }

    @Test
    void kaputteTermineStoerenNicht() {
        String ics = cal(event("UID:x", "SUMMARY:Kaputt", "DTSTART:gestern"), event("UID:y", "SUMMARY:Gut", "DTSTART:20261117T080000Z", "DURATION:P1W"));
        List<IcsImport.Occurrence> o = IcsImport.parse(ics, FROM, TO, BERLIN);
        assertEquals(1, o.size());
        assertEquals(7 * 24 * 60, o.get(0).minutes());
        assertTrue(IcsImport.parse("Kein Kalender", FROM, TO, BERLIN).isEmpty());
    }
}
