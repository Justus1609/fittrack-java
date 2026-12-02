package de.fittrack.web;

import de.fittrack.lib.Json;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kalender-Links dürfen nicht auf den eigenen Rechner oder ins lokale Netz zeigen (Schutz vor SSRF). */
class CalendarSsrfTest {

    @Test
    void lokaleAdressenWerdenAbgelehnt() {
        TestUsers.TestUser u = TestUsers.create(TestServer.start(), "cal-ssrf@test.de");
        for (String url : new String[] {"http://127.0.0.1:8080/fittrack-java/api/health", "http://localhost/x.ics", "http://192.168.1.1/cal.ics",
                "http://10.0.0.5/cal.ics", "http://[::1]/cal.ics", "http://169.254.169.254/latest/meta-data"}) {
            var res = u.api().call("POST", "/calendar-import", Json.obj("url", url));
            assertEquals(400, res.status(), url + " " + res.text());
            assertTrue(res.text().contains("lokalen Netz"), url + " " + res.text());
        }
        assertEquals(400, u.api().call("POST", "/calendar-import", Json.obj("url", "https://nutzer:passwort@example.org/cal.ics")).status());
    }
}
