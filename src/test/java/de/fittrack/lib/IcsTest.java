package de.fittrack.lib;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Port von server/tests/ics.test.js. */
class IcsTest {

    @Test
    void gueltigerAufbauCrlfMax75BytePmZeileSonderzeichenMaskiert() {
        String ics = Ics.buildCalendar("Halbmarathon, Plan; Test", List.of(
                new Ics.Event("a@x", "2026-11-03", null, null, "Intervalle: 6 × 3 min", "Zeile 1\nZeile 2, mit Komma; und Semikolon. ".repeat(5), null),
                new Ics.Event("b@x", "2026-11-05", "18:30", 45, "Lockerer Lauf", null, null)));
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\n"));
        assertTrue(ics.endsWith("END:VCALENDAR\r\n"));
        for (String line : ics.split("\r\n")) {
            assertTrue(line.getBytes(StandardCharsets.UTF_8).length <= 75, "zu lang: " + line);
        }
        assertTrue(ics.contains("X-WR-CALNAME:Halbmarathon\\, Plan\\; Test"));
        assertTrue(ics.contains("DTSTART;VALUE=DATE:20261103"));
        assertTrue(ics.contains("DTEND;VALUE=DATE:20261104"));
        assertTrue(ics.contains("DTSTART:20261105T183000"));
        assertTrue(ics.contains("DTEND:20261105T191500"));
        // Entfaltete Beschreibung enthält maskierte Zeilenumbrüche
        String unfolded = ics.replace("\r\n ", "");
        assertTrue(unfolded.contains("DESCRIPTION:Zeile 1\\nZeile 2\\, mit Komma\\; und Semikolon."));
    }
}
