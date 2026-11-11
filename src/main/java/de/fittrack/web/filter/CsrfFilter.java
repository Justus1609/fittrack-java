package de.fittrack.web.filter;

import de.fittrack.lib.HttpError;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;

/**
 * Zusätzlicher CSRF-Schutz für ändernde Anfragen (requireSameOrigin im Original):
 *  - Kommt die Anfrage von einer fremden Website (Origin-Header), wird sie abgelehnt.
 *  - Anfragen mit Inhalt müssen JSON sein. Normale HTML-Formulare fremder Seiten können das nicht senden.
 *  - Moderne Browser schicken Sec-Fetch-Site mit; „cross-site“ und „same-site“ werden abgelehnt (Verbesserung 34).
 *    Der Header lässt sich von Webseiten nicht fälschen und greift auch, wenn kein Origin mitkommt.
 * Das Sitzungs-Cookie ist zusätzlich SameSite=Strict.
 */
@WebFilter(filterName = "CsrfFilter", urlPatterns = "/api/*")
public class CsrfFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        if (SAFE_METHODS.contains(req.getMethod().toUpperCase(Locale.ROOT))) {
            chain.doFilter(req, res);
            return;
        }
        String fetchSite = req.getHeader("Sec-Fetch-Site");
        if (fetchSite != null && !fetchSite.equals("same-origin") && !fetchSite.equals("none")) {
            throw HttpError.forbidden("Anfragen von fremden Websites sind nicht erlaubt.");
        }
        String origin = req.getHeader("Origin");
        if (origin != null && !origin.isEmpty()) {
            String originHost = hostOf(origin);
            if (originHost == null) throw HttpError.forbidden("Ungültige Herkunft der Anfrage.");
            String host = req.getHeader("Host");
            if (host == null || !originHost.equalsIgnoreCase(host)) throw HttpError.forbidden("Anfragen von fremden Websites sind nicht erlaubt.");
        }
        boolean hasBody = req.getContentLengthLong() > 0 || req.getHeader("Transfer-Encoding") != null;
        if (hasBody && !ApiBaseFilter.isJson(req)) throw new HttpError(415, "Bitte Daten als JSON senden.");
        chain.doFilter(req, res);
    }

    /** Host mit Port wie new URL(origin).host in JavaScript (Standard-Port wird weggelassen), sonst null. */
    static String hostOf(String origin) {
        try {
            URI uri = new URI(origin);
            if (uri.getScheme() == null || uri.getHost() == null) return null;
            int port = uri.getPort();
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            boolean defaultPort = port == -1 || (scheme.equals("http") && port == 80) || (scheme.equals("https") && port == 443);
            return uri.getHost().toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + port);
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
