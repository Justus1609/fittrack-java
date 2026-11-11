package de.fittrack.testsupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * Nachgebaute Claude API für Tests: POST /v1/messages antwortet als Server-Sent Events im Format der echten API.
 * Antworten werden der Reihe nach geliefert; jede Anfrage wird gespeichert (calls), damit Tests die Parameter prüfen können.
 * Es gehen keine Anfragen nach außen, es entstehen keine Kosten.
 */
public final class FakeAnthropicServer {

    /** Eine vorbereitete Antwort: Inhaltsblöcke + stop_reason oder ein HTTP-Fehler. */
    public record Reply(int status, List<ObjectNode> content, String stopReason, String errorMessage) {
    }

    public static Reply text(String text) {
        return new Reply(200, List.of(Json.obj("type", "text", "text", text)), "end_turn", null);
    }

    public static Reply blocks(String stopReason, ObjectNode... content) {
        return new Reply(200, List.of(content), stopReason, null);
    }

    public static Reply error(int status, String message) {
        return new Reply(status, List.of(), null, message);
    }

    public static ObjectNode textBlock(String text) {
        return Json.obj("type", "text", "text", text);
    }

    public static ObjectNode toolUse(String id, String name, ObjectNode input) {
        return Json.obj("type", "tool_use", "id", id, "name", name, "input", input);
    }

    public final List<JsonNode> calls = Collections.synchronizedList(new ArrayList<>());
    private final ConcurrentLinkedDeque<Function<JsonNode, Reply>> replies = new ConcurrentLinkedDeque<>();
    private final HttpServer server;

    public FakeAnthropicServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", this::handle);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        calls.clear();
        replies.clear();
    }

    public void reply(Reply reply) {
        replies.add(params -> reply);
    }

    /** Antwort, die von den Parametern der Anfrage abhängt (Prüfungen im Test möglich). */
    public void reply(Function<JsonNode, Reply> reply) {
        replies.add(reply);
    }

    private void handle(HttpExchange ex) throws IOException {
        JsonNode params = Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        calls.add(params);
        Function<JsonNode, Reply> next = replies.poll();
        Reply reply;
        try {
            reply = next == null ? error(500, "Keine weitere Testantwort vorbereitet") : next.apply(params);
        } catch (AssertionError | RuntimeException e) {
            reply = error(400, "Prüfung im Test fehlgeschlagen: " + e.getMessage());
        }
        if (reply.status() != 200) {
            byte[] body = Json.stringify(Json.obj("type", "error", "error",
                    Json.obj("type", reply.status() == 400 ? "invalid_request_error" : "api_error", "message", reply.errorMessage()))).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(reply.status(), body.length);
            ex.getResponseBody().write(body);
            ex.close();
            return;
        }
        ex.getResponseHeaders().add("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, 0);
        try (OutputStream out = ex.getResponseBody()) {
            String model = params.path("model").asText("claude-sonnet-5");
            event(out, "message_start", Json.obj("type", "message_start", "message", Json.obj(
                    "id", "msg_test", "type", "message", "role", "assistant", "model", model, "content", Json.arr(),
                    "stop_reason", null, "stop_sequence", null, "usage", Json.obj("input_tokens", 1000, "output_tokens", 1))));
            for (int i = 0; i < reply.content().size(); i++) {
                ObjectNode block = reply.content().get(i);
                if (block.get("type").asText().equals("text")) {
                    event(out, "content_block_start", Json.obj("type", "content_block_start", "index", i, "content_block", Json.obj("type", "text", "text", "")));
                    String text = block.get("text").asText();
                    for (int pos = 0; pos < text.length(); pos += 400) {
                        String chunk = text.substring(pos, Math.min(text.length(), pos + 400));
                        event(out, "content_block_delta", Json.obj("type", "content_block_delta", "index", i, "delta", Json.obj("type", "text_delta", "text", chunk)));
                    }
                } else {
                    event(out, "content_block_start", Json.obj("type", "content_block_start", "index", i, "content_block",
                            Json.obj("type", "tool_use", "id", block.get("id"), "name", block.get("name"), "input", Json.obj())));
                    event(out, "content_block_delta", Json.obj("type", "content_block_delta", "index", i,
                            "delta", Json.obj("type", "input_json_delta", "partial_json", Json.stringify(block.get("input")))));
                }
                event(out, "content_block_stop", Json.obj("type", "content_block_stop", "index", i));
            }
            event(out, "message_delta", Json.obj("type", "message_delta", "delta", Json.obj("stop_reason", reply.stopReason(), "stop_sequence", null),
                    "usage", Json.obj("input_tokens", 1000, "output_tokens", 2000)));
            event(out, "message_stop", Json.obj("type", "message_stop"));
        }
    }

    private static void event(OutputStream out, String name, ObjectNode data) throws IOException {
        out.write(("event: " + name + "\ndata: " + Json.stringify(data) + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    public void stop() {
        server.stop(0);
    }

    /** Hilfe für Tests: die letzte Nachricht einer Anfrage. */
    public static JsonNode lastMessage(JsonNode params) {
        ArrayNode messages = (ArrayNode) params.get("messages");
        return messages.get(messages.size() - 1);
    }
}
