package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.Json;
import de.fittrack.lib.Totp;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kontosicherheit (F17/F18): Wiederherstellungscodes, Zwei-Faktor-Anmeldung, Geräteübersicht, Kalender-Abo (F4). */
class SecurityApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        base = TestServer.start(Map.of());
    }

    private static List<String> codes(JsonNode list) {
        List<String> out = new ArrayList<>();
        list.forEach(c -> out.add(c.asText()));
        return out;
    }

    @Test
    void registrierungLiefertAchtCodesUndPasswortVergessenFunktioniertGenauEinmal() {
        ApiClient api = new ApiClient(base);
        ApiClient.Response reg = api.call("POST", "/auth/register", AuthApiTest.registration("vergessen@test.de"));
        assertEquals(201, reg.status());
        List<String> codes = codes(reg.data().get("recoveryCodes"));
        assertEquals(8, codes.size());
        assertTrue(codes.get(0).matches("[A-Z2-9]{5}-[A-Z2-9]{5}"), codes.get(0));
        // Gespeichert wird nur ein HMAC, nie der Code selbst
        assertEquals(0, de.fittrack.db.Database.queryLong("SELECT COUNT(*) FROM recovery_codes WHERE code_hash = ?", codes.get(0)));

        // Falscher Code → 401 ohne Hinweis, ob die E-Mail existiert
        ApiClient anon = new ApiClient(base);
        assertEquals(401, anon.call("POST", "/auth/recover", Json.obj("email", "vergessen@test.de", "code", "AAAAA-AAAAA", "newPassword", "neues-passwort-1")).status());
        // Richtiger Code (Kleinbuchstaben und ohne Bindestrich sind egal) → neues Passwort, alle Geräte abgemeldet
        String code = codes.get(3).toLowerCase().replace("-", "");
        ApiClient.Response ok = anon.call("POST", "/auth/recover", Json.obj("email", "vergessen@test.de", "code", code, "newPassword", "neues-passwort-1"));
        assertEquals(200, ok.status(), ok.text());
        assertEquals(7, ok.data().get("remainingCodes").asInt());
        assertEquals(401, api.call("GET", "/profile").status());
        // Derselbe Code gilt kein zweites Mal
        assertEquals(401, anon.call("POST", "/auth/recover", Json.obj("email", "vergessen@test.de", "code", code, "newPassword", "noch-ein-passwort")).status());
        // Anmeldung mit dem neuen Passwort; die Daten sind noch da (Verschlüsselung hängt nicht am Passwort)
        ApiClient.Response login = anon.call("POST", "/auth/login", Json.obj("email", "vergessen@test.de", "password", "neues-passwort-1"));
        assertEquals(200, login.status());
        assertEquals(1, anon.call("GET", "/metrics?type=weight").data().get("metrics").size());
    }

    @Test
    void zweiFaktorAnmeldungMitTotpUndErsatzcode() {
        TestUsers.TestUser u = TestUsers.create(base, "totp@test.de");
        assertEquals(401, u.api().call("POST", "/profile/totp/setup", Json.obj("password", "falsch")).status());
        JsonNode setup = u.api().call("POST", "/profile/totp/setup", Json.obj("password", TestUsers.PASSWORD)).data();
        assertTrue(setup.get("otpauthUrl").asText().startsWith("otpauth://totp/FitTrack:totp%40test.de?secret="));
        byte[] secret = Totp.fromBase32(setup.get("secret").asText());
        assertEquals(400, u.api().call("POST", "/profile/totp/enable", Json.obj("code", "000000")).status());
        ApiClient.Response enabled = u.api().call("POST", "/profile/totp/enable",
                Json.obj("code", Totp.codeAt(secret, System.currentTimeMillis() / 1000)));
        assertEquals(200, enabled.status(), enabled.text());
        // Ohne vorhandene Codes gibt es beim Einschalten automatisch Ersatzcodes
        List<String> backup = codes(enabled.data().get("recoveryCodes"));
        assertEquals(8, backup.size());
        assertTrue(u.api().call("GET", "/profile/security").data().get("totp").get("enabled").asBoolean());

        // Login: Passwort allein reicht nicht mehr
        ApiClient phone = new ApiClient(base);
        JsonNode first = phone.call("POST", "/auth/login", Json.obj("email", "totp@test.de", "password", TestUsers.PASSWORD)).data();
        assertTrue(first.get("twoFactor").asBoolean());
        assertNull(first.get("user"));
        assertEquals(401, phone.call("GET", "/profile").status());
        String challenge = first.get("challenge").asText();
        assertEquals(401, phone.call("POST", "/auth/login/verify", Json.obj("challenge", challenge, "code", "123456")).status());
        ApiClient.Response verified = phone.call("POST", "/auth/login/verify",
                Json.obj("challenge", challenge, "code", Totp.codeAt(secret, System.currentTimeMillis() / 1000)));
        assertEquals(200, verified.status(), verified.text());
        assertEquals(200, phone.call("GET", "/profile").status());
        // Das Anmelde-Token gilt nur einmal
        assertEquals(401, new ApiClient(base).call("POST", "/auth/login/verify",
                Json.obj("challenge", challenge, "code", Totp.codeAt(secret, System.currentTimeMillis() / 1000))).status());

        // Ersatzcode statt Authenticator-App
        ApiClient laptop = new ApiClient(base);
        String c2 = laptop.call("POST", "/auth/login", Json.obj("email", "totp@test.de", "password", TestUsers.PASSWORD)).data().get("challenge").asText();
        ApiClient.Response viaBackup = laptop.call("POST", "/auth/login/verify", Json.obj("challenge", c2, "code", backup.get(0)));
        assertEquals(200, viaBackup.status(), viaBackup.text());
        assertEquals(7, viaBackup.data().get("recoveryCodes").get("remaining").asInt());

        // Abschalten nur mit Passwort
        assertEquals(401, u.api().call("POST", "/profile/totp/disable", Json.obj("password", "falsch")).status());
        assertEquals(200, u.api().call("POST", "/profile/totp/disable", Json.obj("password", TestUsers.PASSWORD)).status());
        assertFalse(u.api().call("GET", "/profile/security").data().get("totp").get("enabled").asBoolean());
    }

    @Test
    void geraeteuebersichtZeigtSitzungenUndBeendetEinzelne() {
        TestUsers.TestUser u = TestUsers.create(base, "geraete@test.de");
        ApiClient other = new ApiClient(base);
        other.call("POST", "/auth/login", Json.obj("email", "geraete@test.de", "password", TestUsers.PASSWORD),
                Map.of("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Version/18.0 Mobile/15E148 Safari/604.1"));
        JsonNode sessions = u.api().call("GET", "/profile/security").data().get("sessions");
        assertEquals(2, sessions.size());
        assertTrue(sessions.get(0).get("current").asBoolean(), "aktuelle Sitzung steht oben");
        JsonNode phone = sessions.get(1);
        assertEquals("Safari · iPhone", phone.get("device").asText());
        assertFalse(phone.toString().contains("token"), "kein Token in der Übersicht");
        assertEquals(200, u.api().call("DELETE", "/profile/sessions/" + phone.get("id").asText()).status());
        assertEquals(401, other.call("GET", "/profile").status());
        assertEquals(404, u.api().call("DELETE", "/profile/sessions/" + phone.get("id").asText()).status());
        assertEquals(404, u.api().call("DELETE", "/profile/sessions/kein-hash").status());
    }

    @Test
    void kalenderAboLiefertEinheitenOhneCookieUndLaesstSichAbschalten() {
        TestUsers.TestUser u = TestUsers.create(base, "kalender@test.de");
        u.api().call("POST", "/training/plans/generate", Json.obj("goal", "10k", "level", "beginner",
                "startDate", de.fittrack.domain.Dates.todayIso(), "days", Json.arrOf(1, 3, 5), "weeks", 6));
        assertFalse(u.api().call("GET", "/profile/calendar").data().get("enabled").asBoolean());
        JsonNode created = u.api().call("POST", "/profile/calendar").data();
        String token = created.get("token").asText();
        assertTrue(created.get("enabled").asBoolean());
        assertTrue(token.length() >= 40);
        // Der Token steht nur als HMAC in der Datenbank
        assertEquals(0, de.fittrack.db.Database.queryLong("SELECT COUNT(*) FROM users WHERE calendar_token_hash = ?", token));
        assertNotNull(u.api().call("GET", "/profile/calendar").data().get("createdAt").textValue());
        assertNull(u.api().call("GET", "/profile/calendar").data().get("token"));

        ApiClient calendarApp = new ApiClient(base); // ohne Cookie
        ApiClient.Response feed = calendarApp.call("GET", "/calendar/" + token + ".ics");
        assertEquals(200, feed.status());
        assertTrue(feed.headers().firstValue("content-type").orElse("").startsWith("text/calendar"));
        assertTrue(feed.text().contains("BEGIN:VEVENT"));
        assertTrue(feed.text().contains("X-WR-CALNAME:FitTrack Training"));
        assertEquals(404, calendarApp.call("GET", "/calendar/" + "x".repeat(43) + ".ics").status());

        // Neu erzeugen macht den alten Link ungültig
        String token2 = u.api().call("POST", "/profile/calendar").data().get("token").asText();
        assertEquals(404, calendarApp.call("GET", "/calendar/" + token + ".ics").status());
        assertEquals(200, calendarApp.call("GET", "/calendar/" + token2 + ".ics").status());
        assertEquals(200, u.api().call("DELETE", "/profile/calendar").status());
        assertEquals(404, calendarApp.call("GET", "/calendar/" + token2 + ".ics").status());
    }
}
