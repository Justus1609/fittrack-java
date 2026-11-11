package de.fittrack.web;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.lib.Json;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Anmeldung und Registrierung über HTTP (Teile von server/tests/api.test.js). */
class AuthApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start();
    }

    static ObjectNode registration(String email) {
        return Json.obj("name", "Testperson", "email", email, "password", "sicher12345", "birthDate", "1994-06-01",
                "sex", "female", "heightCm", 170, "weightKg", 64, "activityLevel", "light", "nutritionGoal", "maintain",
                "consent", true);
    }

    @Test
    void healthOhneAnmeldung() {
        ApiClient api = new ApiClient(base);
        ApiClient.Response res = api.call("GET", "/health");
        assertEquals(200, res.status());
        assertEquals("ok", res.data().get("status").asText());
        assertEquals("no-store", res.headers().firstValue("cache-control").orElse(""));
    }

    @Test
    void registrierungBrauchtEinwilligungUndMindestalter() {
        ApiClient api = new ApiClient(base);
        assertEquals(400, api.call("POST", "/auth/register", registration("a@test.de").put("consent", false)).status());
        assertEquals(400, api.call("POST", "/auth/register", registration("a@test.de").put("birthDate", "2015-01-01")).status());
        assertEquals("Du musst mindestens 16 Jahre alt sein.",
                api.call("POST", "/auth/register", registration("a@test.de").put("birthDate", "2015-01-01")).data().get("error").asText());
    }

    @Test
    void sessionCookieIstHttpOnlyUndSameSiteStrictMitContextPfad() {
        ApiClient api = new ApiClient(base);
        ApiClient.Response res = api.call("POST", "/auth/register", registration("cookie@test.de"));
        assertEquals(201, res.status(), res.text());
        String setCookie = res.headers().firstValue("set-cookie").orElse("");
        assertTrue(setCookie.contains("HttpOnly"), setCookie);
        assertTrue(setCookie.contains("SameSite=Strict"), setCookie);
        assertTrue(setCookie.contains("Path=/fittrack-java"), setCookie);
        assertFalse(res.headers().allValues("set-cookie").stream().anyMatch(c -> c.startsWith("JSESSIONID")));
        // Gewicht wurde als erster Messwert gespeichert, Profil mit Standardwerten
        ObjectNode user = (ObjectNode) res.data().get("user");
        assertEquals("pending", user.get("aiStatus").asText());
        assertEquals("light", user.get("profile").get("activityLevel").asText());
        assertEquals(170, user.get("profile").get("heightCm").asInt());
        assertTrue(user.get("profile").get("heightCm").isIntegralNumber(), "Ganzzahl wie in JavaScript");
    }

    @Test
    void doppelteEmailErgibt409() {
        ApiClient api = new ApiClient(base);
        assertEquals(201, api.call("POST", "/auth/register", registration("doppelt@test.de")).status());
        ApiClient.Response again = new ApiClient(base).call("POST", "/auth/register", registration("DOPPELT@test.de"));
        assertEquals(409, again.status());
        assertEquals("Diese E-Mail-Adresse ist bereits registriert.", again.data().get("error").asText());
    }

    @Test
    void loginMeUndLogout() {
        new ApiClient(base).call("POST", "/auth/register", registration("login@test.de"));
        ApiClient api = new ApiClient(base);
        assertTrue(api.call("GET", "/auth/me").data().get("user").isNull());

        ApiClient.Response wrong = api.call("POST", "/auth/login", Json.obj("email", "login@test.de", "password", "falsch"));
        assertEquals(401, wrong.status());
        assertEquals("E-Mail oder Passwort ist falsch.", wrong.data().get("error").asText());
        assertEquals(401, api.call("POST", "/auth/login", Json.obj("email", "gibtsnicht@test.de", "password", "x")).status());

        ApiClient.Response ok = api.call("POST", "/auth/login", Json.obj("email", "Login@Test.de", "password", "sicher12345"));
        assertEquals(200, ok.status(), ok.text());
        assertEquals("login@test.de", api.call("GET", "/auth/me").data().get("user").get("email").asText());

        ApiClient.Response out = api.call("POST", "/auth/logout");
        assertEquals(200, out.status());
        assertTrue(out.headers().firstValue("set-cookie").orElse("").contains("Expires=Thu, 01 Jan 1970"));
        assertTrue(api.call("GET", "/auth/me").data().get("user").isNull());
    }

    @Test
    void ungueltigesJsonUndUnbekannteEndpunkte() {
        ApiClient api = new ApiClient(base);
        ApiClient.Response bad = api.call("POST", "/auth/login", "{kaputt");
        assertEquals(400, bad.status());
        assertEquals("Ungültiges JSON in der Anfrage.", bad.data().get("error").asText());
        assertEquals(401, api.call("GET", "/auth/gibtsnicht").status());
    }

    @Test
    void inDerDatenbankStehenKeineKlartextDaten() {
        ApiClient api = new ApiClient(base);
        api.call("POST", "/auth/register", registration("klartext@test.de").put("name", "Erkennbarer Name"));
        List<String> rows = Database.query("SELECT * FROM users", rs -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) sb.append(rs.getString(i)).append('|');
            return sb.toString();
        });
        String dump = String.join("\n", rows) + String.join("\n",
                Database.query("SELECT value_enc FROM body_metrics", rs -> rs.getString(1)));
        assertFalse(dump.contains("Erkennbarer Name"));
        assertFalse(dump.contains("klartext@test.de"));
        assertFalse(dump.contains("1994-06-01"));
    }
}
