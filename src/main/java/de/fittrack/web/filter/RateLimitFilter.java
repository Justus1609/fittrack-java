package de.fittrack.web.filter;

import de.fittrack.lib.HttpError;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Rate-Limits wie im Original (Zähler pro Schlüssel in einem Zeitfenster):
 *  - Login, Registrierung, zweiter Faktor und „Passwort vergessen“: 20 Versuche in 15 Minuten pro IP-Adresse
 *    (gegen Durchprobieren von Passwörtern; zusätzlich zählt LoginAttempts Fehlversuche pro Konto)
 *  - Kalender-Abo: 60 Abrufe pro Minute pro IP-Adresse (gegen Durchprobieren von Tokens)
 *  - Freitext-Eintrag und KI-Kurzmeldung: 20 pro 10 Minuten pro Nutzer (können Tokens kosten)
 *  - KI-Coach: 30 Fragen in 10 Minuten pro Nutzer
 *  - Lebensmittelsuche: 60 Anfragen pro Minute pro Nutzer (schützt das USDA-Abfragelimit)
 *  - Telegram: 15 Testnachrichten bzw. Verbindungslinks in 10 Minuten pro Nutzer
 */
@WebFilter(filterName = "RateLimitFilter", urlPatterns = "/api/*")
public class RateLimitFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;

    /** Ein Limit mit eigenem Zähler. */
    static final class Limiter {
        private final long windowMs;
        private final int max;
        private final Function<HttpServletRequest, String> key;
        private final String message;
        private final Map<String, long[]> hits = new ConcurrentHashMap<>(); // [count, reset]

        Limiter(long windowMs, int max, Function<HttpServletRequest, String> key, String message) {
            this.windowMs = windowMs;
            this.max = max;
            this.key = key;
            this.message = message;
        }

        void check(HttpServletRequest req) {
            long now = System.currentTimeMillis();
            if (hits.size() > 10_000) hits.values().removeIf(e -> e[1] <= now); // abgelaufene Einträge aufräumen
            String k = key.apply(req);
            long[] entry = hits.compute(k, (kk, e) -> {
                if (e == null || e[1] <= now) return new long[] {1, now + windowMs};
                e[0] += 1;
                return e;
            });
            if (entry[0] > max) {
                long retryAfter = (long) Math.ceil((entry[1] - now) / 1000.0);
                throw new HttpError(429, message, null, retryAfter);
            }
        }
    }

    private static String userKey(String prefix, HttpServletRequest req) {
        return prefix + ":" + ApiRequest.userIdOf(req);
    }

    private final Limiter auth = new Limiter(15 * 60 * 1000L, 20, HttpServletRequest::getRemoteAddr,
            "Zu viele Anmeldeversuche. Bitte warte 15 Minuten.");
    private final Limiter chat = new Limiter(10 * 60 * 1000L, 30, r -> userKey("chat", r),
            "Zu viele Fragen in kurzer Zeit. Bitte warte ein paar Minuten.");
    private final Limiter search = new Limiter(60_000L, 60, r -> userKey("food-search", r),
            "Zu viele Suchanfragen. Bitte kurz warten.");
    private final Limiter calendar = new Limiter(60_000L, 60, HttpServletRequest::getRemoteAddr,
            "Zu viele Kalender-Abrufe. Bitte kurz warten.");
    private final Limiter aiSmall = new Limiter(10 * 60 * 1000L, 20, r -> userKey("ai-small", r),
            "Zu viele Anfragen in kurzer Zeit. Bitte warte ein paar Minuten.");

    private final Limiter telegram = new Limiter(10 * 60 * 1000L, 15, r -> userKey("telegram", r),
            "Zu viele Anfragen an Telegram. Bitte warte ein paar Minuten.");

    private static final java.util.Set<String> AUTH_PATHS = java.util.Set.of("/auth/login", "/auth/register", "/auth/login/verify", "/auth/recover");

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        String method = req.getMethod().toUpperCase(Locale.ROOT);
        String path = ApiServlet.apiPath(req);
        if (path.endsWith("/") && path.length() > 1) path = path.substring(0, path.length() - 1);
        boolean read = method.equals("GET") || method.equals("HEAD");
        if (method.equals("POST") && AUTH_PATHS.contains(path)) auth.check(req);
        else if (method.equals("POST") && path.equals("/ai/chat")) chat.check(req);
        else if (method.equals("POST") && (path.equals("/nutrition/parse") || path.equals("/ai/briefing") || path.equals("/nutrition/fridge/suggest") || path.equals("/nutrition/photo"))) aiSmall.check(req);
        else if (read && (path.equals("/nutrition/foods/search") || path.startsWith("/nutrition/foods/barcode/"))) search.check(req);
        else if (read && path.startsWith("/calendar/")) calendar.check(req);
        else if (method.equals("POST") && (path.equals("/telegram/test") || path.equals("/telegram/link"))) telegram.check(req);
        chain.doFilter(req, res);
    }
}
