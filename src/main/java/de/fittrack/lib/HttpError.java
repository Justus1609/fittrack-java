package de.fittrack.lib;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Fehler mit HTTP-Status und einer verständlichen deutschen Meldung für den Browser.
 * Interne Details (Stacktraces, SQL) gehen nie an den Browser.
 */
public class HttpError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final transient JsonNode details;
    /** Für 429: Sekunden bis zum nächsten Versuch (Header Retry-After), sonst null. */
    private final Long retryAfterSeconds;

    public HttpError(int status, String message) {
        this(status, message, null, null);
    }

    public HttpError(int status, String message, JsonNode details) {
        this(status, message, details, null);
    }

    public HttpError(int status, String message, JsonNode details, Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.details = details;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public int status() {
        return status;
    }

    public JsonNode details() {
        return details;
    }

    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public static HttpError badRequest(String message) {
        return new HttpError(400, message);
    }

    public static HttpError badRequest(String message, JsonNode details) {
        return new HttpError(400, message, details);
    }

    public static HttpError unauthorized() {
        return new HttpError(401, "Bitte melde dich an.");
    }

    public static HttpError unauthorized(String message) {
        return new HttpError(401, message);
    }

    public static HttpError forbidden() {
        return new HttpError(403, "Keine Berechtigung.");
    }

    public static HttpError forbidden(String message) {
        return new HttpError(403, message);
    }

    public static HttpError notFound() {
        return new HttpError(404, "Nicht gefunden.");
    }

    public static HttpError notFound(String message) {
        return new HttpError(404, message);
    }

    public static HttpError conflict(String message) {
        return new HttpError(409, message);
    }

    public static HttpError tooManyRequests() {
        return new HttpError(429, "Zu viele Anfragen. Bitte versuche es später erneut.");
    }

    public static HttpError tooManyRequests(String message) {
        return new HttpError(429, message);
    }
}
