package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.lib.Json;
import de.fittrack.repository.User;
import de.fittrack.service.AiAccess;

/**
 * Auswahl des Plan-Generators pro Nutzer (Port von server/services/ai/index.js).
 *
 * - Claude (KI): nur mit Freigabe durch einen Admin UND konfiguriertem API-Key.
 * - Vorlagen-Generator: für alle anderen und als Ersatz bei Fehlern.
 */
public final class AiProviders {

    private AiProviders() {
    }

    public static PlanProvider providerFor(User user) {
        return AiAccess.hasAiAccess(user) && AppConfig.get().ai.configured ? ClaudeProvider.INSTANCE : TemplateProvider.INSTANCE;
    }

    /** Info für die Oberfläche: welcher Generator für diesen Nutzer arbeitet. */
    public static ObjectNode aiInfo(User user) {
        PlanProvider provider = providerFor(user);
        return Json.obj("provider", provider.id(), "label", provider.label(), "isAi", provider.id().equals("claude"));
    }
}
