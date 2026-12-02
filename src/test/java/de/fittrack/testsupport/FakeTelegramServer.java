package de.fittrack.testsupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Nachgebaute Telegram Bot API für Tests: getMe, getUpdates (aus einer Warteschlange), sendMessage und
 * sendChatAction (werden gespeichert). Es geht keine Anfrage nach außen.
 */
public final class FakeTelegramServer {

    public static final String TOKEN = "123456789:TEST-abcdefghijklmnopqrstuvwxyz0123456789";

    public final List<JsonNode> sent = Collections.synchronizedList(new ArrayList<>());
    public final List<JsonNode> actions = Collections.synchronizedList(new ArrayList<>());
    /** Bearbeitete Nachrichten (editMessageText) und bestätigte Knöpfe (answerCallbackQuery). */
    public final List<JsonNode> edits = Collections.synchronizedList(new ArrayList<>());
    public final List<JsonNode> callbackAnswers = Collections.synchronizedList(new ArrayList<>());
    private final ConcurrentLinkedQueue<ObjectNode> updates = new ConcurrentLinkedQueue<>();
    /** Dateien zum Herunterladen (getFile + /file/bot…/Pfad), z. B. Fotos. */
    private final java.util.Map<String, byte[]> files = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicLong updateId = new AtomicLong(1000);
    private final HttpServer server;

    public FakeTelegramServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/bot" + TOKEN + "/", exchange -> {
            String method = exchange.getRequestURI().getPath().substring(("/bot" + TOKEN + "/").length());
            JsonNode body = Json.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ObjectNode answer = switch (method) {
                case "getMe" -> Json.obj("ok", true, "result", Json.obj("id", 1, "is_bot", true, "username", "FitTrackTestBot"));
                case "getUpdates" -> {
                    long offset = body.path("offset").asLong(0);
                    updates.removeIf(u -> u.get("update_id").asLong() < offset);
                    yield Json.obj("ok", true, "result", Json.arr(new ArrayList<>(updates)));
                }
                case "sendMessage" -> {
                    sent.add(body);
                    yield Json.obj("ok", true, "result", Json.obj("message_id", sent.size()));
                }
                case "editMessageText" -> {
                    edits.add(body);
                    yield Json.obj("ok", true, "result", Json.obj("message_id", body.path("message_id").asLong()));
                }
                case "getFile" -> {
                    String id = body.path("file_id").asText();
                    yield files.containsKey(id) ? Json.obj("ok", true, "result", Json.obj("file_id", id, "file_path", "photos/" + id + ".jpg"))
                            : Json.obj("ok", false, "error_code", 400, "description", "Bad Request: invalid file_id");
                }
                case "answerCallbackQuery" -> {
                    callbackAnswers.add(body);
                    yield Json.obj("ok", true, "result", true);
                }
                case "sendChatAction" -> {
                    actions.add(body);
                    yield Json.obj("ok", true, "result", true);
                }
                default -> Json.obj("ok", false, "error_code", 404, "description", "Not Found");
            };
            byte[] bytes = Json.stringify(answer).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(answer.get("ok").asBoolean() ? 200 : 404, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/file/bot" + TOKEN + "/photos/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring(("/file/bot" + TOKEN + "/photos/").length()).replace(".jpg", "");
            byte[] bytes = files.get(name);
            exchange.sendResponseHeaders(bytes == null ? 404 : 200, bytes == null ? -1 : bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                if (bytes != null) out.write(bytes);
            }
        });
        server.start();
    }

    /** Ein Foto im Chat (Telegram meldet mehrere Größen; hier eine kleine und die echte). */
    public void photo(long chatId, String fileId, byte[] jpeg, int width, int height, String caption) {
        files.put(fileId, jpeg);
        ObjectNode message = Json.obj("message_id", 1,
                "from", Json.obj("id", chatId, "first_name", "Alex"),
                "chat", Json.obj("id", chatId, "type", "private"),
                "photo", Json.arrOf(
                        Json.obj("file_id", fileId + "-klein", "width", 90, "height", 67, "file_size", 1200),
                        Json.obj("file_id", fileId, "width", width, "height", height, "file_size", jpeg.length)));
        if (caption != null) message.put("caption", caption);
        updates.add(Json.obj("update_id", updateId.incrementAndGet(), "message", message));
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void stop() {
        server.stop(0);
    }

    /** Eine Nachricht in einem privaten Chat, wie Telegram sie dem Bot meldet. */
    public void incoming(long chatId, String text, String firstName) {
        updates.add(Json.obj("update_id", updateId.incrementAndGet(), "message", Json.obj(
                "message_id", 1, "text", text,
                "from", Json.obj("id", chatId, "first_name", firstName),
                "chat", Json.obj("id", chatId, "type", "private"))));
    }

    /** Ein Tipp auf einen Knopf unter der Nachricht messageId (Inline-Tastatur). */
    public void tap(long chatId, long messageId, String data) {
        updates.add(Json.obj("update_id", updateId.incrementAndGet(), "callback_query", Json.obj(
                "id", "cb" + updateId.get(), "data", data,
                "from", Json.obj("id", chatId, "first_name", "Alex"),
                "message", Json.obj("message_id", messageId, "chat", Json.obj("id", chatId, "type", "private")))));
    }

    /** Texte, die der Bot an diesen Chat geschickt hat. */
    public List<String> textsTo(long chatId) {
        List<String> out = new ArrayList<>();
        synchronized (sent) {
            for (JsonNode m : sent) if (m.get("chat_id").asLong() == chatId) out.add(m.get("text").asText());
        }
        return out;
    }
}
