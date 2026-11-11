package de.fittrack.web.support;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.HttpError;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Basis für alle API-Servlets: kleiner Router wie in Express ("/training/plans/:id", Pfade relativ zu /api), alle HTTP-Methoden
 * inklusive PATCH (kennt HttpServlet nicht) und zentrale Fehlerbehandlung wie errorHandler im Original.
 *
 * Routen werden in der Reihenfolge geprüft, in der sie registriert sind ("/foods/custom" vor "/foods/:ref").
 */
public abstract class ApiServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = Logger.getLogger(ApiServlet.class.getName());

    /** Ein Handler liefert die JSON-Antwort oder null, wenn er selbst geschrieben hat (Stream, Datei). */
    @FunctionalInterface
    public interface Handler {
        JsonNode handle(ApiRequest r) throws Exception;
    }

    private record Route(String method, String[] segments, Handler handler) {
    }

    private final transient List<Route> routes = new ArrayList<>();

    /** Registriert die Routen des Servlets (wird einmal beim Start von Tomcat aufgerufen). */
    protected void routes() {
        // Standard: keine Routen (z. B. ApiNotFoundServlet)
    }

    @Override
    public void init() throws ServletException {
        super.init();
        routes.clear();
        routes();
    }

    protected final void get(String path, Handler handler) {
        add("GET", path, handler);
    }

    protected final void post(String path, Handler handler) {
        add("POST", path, handler);
    }

    protected final void put(String path, Handler handler) {
        add("PUT", path, handler);
    }

    protected final void patch(String path, Handler handler) {
        add("PATCH", path, handler);
    }

    protected final void delete(String path, Handler handler) {
        add("DELETE", path, handler);
    }

    private void add(String method, String path, Handler handler) {
        routes.add(new Route(method, split(path), handler));
    }

    private static String[] split(String path) {
        String p = path.startsWith("/") ? path.substring(1) : path;
        if (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? new String[0] : p.split("/", -1);
    }

    /** Pfad innerhalb der API (ohne Context-Path und "/api"), z. B. "/training/plans/5". */
    public static String apiPath(HttpServletRequest req) {
        String path = req.getServletPath() + (req.getPathInfo() == null ? "" : req.getPathInfo());
        if (path.startsWith("/api")) path = path.substring(4);
        return path.isEmpty() ? "/" : path;
    }

    private static Map<String, String> match(String[] pattern, String[] parts) {
        if (pattern.length != parts.length) return null;
        Map<String, String> params = new HashMap<>();
        for (int i = 0; i < pattern.length; i++) {
            String seg = pattern[i];
            if (seg.startsWith(":")) {
                if (parts[i].isEmpty()) return null;
                params.put(seg.substring(1), parts[i]);
            } else if (!seg.equals(parts[i])) {
                return null;
            }
        }
        return params;
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse res) throws IOException {
        String method = req.getMethod().toUpperCase(Locale.ROOT);
        if ("HEAD".equals(method)) method = "GET";
        String[] parts = split(apiPath(req));

        for (Route route : routes) {
            if (!route.method.equals(method)) continue;
            Map<String, String> params = match(route.segments, parts);
            if (params == null) continue;
            ApiRequest r = new ApiRequest(req, res, params);
            try {
                JsonNode result = route.handler.handle(r);
                if (result != null && !res.isCommitted()) ApiResponses.json(res, r.status(), result);
            } catch (HttpError e) {
                if (!res.isCommitted()) ApiResponses.error(res, e);
            } catch (Exception e) {
                if (ClientAbort.is(e)) {
                    LOG.fine("[Abbruch] " + method + " " + req.getRequestURI() + ": Client hat die Verbindung geschlossen");
                } else {
                    LOG.log(Level.SEVERE, "[Fehler] " + method + " " + req.getRequestURI(), e);
                    if (!res.isCommitted()) ApiResponses.serverError(res);
                }
            }
            return;
        }
        // Kein passender Endpunkt: wie im Original ohne Anmeldung 401, sonst 404
        if (ApiRequest.userIdOf(req) == null) ApiResponses.error(res, HttpError.unauthorized());
        else ApiResponses.error(res, new HttpError(404, "Unbekannter API-Endpunkt."));
    }
}
