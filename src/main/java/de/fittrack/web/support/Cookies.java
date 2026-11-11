package de.fittrack.web.support;

import de.fittrack.config.AppConfig;

import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Sitzungs-Cookie (Port von setSessionCookie/clearSessionCookie aus server/middleware/auth.js).
 *
 * Servlet 4.0 kennt kein SameSite, deshalb wird der Set-Cookie-Header selbst geschrieben:
 *  - HttpOnly: JavaScript im Browser kann das Cookie nicht lesen (Schutz vor XSS-Diebstahl).
 *  - SameSite=Strict: Andere Websites können keine Anfragen mit diesem Cookie auslösen (CSRF-Schutz).
 *  - Path = Context-Path der Anwendung (z. B. /fittrack-java), damit andere Apps auf dem Tomcat es nicht sehen.
 */
public final class Cookies {

    public static final String SESSION_COOKIE = "fittrack_sid";

    private static final DateTimeFormatter HTTP_DATE =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC);

    private Cookies() {
    }

    public static String read(HttpServletRequest req, String name) {
        Cookie[] cookies = req.getCookies();
        if (cookies == null) return null;
        for (Cookie c : cookies) {
            if (name.equals(c.getName())) return c.getValue();
        }
        return null;
    }

    private static String path(HttpServletRequest req) {
        String ctx = req.getContextPath();
        return ctx == null || ctx.isEmpty() ? "/" : ctx;
    }

    /**
     * Expires für alte Browser, Max-Age (Sekunden, hat Vorrang) für alle anderen – unabhängig von der Uhr
     * des Rechners (Verbesserung 34).
     */
    private static String attributes(HttpServletRequest req, String expires, long maxAgeSeconds) {
        StringBuilder sb = new StringBuilder();
        sb.append("; Path=").append(path(req));
        sb.append("; Expires=").append(expires);
        sb.append("; Max-Age=").append(Math.max(0, maxAgeSeconds));
        sb.append("; HttpOnly");
        if (AppConfig.get().secureCookies) sb.append("; Secure");
        sb.append("; SameSite=Strict");
        return sb.toString();
    }

    public static void setSession(HttpServletRequest req, HttpServletResponse res, String token, String expiresAtIso) {
        Instant expiresAt = Instant.parse(expiresAtIso);
        long maxAge = expiresAt.getEpochSecond() - Instant.now().getEpochSecond();
        res.addHeader("Set-Cookie", SESSION_COOKIE + "=" + token + attributes(req, HTTP_DATE.format(expiresAt), maxAge));
    }

    public static void clearSession(HttpServletRequest req, HttpServletResponse res) {
        res.addHeader("Set-Cookie", SESSION_COOKIE + "=" + attributes(req, HTTP_DATE.format(Instant.EPOCH), 0));
    }
}
