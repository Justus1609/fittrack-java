package de.fittrack.web.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Validate;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.Map;

/**
 * Eine API-Anfrage mit allem, was ein Handler braucht: angemeldeter Nutzer, Pfadparameter,
 * Query-Parameter und der (bereits geprüfte) JSON-Body – entspricht req/res in Express.
 */
public final class ApiRequest {

    public static final String ATTR_USER_ID = "fittrack.userId";
    public static final String ATTR_SESSION_TOKEN = "fittrack.sessionToken";
    public static final String ATTR_BODY = "fittrack.body";

    private final HttpServletRequest req;
    private final HttpServletResponse res;
    private final Map<String, String> params;
    private int status = 200;

    public ApiRequest(HttpServletRequest req, HttpServletResponse res, Map<String, String> params) {
        this.req = req;
        this.res = res;
        this.params = params;
    }

    public static Long userIdOf(HttpServletRequest req) {
        Object v = req.getAttribute(ATTR_USER_ID);
        return v instanceof Long l ? l : null;
    }

    /** ID des angemeldeten Nutzers; ohne Anmeldung 401. */
    public long userId() {
        Long id = userIdOf(req);
        if (id == null) throw HttpError.unauthorized();
        return id;
    }

    public Long userIdOrNull() {
        return userIdOf(req);
    }

    public String sessionToken() {
        Object v = req.getAttribute(ATTR_SESSION_TOKEN);
        return v instanceof String s ? s : null;
    }

    /** Pfadparameter, z. B. ":id" aus "/plans/:id". */
    public String param(String name) {
        return params.get(name);
    }

    /** Pfadparameter als positive Ganzzahl (sonst 400). */
    public long idParam(String name) {
        return Validate.id(params.get(name));
    }

    /** Query-Parameter als Text oder null. */
    public String query(String name) {
        return req.getParameter(name);
    }

    /** Query-Parameter als JSON-Text (für die Validierung) oder null. */
    public JsonNode q(String name) {
        return Validate.of(req.getParameter(name));
    }

    /** Geparster JSON-Body oder null (wie req.body in Express ohne JSON-Inhalt). */
    public JsonNode body() {
        Object v = req.getAttribute(ATTR_BODY);
        return v instanceof JsonNode n ? n : null;
    }

    /** Body muss ein JSON-Objekt sein, sonst 400 „Anfrage fehlt oder ist ungültig.“ */
    public ObjectNode bodyObject() {
        return Validate.object(body(), "Anfrage");
    }

    public void status(int status) {
        this.status = status;
    }

    public int status() {
        return status;
    }

    public HttpServletRequest raw() {
        return req;
    }

    public HttpServletResponse response() {
        return res;
    }
}
