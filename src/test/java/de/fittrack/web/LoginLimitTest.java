package de.fittrack.web;

import de.fittrack.lib.Json;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verbesserung 34: Fehlversuche werden zusätzlich pro Konto gezählt (nicht nur pro IP-Adresse). */
class LoginLimitTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start(Map.of());
    }

    @Test
    void nachZehnFalschenPasswoerternIstDasKontoGesperrtAndereKontenNicht() {
        TestUsers.create(base, "ziel@test.de");
        TestUsers.create(base, "anderes@test.de");
        ApiClient attacker = new ApiClient(base);
        for (int i = 0; i < 10; i++) {
            assertEquals(401, attacker.call("POST", "/auth/login", Json.obj("email", "ziel@test.de", "password", "falsch" + i)).status());
        }
        // Auch das richtige Passwort hilft jetzt nicht mehr – die Sperre gilt für das Konto
        ApiClient.Response locked = attacker.call("POST", "/auth/login", Json.obj("email", "ziel@test.de", "password", TestUsers.PASSWORD));
        assertEquals(429, locked.status());
        assertTrue(locked.headers().firstValue("retry-after").isPresent());
        // Ein anderes Konto ist nicht betroffen
        assertEquals(200, new ApiClient(base).call("POST", "/auth/login", Json.obj("email", "anderes@test.de", "password", TestUsers.PASSWORD)).status());
    }
}
