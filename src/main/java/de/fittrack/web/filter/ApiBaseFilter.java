package de.fittrack.web.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.RequestCache;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiResponses;
import de.fittrack.web.support.ClientAbort;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Erster Filter für alle API-Anfragen:
 *  - Cache-Control: no-store (persönliche Daten nie zwischenspeichern),
 *  - bei GET einen Zwischenspeicher für die Dauer der Anfrage öffnen (RequestCache, Verbesserung 19),
 *  - JSON-Body lesen und prüfen (wie express.json({ limit: '2mb' })): ungültig → 400, zu groß → 413,
 *  - Fehler aus späteren Filtern (401, 403, 415, 429) als JSON beantworten.
 */
@WebFilter(filterName = "ApiBaseFilter", urlPatterns = "/api/*")
public class ApiBaseFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = Logger.getLogger(ApiBaseFilter.class.getName());
    static final int MAX_BODY_BYTES = 2 * 1024 * 1024;

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        res.setHeader("Cache-Control", "no-store");
        boolean read = "GET".equals(req.getMethod()) || "HEAD".equals(req.getMethod());
        if (read) RequestCache.open();
        try {
            if (isJson(req)) req.setAttribute(ApiRequest.ATTR_BODY, readJsonBody(req));
            chain.doFilter(req, res);
        } catch (HttpError e) {
            if (!res.isCommitted()) ApiResponses.error(res, e);
        } catch (IOException | ServletException | RuntimeException e) {
            if (ClientAbort.is(e)) {
                LOG.fine("[Abbruch] " + req.getMethod() + " " + req.getRequestURI() + ": Client hat die Verbindung geschlossen");
                return;
            }
            LOG.log(Level.SEVERE, "[Fehler] " + req.getMethod() + " " + req.getRequestURI(), e);
            if (!res.isCommitted()) ApiResponses.serverError(res);
        } finally {
            if (read) RequestCache.close();
        }
    }

    /** Content-Type ist application/json (Parameter wie charset sind erlaubt). */
    static boolean isJson(HttpServletRequest req) {
        String type = req.getContentType();
        if (type == null) return false;
        int semicolon = type.indexOf(';');
        String mime = (semicolon >= 0 ? type.substring(0, semicolon) : type).trim().toLowerCase(Locale.ROOT);
        return mime.equals("application/json");
    }

    private static JsonNode readJsonBody(HttpServletRequest req) throws IOException {
        if (req.getContentLengthLong() > MAX_BODY_BYTES) throw new HttpError(413, "Die Anfrage ist zu groß.");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        try (InputStream in = req.getInputStream()) {
            int n;
            while ((n = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, n);
                if (buffer.size() > MAX_BODY_BYTES) throw new HttpError(413, "Die Anfrage ist zu groß.");
            }
        }
        byte[] bytes = buffer.toByteArray();
        if (bytes.length == 0) return Json.obj();
        try {
            JsonNode node = Json.parse(bytes);
            // Wie body-parser im strengen Modus: nur Objekte und Listen
            if (node == null || !node.isContainerNode()) throw HttpError.badRequest("Ungültiges JSON in der Anfrage.");
            return node;
        } catch (JsonProcessingException e) {
            throw HttpError.badRequest("Ungültiges JSON in der Anfrage.");
        }
    }
}
