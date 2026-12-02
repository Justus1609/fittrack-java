package de.fittrack.service.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.lib.HttpClients;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Zugriff auf die Telegram Bot API (https://core.telegram.org/bots/api) – nur die drei Methoden, die FitTrack braucht:
 * getMe (Name des Bots), getUpdates (eingehende Nachrichten abholen) und sendMessage.
 *
 * Der Bot-Token steht bei Telegram in der Adresse (…/bot&lt;Token&gt;/sendMessage). Deshalb gelangt hier keine
 * Adresse und kein Text einer Ausnahme der HTTP-Bibliothek in Fehlermeldungen oder Logs.
 *
 * Neue Nachrichten werden abgeholt (getUpdates), nicht zugestellt (Webhook): Ein Webhook bräuchte eine öffentlich
 * erreichbare HTTPS-Adresse, FitTrack läuft aber lokal.
 */
public final class TelegramClient {

    private static final String DEFAULT_BASE = "https://api.telegram.org";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static volatile HttpClient http;

    private TelegramClient() {
    }

    /** Fehler der Bot-API mit dem Statuscode von Telegram (0 = nicht erreichbar). */
    public static final class TelegramException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int code;

        TelegramException(int code, String message) {
            super(message);
            this.code = code;
        }

        public int code() {
            return code;
        }

        /** Der Nutzer hat den Bot blockiert oder den Chat gelöscht: Weitere Versuche sind zwecklos. */
        public boolean chatGone() {
            return code == 403 || (code == 400 && getMessage() != null && getMessage().contains("chat not found"));
        }
    }

    private static HttpClient client() {
        HttpClient c = http;
        if (c == null) {
            synchronized (TelegramClient.class) {
                if (http == null) http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
                c = http;
            }
        }
        return c;
    }

    /** Beim Herunterfahren der Anwendung: Client freigeben. */
    public static synchronized void shutdown() {
        HttpClients.close(http);
        http = null;
    }

    private static JsonNode call(String method, ObjectNode body) {
        return call(method, body, TIMEOUT);
    }

    private static JsonNode call(String method, ObjectNode body, Duration timeout) {
        AppConfig.Telegram config = AppConfig.get().telegram;
        if (!config.configured) throw new TelegramException(0, "Kein Telegram-Bot eingerichtet.");
        String base = config.baseUrl != null ? config.baseUrl : DEFAULT_BASE;
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/bot" + config.token() + "/" + method))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body)))
                .build();
        HttpResponse<String> res;
        // Eigene, harte Zeitgrenze zusätzlich zu request.timeout(): Nach Ruhezustand oder Netzwechsel kann eine
        // Verbindung hängen, ohne dass die Zeitgrenze des HttpClient greift – dann stand der Abhol-Thread stundenlang.
        java.util.concurrent.CompletableFuture<HttpResponse<String>> future = client().sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            res = future.get(timeout.toMillis() + 5_000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            throw new TelegramException(0, "Telegram ist gerade nicht erreichbar.");
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new TelegramException(0, "Telegram ist gerade nicht erreichbar.");
        }
        JsonNode answer;
        try {
            answer = Json.parse(res.body());
        } catch (IllegalArgumentException e) {
            throw new TelegramException(res.statusCode(), "Telegram hat eine unerwartete Antwort geliefert.");
        }
        if (answer == null || !answer.path("ok").asBoolean(false)) {
            int code = answer != null && answer.has("error_code") ? answer.get("error_code").asInt() : res.statusCode();
            String description = answer == null ? null : Json.str(answer, "description");
            throw new TelegramException(code, description == null ? "Telegram hat die Anfrage abgelehnt (" + code + ")." : description);
        }
        return answer.get("result");
    }

    /** Angaben zum Bot, u. a. "username" (für den Link https://t.me/&lt;username&gt;). */
    public static JsonNode getMe() {
        return call("getMe", Json.obj());
    }

    /** Schickt eine Nachricht mit HTML-Formatierung (fett, kursiv) in einen Chat. */
    public static void sendMessage(long chatId, String html) {
        call("sendMessage", Json.obj("chat_id", chatId, "text", html, "parse_mode", "HTML"));
    }

    /** Nachricht mit Knöpfen darunter (Inline-Tastatur); liefert die message_id, damit sie später bearbeitet werden kann. */
    public static long sendMessage(long chatId, String html, JsonNode replyMarkup) {
        ObjectNode body = Json.obj("chat_id", chatId, "text", html, "parse_mode", "HTML");
        if (replyMarkup != null) body.set("reply_markup", replyMarkup);
        return call("sendMessage", body).path("message_id").asLong();
    }

    /**
     * Ersetzt Text und Knöpfe einer eigenen Nachricht (der Check-in blättert so in einer Nachricht weiter).
     * Ist nichts anders als vorher (doppelt getippt), meldet Telegram „message is not modified“ – das ist kein Fehler.
     */
    public static void editMessage(long chatId, long messageId, String html, JsonNode replyMarkup) {
        ObjectNode body = Json.obj("chat_id", chatId, "message_id", messageId, "text", html, "parse_mode", "HTML");
        if (replyMarkup != null) body.set("reply_markup", replyMarkup);
        try {
            call("editMessageText", body);
        } catch (TelegramException e) {
            if (e.getMessage() == null || !e.getMessage().contains("not modified")) throw e;
        }
    }

    /** Bestätigt einen Knopfdruck (sonst dreht sich in Telegram die Uhr am Knopf); text erscheint kurz oben im Chat. */
    public static void answerCallback(String callbackId, String text, boolean alert) {
        ObjectNode body = Json.obj("callback_query_id", callbackId);
        if (text != null) {
            body.put("text", text);
            body.put("show_alert", alert);
        }
        call("answerCallbackQuery", body);
    }

    /** Pfad einer Datei (z. B. eines Fotos) auf den Servern von Telegram; gültig für etwa eine Stunde. */
    public static String filePath(String fileId) {
        return Json.str(call("getFile", Json.obj("file_id", fileId)), "file_path");
    }

    /** Lädt eine Datei von Telegram herunter (höchstens maxBytes, sonst Fehler). */
    public static byte[] download(String filePath, int maxBytes) {
        AppConfig.Telegram config = AppConfig.get().telegram;
        if (!config.configured) throw new TelegramException(0, "Kein Telegram-Bot eingerichtet.");
        String base = config.baseUrl != null ? config.baseUrl : DEFAULT_BASE;
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/file/bot" + config.token() + "/" + filePath))
                .timeout(TIMEOUT.plusSeconds(10)).GET().build();
        try {
            HttpResponse<byte[]> res = client().send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200) throw new TelegramException(res.statusCode(), "Datei ließ sich nicht laden.");
            if (res.body().length > maxBytes) throw new TelegramException(413, "Datei zu groß.");
            return res.body();
        } catch (IOException e) {
            throw new TelegramException(0, "Telegram ist gerade nicht erreichbar.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TelegramException(0, "Telegram ist gerade nicht erreichbar.");
        }
    }

    /** Zeigt im Chat „schreibt …“ an (Telegram blendet es nach etwa 5 Sekunden oder mit der nächsten Nachricht aus). */
    public static void sendTyping(long chatId) {
        call("sendChatAction", Json.obj("chat_id", chatId, "action", "typing"));
    }

    /**
     * Holt neue Nachrichten an den Bot ab. Mit offset = letzte update_id + 1 gelten alle früheren als erledigt
     * und kommen nicht wieder. Mit waitSeconds &gt; 0 wartet Telegram so lange auf neue Nachrichten (Long-Polling):
     * Eine Nachricht kommt dann sofort an, ohne dass FitTrack ständig nachfragen muss.
     */
    public static List<JsonNode> getUpdates(long offset, int waitSeconds) {
        ObjectNode body = Json.obj("timeout", waitSeconds, "allowed_updates", Json.arrOf("message", "callback_query"));
        if (offset > 0) body.put("offset", offset);
        List<JsonNode> out = new ArrayList<>();
        JsonNode result = call("getUpdates", body, TIMEOUT.plusSeconds(waitSeconds));
        if (result != null && result.isArray()) result.forEach(out::add);
        return out;
    }
}
