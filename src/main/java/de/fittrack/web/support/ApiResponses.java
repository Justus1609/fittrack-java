package de.fittrack.web.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Schreibt JSON-Antworten und Fehler im Format des Originals: { "error": "...", "details": ... }. */
public final class ApiResponses {

    private ApiResponses() {
    }

    public static void json(HttpServletResponse res, int status, JsonNode body) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.setCharacterEncoding("UTF-8");
        byte[] bytes = Json.MAPPER.writeValueAsBytes(body);
        res.setContentLength(bytes.length);
        res.getOutputStream().write(bytes);
    }

    /** Fehlerantwort; interne Details gehen nie an den Browser. */
    public static void error(HttpServletResponse res, HttpError e) throws IOException {
        if (e.retryAfterSeconds() != null) res.setHeader("Retry-After", String.valueOf(e.retryAfterSeconds()));
        ObjectNode body = Json.obj("error", e.getMessage());
        if (e.details() != null) body.set("details", e.details());
        json(res, e.status(), body);
    }

    public static void serverError(HttpServletResponse res) throws IOException {
        json(res, 500, Json.obj("error", "Interner Serverfehler."));
    }
}
