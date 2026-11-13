package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.db.DbException;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.SessionRepository;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verbesserungen 5, 6, 18, 22, 30, 31, 34, 35: Transaktionen, Sitzungen, Fehlerseiten, Header, Caching. */
class RobustnessTest {

    private static String base;
    private static String site;

    @BeforeAll
    static void start() {
        base = TestServer.start(Map.of());
        site = base.substring(0, base.length() - "/api".length());
    }

    @Test
    void abgelaufeneSitzungenWerdenAbgelehntUndAufgeraeumt() {
        TestUsers.TestUser u = TestUsers.create(base, "ablauf@test.de");
        SessionRepository.NewSession s = SessionRepository.createSession(u.id(), 7, "Test");
        assertEquals(u.id(), SessionRepository.findSessionUserId(s.token()));
        Database.update("UPDATE sessions SET expires_at = ? WHERE user_id = ?", "2000-01-01T00:00:00.000Z", u.id());
        assertNull(SessionRepository.findSessionUserId(s.token()));
        assertEquals(401, u.api().call("GET", "/profile").status());
        SessionRepository.createSession(u.id(), 7, "Test");
        Database.update("UPDATE sessions SET expires_at = ? WHERE user_id = ?", "2000-01-01T00:00:00.000Z", u.id());
        assertTrue(SessionRepository.purgeExpiredSessions() >= 1);
        assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM sessions WHERE user_id = ?", u.id()));
    }

    @Test
    void transaktionWirdBeiFehlerKomplettZurueckgerollt() {
        TestUsers.TestUser u = TestUsers.create(base, "rollback@test.de");
        assertThrows(IllegalStateException.class, () -> Database.transaction(() -> {
            Database.update("INSERT INTO user_settings (user_id, dashboard) VALUES (?, ?)", u.id(), "[]");
            throw new IllegalStateException("Abbruch mitten in der Transaktion");
        }));
        assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM user_settings WHERE user_id = ?", u.id()));
    }

    @Test
    void queryOneMeldetMehrereTreffer() {
        TestUsers.create(base, "mehrfach1@test.de");
        TestUsers.create(base, "mehrfach2@test.de");
        assertThrows(DbException.class, () -> Database.queryOne("SELECT id FROM users", rs -> rs.getLong(1)));
    }

    @Test
    void doppelklickAufErledigtLegtNurEinTrainingAn() throws Exception {
        TestUsers.TestUser u = TestUsers.create(base, "doppelklick@test.de");
        long planId = u.api().call("POST", "/training/plans", Json.obj("title", "Test", "startDate", Dates.todayIso(),
                "endDate", Dates.addDays(Dates.todayIso(), 30))).data().get("plan").get("id").asLong();
        long sessionId = u.api().call("POST", "/training/plans/" + planId + "/sessions", Json.obj("date", Dates.todayIso(), "sport", "run",
                "title", "Lauf", "durationMin", 30, "intensity", "locker")).data().get("session").get("id").asLong();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return u.api().call("PATCH", "/training/sessions/" + sessionId, Json.obj("status", "done")).status();
            }));
        }
        go.countDown();
        for (Future<Integer> f : results) assertEquals(200, f.get(30, TimeUnit.SECONDS));
        pool.shutdown();
        assertEquals(1, Database.queryLong("SELECT COUNT(*) FROM workouts WHERE session_id = ?", sessionId));
    }

    @Test
    void nanWirdWieInJavaScriptZuNull() {
        ObjectNode o = Json.obj("a", Double.NaN, "b", 1.5);
        o.put("c", Double.POSITIVE_INFINITY);
        o.set("d", Json.num(Double.NaN));
        assertEquals("{\"a\":null,\"b\":1.5,\"c\":null,\"d\":null}", Json.stringify(o));
        assertThrows(IllegalArgumentException.class, () -> Json.obj(1, "x"));
    }

    @Test
    void konstantenBleibenUnveraendert() {
        String before = Constants.fingerprint();
        TestUsers.TestUser u = TestUsers.create(base, "konstanten@test.de");
        JsonNode meta = u.api().call("GET", "/training/meta").data();
        assertTrue(meta.get("goals").has("half"));
        u.api().call("GET", "/nutrition/meta");
        // Eine Kopie zu ändern darf das Original nicht berühren
        Constants.copyOf(Constants.TRAINING_GOALS).remove("half");
        assertEquals(before, Constants.fingerprint());
    }

    @Test
    void fehlerseitenVerratenKeineServerVersion() {
        ApiClient anon = new ApiClient(site);
        ApiClient.Response delete = anon.call("DELETE", "/css/style.css");
        assertEquals(405, delete.status());
        assertFalse(delete.text().contains("Tomcat"), delete.text());
        assertFalse(delete.text().contains("Exception"));
        ApiClient.Response missing = anon.call("GET", "/gibt-es-nicht.html");
        assertEquals(404, missing.status());
        assertFalse(missing.text().contains("Tomcat"));
        // API-Fehler bleiben JSON
        TestUsers.TestUser u = TestUsers.create(base, "fehler@test.de");
        ApiClient.Response api = u.api().call("GET", "/gibt-es-nicht");
        assertEquals(404, api.status());
        assertTrue(api.data().has("error"));
    }

    @Test
    void sicherheitsHeaderCookieUndHerkunftspruefung() {
        ApiClient api = new ApiClient(base);
        ApiClient.Response health = api.call("GET", "/health");
        String permissions = health.headers().firstValue("permissions-policy").orElse("");
        assertTrue(permissions.contains("camera=(self)"), permissions);
        assertTrue(permissions.contains("geolocation=()"));
        ApiClient.Response reg = api.call("POST", "/auth/register", AuthApiTest.registration("cookie@test.de"));
        String cookie = reg.headers().firstValue("set-cookie").orElse("");
        assertTrue(cookie.matches(".*Max-Age=(604[0-9]{3}|60[0-4][0-9]{3}).*"), cookie);
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict"));
        // Sec-Fetch-Site: cross-site → abgelehnt, auch ohne Origin-Header
        assertEquals(403, api.call("PUT", "/profile", Json.obj("name", "X"), Map.of("Sec-Fetch-Site", "cross-site")).status());
        assertEquals(200, api.call("PUT", "/profile", Json.obj("name", "X"), Map.of("Sec-Fetch-Site", "same-origin")).status());
    }

    @Test
    void statischeDateienMitPassendemCaching() {
        ApiClient anon = new ApiClient(site);
        assertEquals("no-cache", anon.call("GET", "/index.html").headers().firstValue("cache-control").orElse(""));
        File[] scripts = new File("src/main/webapp/js").listFiles((d, n) -> n.matches("app\\.[0-9a-f]{8}\\.js"));
        if (scripts != null && scripts.length > 0) {
            ApiClient.Response js = anon.call("GET", "/js/" + scripts[0].getName());
            assertEquals(200, js.status());
            assertEquals("public, max-age=31536000, immutable", js.headers().firstValue("cache-control").orElse(""));
            if (new File(scripts[0].getPath() + ".gz").exists()) {
                ApiClient.Response gz = anon.call("GET", "/js/" + scripts[0].getName(), null, Map.of("Accept-Encoding", "gzip"));
                assertEquals("gzip", gz.headers().firstValue("content-encoding").orElse(""));
            }
        }
        assertEquals("no-store", new ApiClient(base).call("GET", "/health").headers().firstValue("cache-control").orElse(""));
    }

    /**
     * Nach einem Update muss der Browser die neue Startseite bekommen. index.html ist nach jedem Build gleich groß
     * (nur die Hashes der Skriptnamen ändern sich) und trägt im reproduzierbaren Build denselben Zeitstempel.
     * Ein ETag aus Größe und Änderungszeit bliebe deshalb gleich: Der Server würde „304 Not Modified“ antworten
     * und der Browser bei der alten Seite bleiben. Der ETag muss aus dem Inhalt entstehen (useStrongETags in web.xml).
     */
    @Test
    void startseiteKommtNachEinemUpdateNeu() {
        ApiClient anon = new ApiClient(site);
        String etag = anon.call("GET", "/index.html").headers().firstValue("etag").orElse("");
        assertFalse(etag.isEmpty(), "ETag fehlt");
        assertFalse(etag.startsWith("W/"), "ETag aus dem Inhalt, nicht aus Größe und Änderungszeit: " + etag);
        // Unveränderte Seite: Der Browser darf seine Kopie behalten
        assertEquals(304, anon.call("GET", "/index.html", null, Map.of("If-None-Match", etag)).status());
        // Kopie einer früheren Fassung mit gleicher Größe und gleichem Zeitstempel: Die Seite kommt neu
        File page = new File("src/main/webapp/index.html");
        String sameSizeAndTime = "W/\"" + page.length() + "-" + page.lastModified() + "\"";
        assertEquals(200, anon.call("GET", "/index.html", null, Map.of("If-None-Match", sameSizeAndTime)).status());
    }

    @Test
    void localOnlyErkenntNurLoopbackAdressen() {
        assertTrue(de.fittrack.web.filter.LocalOnlyFilterAccess.isLoopback("127.0.0.1"));
        assertTrue(de.fittrack.web.filter.LocalOnlyFilterAccess.isLoopback("::1"));
        assertTrue(de.fittrack.web.filter.LocalOnlyFilterAccess.isLoopback("0:0:0:0:0:0:0:1"));
        assertFalse(de.fittrack.web.filter.LocalOnlyFilterAccess.isLoopback("192.168.1.20"));
        assertFalse(de.fittrack.web.filter.LocalOnlyFilterAccess.isLoopback("localhost"), "keine Namensauflösung");
        assertFalse(de.fittrack.web.filter.LocalOnlyFilterAccess.isLoopback(null));
        assertEquals(403, de.fittrack.web.filter.LocalOnlyFilterAccess.statusFor("10.0.0.7"));
        assertEquals(200, de.fittrack.web.filter.LocalOnlyFilterAccess.statusFor("127.0.0.1"));
    }
}
