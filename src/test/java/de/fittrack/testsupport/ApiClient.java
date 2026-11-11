package de.fittrack.testsupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** Kleiner HTTP-Client für Tests, der sich das Sitzungs-Cookie merkt (wie ein Browser). */
public final class ApiClient {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private final String base;
    private String cookie = "";

    public ApiClient(String base) {
        this.base = base;
    }

    /** Antwort: Status, JSON (bei NDJSON eine Liste der Ereignisse) bzw. Text, Header. */
    public record Response(int status, JsonNode data, String text, HttpHeaders headers) {
        /** Bei NDJSON: das erste Ereignis eines Typs oder null. */
        public JsonNode event(String type) {
            if (!(data instanceof ArrayNode list)) return null;
            for (JsonNode e : list) if (type.equals(e.path("type").asText())) return e;
            return null;
        }
    }

    public Response call(String method, String path) {
        return call(method, path, null, Map.of());
    }

    public Response call(String method, String path, Object body) {
        return call(method, path, body, Map.of());
    }

    public Response call(String method, String path, Object body, Map<String, String> headers) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(120));
            boolean ownType = headers.keySet().stream().anyMatch(h -> h.equalsIgnoreCase("Content-Type"));
            if (body != null && !ownType) b.header("Content-Type", "application/json");
            if (!cookie.isEmpty()) b.header("Cookie", cookie);
            headers.forEach(b::header);
            HttpRequest.BodyPublisher publisher = body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : Json.stringify(body));
            HttpResponse<String> res = HTTP.send(b.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
            res.headers().firstValue("set-cookie").ifPresent(c -> cookie = c.split(";")[0]);
            String type = res.headers().firstValue("content-type").orElse("");
            JsonNode data = null;
            if (type.contains("ndjson")) {
                ArrayNode events = Json.arr();
                for (String line : res.body().trim().split("\n")) if (!line.isBlank()) events.add(Json.parse(line));
                data = events;
            } else if (type.contains("json")) {
                data = Json.parse(res.body());
            }
            return new Response(res.statusCode(), data, res.body(), res.headers());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public String cookie() {
        return cookie;
    }

    /** Sitzung direkt setzen (für Tests, die Konten ohne Login anlegen, um das Anmelde-Limit zu schonen). */
    public ApiClient withSession(String token) {
        this.cookie = "fittrack_sid=" + token;
        return this;
    }
}
