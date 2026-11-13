package de.fittrack.web.filter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Caching für statische Dateien (Verbesserung 6). Die API setzt ihr eigenes Cache-Control: no-store.
 *
 *  - Dateien mit Inhalts-Hash im Namen (js/app.1a2b3c4d.js) ändern sich nie → ein Jahr, immutable.
 *  - index.html, Service Worker und Manifest → no-cache: Der Browser fragt jedes Mal nach (ETag/304),
 *    damit nach einem Deployment sofort die neuen Skripte geladen werden.
 *  - Übrige Dateien (CSS, Icons) → no-cache mit ETag; das kostet nur eine kurze 304-Antwort.
 *
 * Der ETag entsteht aus dem Inhalt der Datei (useStrongETags in web.xml), nicht aus Größe und Änderungszeit:
 * Im reproduzierbaren Build tragen alle Dateien denselben Zeitstempel, und index.html ist nach jedem Build gleich
 * groß. Sonst bekäme der Browser nach einem Update „304 Not Modified“ und bliebe bei der alten Seite.
 *
 * Komprimiert wird nicht hier, sondern vorab beim Bauen (Webpack erzeugt .br und .gz); das DefaultServlet
 * liefert sie aus, wenn der Browser sie versteht (precompressed in web.xml).
 */
@WebFilter(filterName = "StaticCacheFilter", urlPatterns = "/*")
public class StaticCacheFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;
    static final Pattern HASHED = Pattern.compile(".*\\.[0-9a-f]{8}\\.(js|css)(\\.LICENSE\\.txt)?$");

    static String cacheControlFor(String path) {
        if (path.startsWith("/api/") || path.equals("/api")) return null;
        if (HASHED.matcher(path).matches()) return "public, max-age=31536000, immutable";
        return "no-cache";
    }

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        String path = req.getServletPath() + (req.getPathInfo() == null ? "" : req.getPathInfo());
        String value = cacheControlFor(path);
        if (value != null) res.setHeader("Cache-Control", value);
        chain.doFilter(req, res);
    }
}
