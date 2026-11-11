package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.AiAccess;
import de.fittrack.service.BriefingService;
import de.fittrack.service.ai.AiProviders;
import de.fittrack.service.ai.ChatService;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.ai.DemoChat;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;
import de.fittrack.web.support.NdjsonStream;

import javax.servlet.annotation.WebServlet;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/** KI-Status und KI-Coach (Port von server/routes/ai.js). Das Rate-Limit setzt der RateLimitFilter. */
@WebServlet(name = "AiServlet", urlPatterns = "/api/ai/*")
public class AiServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = Logger.getLogger(AiServlet.class.getName());

    @Override
    protected void routes() {
        get("/ai/status", r -> {
            User user = UserRepository.findById(r.userId());
            ObjectNode status = AiAccess.aiStatusFor(r.userId());
            status.put("modelLabel", AppConfig.get().ai.configured ? ClaudeProvider.modelLabel() : null);
            status.set("generator", AiProviders.aiInfo(user));
            return status;
        });
        post("/ai/chat", this::chat);
        // Tages-Kurzmeldung von Claude formulieren lassen (F10); ohne KI kommt sie regelbasiert über /dashboard
        post("/ai/briefing", r -> {
            String date = Validate.isoDateOpt(r.bodyObject().get("date"), "Datum");
            return Json.obj("briefing", BriefingService.withAi(r.userId(), date != null ? date : Dates.todayIso()));
        });
    }

    /** Prüft den Gesprächsverlauf aus dem Browser (nur Text, begrenzte Länge). */
    static List<ChatService.ChatMessage> parseMessages(JsonNode raw) {
        ArrayNode all = Validate.array(raw, "Nachrichten", 40, false);
        List<JsonNode> list = new ArrayList<>();
        all.forEach(list::add);
        list = list.subList(Math.max(0, list.size() - 12), list.size());
        List<ChatService.ChatMessage> messages = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            JsonNode m = list.get(i);
            String role = Validate.oneOf(m == null ? null : m.get("role"), "Rolle", List.of("user", "assistant"));
            String content = Validate.text(m.get("content"), "Nachricht " + (i + 1)).length(1, role.equals("user") ? 2000 : 6000).get();
            messages.add(new ChatService.ChatMessage(role, content));
        }
        while (!messages.isEmpty() && !messages.get(0).role().equals("user")) messages.remove(0);
        if (messages.isEmpty() || !messages.get(messages.size() - 1).role().equals("user")) {
            throw HttpError.badRequest("Die letzte Nachricht muss eine Frage sein.");
        }
        return messages;
    }

    /**
     * Chat als Stream: { type: 'start' } → { type: 'status' | 'delta' }* → { type: 'done', tokens }.
     * Nur mit Freigabe durch einen Admin. Ohne API-Key antwortet der Demo-Chat (ohne KI).
     */
    private JsonNode chat(ApiRequest r) throws Exception {
        User user = UserRepository.findById(r.userId());
        AiAccess.assertAiAccess(user);
        ObjectNode body = r.bodyObject();
        List<ChatService.ChatMessage> messages = parseMessages(body.get("messages"));
        String todayParam = Validate.isoDateOpt(body.get("today"), "Datum");
        String today = todayParam != null ? todayParam : Dates.todayIso();
        String mode = AppConfig.get().ai.configured ? "claude" : "demo";
        if (mode.equals("claude")) AiAccess.reserveTokens(user, 3000);

        try (NdjsonStream stream = NdjsonStream.open(r)) {
            try {
                stream.send(Json.obj("type", "start", "mode", mode, "label", mode.equals("claude") ? ClaudeProvider.modelLabel() : "Demo-Modus (ohne KI)"));
                if (mode.equals("claude")) {
                    ChatService.runClaudeChat(user.id(), today, messages, stream::send,
                            () -> AiAccess.remainingTokens(user),
                            (usage, model) -> AiAccess.recordUsage(user.id(), "chat", usage, model),
                            stream.signal());
                } else {
                    DemoChat.runDemoChat(user.id(), today, messages.get(messages.size() - 1).content(), stream::send, stream.signal());
                }
                stream.send(Json.obj("type", "done", "tokens", AiAccess.tokenBudget(user)));
            } catch (Exception err) {
                if (err instanceof HttpError || stream.signal().aborted()) {
                    stream.fail(err);
                } else {
                    // Fehler der KI-API (Key, Guthaben, Netz) verständlich melden statt „Interner Serverfehler“
                    LOG.warning("[KI] Chat fehlgeschlagen: " + err.getMessage());
                    stream.send(Json.obj("type", "error", "message", ClaudeProvider.describeAiError(err)));
                }
            }
        }
        return null;
    }
}
