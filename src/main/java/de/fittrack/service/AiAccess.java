package de.fittrack.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.repository.AiUsageRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.ai.PlanProvider.TokenUsage;

import java.time.Duration;
import java.time.Instant;

/**
 * Zugriff auf die KI: Freigabe durch einen Admin, Tageslimit und Tokenbudget (Port von server/services/aiAccess.js).
 *
 * - Ohne Freigabe gibt es keine KI: Pläne erstellt dann der Vorlagen-Generator (ohne KI),
 *   der KI-Coach (Chat) ist gesperrt.
 * - Tokenbudget pro Nutzer und Monat (Standard aus der Konfiguration, vom Admin pro Nutzer änderbar)
 *   plus ein Gesamtbudget aller Nutzer, damit das API-Guthaben geschützt ist.
 */
public final class AiAccess {

    private AiAccess() {
    }

    /** Erster Tag des aktuellen Monats (UTC) – ab hier wird das Monatsbudget gezählt. */
    public static String monthStart() {
        return Dates.monthStartIso();
    }

    public static boolean hasAiAccess(User user) {
        return user.isAdmin() || "approved".equals(user.aiStatus());
    }

    public static long effectiveTokenLimit(User user) {
        return user.tokenLimit() != null ? user.tokenLimit() : AppConfig.get().ai.monthlyTokenLimit;
    }

    /** { used, limit, remaining, globalUsed, globalLimit, resetsOn } */
    public static ObjectNode tokenBudget(User user) {
        String since = monthStart();
        long limit = effectiveTokenLimit(user);
        long used = AiUsageRepository.tokensUsedSince(user.id(), since);
        long globalUsed = AiUsageRepository.totalTokensSince(since);
        long globalLimit = AppConfig.get().ai.globalMonthlyTokenLimit;
        return Json.obj(
                "used", used,
                "limit", limit,
                "remaining", Math.max(0, Math.min(limit - used, globalLimit - globalUsed)),
                "globalUsed", globalUsed,
                "globalLimit", globalLimit,
                "resetsOn", Dates.nextMonthStart());
    }

    public static long remainingTokens(User user) {
        return tokenBudget(user).get("remaining").asLong();
    }

    /** Status für die Oberfläche: Freigabe, Modus und Tokenverbrauch. */
    public static ObjectNode aiStatusFor(long userId) {
        User user = UserRepository.findById(userId);
        if (user == null) throw HttpError.notFound("Nutzer nicht gefunden.");
        boolean access = hasAiAccess(user);
        AppConfig.Ai ai = AppConfig.get().ai;
        String mode = "locked";
        if (access) mode = ai.configured ? "claude" : "demo";
        return Json.obj(
                "status", user.isAdmin() ? "approved" : user.aiStatus(),
                "isAdmin", user.isAdmin(),
                "canUseAi", access,
                "mode", mode,
                "model", mode.equals("claude") ? ai.model : null,
                "effort", mode.equals("claude") ? ai.effort : null,
                "tokens", tokenBudget(user));
    }

    public static void assertAiAccess(User user) {
        if (hasAiAccess(user)) return;
        if ("rejected".equals(user.aiStatus()) || "revoked".equals(user.aiStatus())) {
            throw HttpError.forbidden("Dein KI-Zugang wurde von einem Admin nicht freigegeben.");
        }
        throw HttpError.forbidden("Dein KI-Zugang wartet noch auf die Freigabe durch einen Admin.");
    }

    /** Höchstens AI_DAILY_LIMIT Plan-Generierungen in 24 Stunden (mit und ohne KI). */
    public static void checkDailyLimit(long userId) {
        String since = Dates.iso(Instant.now().minus(Duration.ofDays(1)));
        int limit = AppConfig.get().aiDailyLimit;
        if (AiUsageRepository.countAiUsageSince(userId, since) >= limit) {
            throw HttpError.tooManyRequests("Tageslimit erreicht: höchstens " + limit + " Plan-Generierungen in 24 Stunden.");
        }
    }

    /**
     * Prüft vor einem KI-Aufruf, ob genug Tokens übrig sind, und liefert das verbleibende Budget.
     * Der Aufrufer begrenzt damit max_tokens, sodass das Limit nicht überschritten werden kann.
     */
    public static ObjectNode reserveTokens(User user, long minimum) {
        ObjectNode budget = tokenBudget(user);
        if (budget.get("remaining").asLong() < minimum) {
            String reason = budget.get("globalUsed").asLong() >= budget.get("globalLimit").asLong()
                    ? "Das gemeinsame KI-Budget aller Nutzer ist für diesen Monat aufgebraucht."
                    : "Dein Tokenlimit für diesen Monat ist aufgebraucht.";
            String[] parts = budget.get("resetsOn").asText().split("-");
            throw HttpError.tooManyRequests(reason + " Es wird am " + parts[2] + "." + parts[1] + "." + parts[0] + " zurückgesetzt.");
        }
        return budget;
    }

    /** Verbrauch einer API-Antwort verbuchen (Cache-Tokens zählen mit, vorsichtige Rechnung). usage = null: ohne KI. */
    public static void recordUsage(long userId, String kind, TokenUsage usage, String model) {
        long input = usage == null ? 0 : usage.inputTokens() + usage.cacheCreationInputTokens() + usage.cacheReadInputTokens();
        long output = usage == null ? 0 : usage.outputTokens();
        AiUsageRepository.recordAiUsage(userId, kind, model, input, output);
    }
}
