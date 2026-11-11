package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.config.ModelPrices;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.AiUsageRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.AiAccess;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.food.FoodService;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;
import java.util.List;
import java.util.Map;

/**
 * Admin-Bereich: KI-Freigaben und Tokenlimits verwalten (Port von server/routes/admin.js).
 * Admins sehen bewusst KEINE Gesundheitsdaten – nur Kontodaten und KI-Verbrauch.
 * Die Admin-Rolle prüft der AdminFilter bei jeder Anfrage.
 */
@WebServlet(name = "AdminServlet", urlPatterns = "/api/admin/*")
public class AdminServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/admin/overview", this::overview);
        patch("/admin/users/:id", this::updateUser);
    }

    private static double costEstimate(List<ObjectNode> rows) {
        double sum = 0;
        for (ObjectNode r : rows) {
            ModelPrices.Price price = ModelPrices.PRICES.get(Json.str(r, "model"));
            if (price != null) sum = sum + (r.get("input").asDouble() * price.input() + r.get("output").asDouble() * price.output()) / 1_000_000;
        }
        return sum;
    }

    private JsonNode overview(ApiRequest r) {
        String since = AiAccess.monthStart();
        Map<Long, AiUsageRepository.Usage> usage = AiUsageRepository.usageByUserSince(since);
        List<ObjectNode> byModel = AiUsageRepository.usageByModelSince(since);
        ArrayNode users = Json.arr();
        long pending = 0;
        long approved = 0;
        for (User u : UserRepository.listUsers()) {
            AiUsageRepository.Usage used = usage.getOrDefault(u.id(), new AiUsageRepository.Usage(0, 0));
            String status = u.isAdmin() ? "approved" : u.aiStatus();
            ObjectNode row = Json.obj("id", u.id());
            if (u.profile().has("name")) row.set("name", u.profile().get("name"));
            row.put("email", u.email());
            row.put("role", u.role());
            row.put("aiStatus", status);
            row.put("aiStatusAt", u.aiStatusAt());
            row.put("createdAt", u.createdAt());
            row.set("tokenLimit", Json.node(u.tokenLimit()));
            row.put("effectiveLimit", AiAccess.effectiveTokenLimit(u));
            row.put("tokensMonth", used.tokens());
            row.put("requestsMonth", used.requests());
            users.add(row);
            if (status.equals("pending")) pending++;
            if (status.equals("approved")) approved++;
        }
        AppConfig config = AppConfig.get();
        return Json.obj(
                "month", since.substring(0, 7),
                "ai", Json.obj(
                        "configured", config.ai.configured,
                        "model", config.ai.model,
                        "modelLabel", ClaudeProvider.modelLabel(),
                        "effort", config.ai.effort,
                        "defaultMonthlyLimit", config.ai.monthlyTokenLimit,
                        "dailyPlanLimit", config.aiDailyLimit),
                "food", FoodService.foodSources(),
                "totals", Json.obj(
                        "users", users.size(),
                        "pending", pending,
                        "approved", approved,
                        "tokensMonth", AiUsageRepository.totalTokensSince(since),
                        "globalLimit", config.ai.globalMonthlyTokenLimit,
                        "costUsd", Math.round(costEstimate(byModel) * 100) / 100.0),
                "byModel", Json.arr(byModel),
                "users", users);
    }

    private JsonNode updateUser(ApiRequest r) {
        long id = r.idParam("id");
        User user = UserRepository.findById(id);
        if (user == null) throw HttpError.notFound("Nutzer nicht gefunden.");
        ObjectNode body = r.bodyObject();
        boolean changed = false;

        if (body.has("aiStatus")) {
            if (user.isAdmin()) throw HttpError.badRequest("Admins haben immer KI-Zugriff.");
            UserRepository.setAiStatus(id, Validate.oneOf(body.get("aiStatus"), "KI-Status", UserRepository.AI_STATUSES));
            changed = true;
        }
        if (body.has("tokenLimit")) {
            JsonNode value = body.get("tokenLimit");
            Long limit = value.isNull() ? null : (long) Validate.integer(value, "Tokenlimit", 0, 50_000_000);
            UserRepository.setTokenLimit(id, limit);
            changed = true;
        }
        if (!changed) throw HttpError.badRequest("Keine Änderung angegeben.");
        return Json.obj("ok", true);
    }
}
