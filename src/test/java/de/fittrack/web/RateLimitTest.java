package de.fittrack.web;

import de.fittrack.lib.Json;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rate-Limit für Login/Registrierung (eigene Klasse = eigene JVM, damit andere Tests nicht ausgebremst werden). */
class RateLimitTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    @Test
    void loginRateLimitNach20Versuchen() {
        ApiClient api = new ApiClient(base);
        int last = 0;
        for (int i = 0; i < 21; i++) last = api.call("POST", "/auth/login", Json.obj("email", "x@y.de", "password", "")).status();
        ApiClient.Response limited = api.call("POST", "/auth/login", Json.obj("email", "x@y.de", "password", ""));
        assertEquals(429, last);
        assertEquals(429, limited.status());
        assertEquals("Zu viele Anmeldeversuche. Bitte warte 15 Minuten.", limited.data().get("error").asText());
        assertTrue(limited.headers().firstValue("retry-after").isPresent());
    }
}
