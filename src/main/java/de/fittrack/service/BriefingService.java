package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.BriefingRepository;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.ai.PlanProvider;
import de.fittrack.service.ai.StreamSignal;

import java.util.ArrayList;
import java.util.List;

/**
 * Tägliche Kurzmeldung des Coaches (Erweiterung F10): ein Text, der Energielevel, geplantes Training,
 * Ernährung von gestern, Trainingslast und Ziel verbindet.
 *
 * Standard ist regelbasiert (kostet keine Tokens). Auf Wunsch formuliert Claude dieselben Fakten
 * als kurzen Text; der wird pro Tag gespeichert, damit das Dashboard nicht bei jedem Aufruf Tokens kostet.
 */
public final class BriefingService {

    /** Obergrenze für die KI-Formulierung (zwei Sätze + etwas Spielraum). */
    static final long AI_MAX_TOKENS = 600;

    private BriefingService() {
    }

    /** Ein Baustein der Meldung: Symbol, Text und Einstufung (good | info | warning). */
    private static ObjectNode part(String id, String icon, String level, String text) {
        return Json.obj("id", id, "icon", icon, "level", level, "text", text);
    }

    private static String minutes(double m) {
        return Math.round(m) + " min";
    }

    /**
     * Regelbasierte Meldung. energy und load dürfen übergeben werden, wenn der Aufrufer
     * (z. B. das Dashboard) sie schon berechnet hat; sonst werden sie geladen.
     */
    public static ObjectNode rules(long userId, String date, ObjectNode energy, ObjectNode load) {
        if (energy == null) energy = Analytics.computeEnergy(userId, date);
        if (load == null) load = Analytics.trainingLoadTrend(userId, date, 28);
        ArrayNode parts = Json.arr();

        // 1. Energielevel und geplantes Training
        long current = energy.get("current").asLong();
        String energyLabel = energy.get("label").asText();
        JsonNode planCheck = energy.get("planCheck");
        List<JsonNode> planned = new ArrayList<>();
        Json.arrOrEmpty(planCheck, "sessions").forEach(planned::add);
        int dataPoints = energy.path("dataPoints").asInt(3);
        String energyText = dataPoints == 0
                ? "Für ein Energielevel fehlen heute Schlaf, HRV oder Ruhepuls."
                : "Energielevel " + current + " (" + energyLabel + ").";
        if (planned.isEmpty()) {
            String summary = energy.path("recommendation").path("summary").asText("");
            parts.add(part("energy", "zap", current >= 50 ? "good" : "info", energyText + " Heute ist kein Training geplant." + (summary.isEmpty() ? "" : " " + summary)));
        } else {
            double total = 0;
            List<String> titles = new ArrayList<>();
            for (JsonNode s : planned) {
                total += Calculations.number(s.get("durationMin"));
                titles.add(s.get("title").asText());
            }
            String plan = "Geplant: " + String.join(" und ", titles) + " (" + minutes(total) + ")";
            String status = planCheck.path("status").asText();
            if (status.equals("reduce")) {
                parts.add(part("energy", "zap", "warning", energyText + " " + plan + " – das ist heute zu viel. "
                        + energy.path("recommendation").path("summary").asText("")));
            } else {
                parts.add(part("energy", "zap", "good", energyText + " " + plan + ", das passt."));
            }
        }

        // 2. Ernährung gestern (nur wenn etwas eingetragen wurde)
        String yesterday = Dates.addDays(date, -1);
        if (!NutritionRepository.listLogEntries(userId, yesterday).isEmpty()) {
            ObjectNode battery = (ObjectNode) NutritionService.dayOverview(userId, yesterday).get("battery");
            long deviation = battery.get("deviation").asLong();
            if (Math.abs(deviation) <= 150) {
                parts.add(part("nutrition", "utensils", "good", "Gestern hast du dein Kalorienziel fast genau getroffen."));
            } else {
                parts.add(part("nutrition", "utensils", deviation < -500 || deviation > 500 ? "warning" : "info",
                        "Gestern lagst du " + Js.formatDe(Math.abs(deviation), 0) + " kcal " + (deviation < 0 ? "unter" : "über") + " dem Ziel."));
            }
        }

        // 3. Trainingslast, nur wenn auffällig
        String loadLevel = load.path("status").path("level").asText("");
        if (loadLevel.equals("warning") || loadLevel.equals("critical")) {
            parts.add(part("load", "activity", "warning", "Trainingslast: " + load.get("status").get("label").asText() + " (Verhältnis "
                    + Js.formatDe(load.get("ratio").asDouble(), 2) + "). " + load.get("status").get("text").asText()));
        }

        // 4. Nächster Wettkampf
        ObjectNode nextEvent = null;
        for (ObjectNode p : PlanRepository.listPlans(userId)) {
            String event = Json.str(p, "eventDate");
            if (!"active".equals(Json.str(p, "status")) || event == null || event.compareTo(date) < 0) continue;
            if (nextEvent == null || event.compareTo(Json.str(nextEvent, "eventDate")) < 0) nextEvent = p;
        }
        if (nextEvent != null) {
            int days = Dates.diffDays(date, Json.str(nextEvent, "eventDate"));
            String goal = Constants.TRAINING_GOALS.has(Json.str(nextEvent, "goalType"))
                    ? Constants.TRAINING_GOALS.get(Json.str(nextEvent, "goalType")).get("label").asText()
                    : Json.str(nextEvent, "title");
            parts.add(part("goal", "flag", "info", days == 0 ? "Heute ist Wettkampftag: " + goal + ". Viel Erfolg!"
                    : "Noch " + days + (days == 1 ? " Tag" : " Tage") + " bis " + goal + "."));
        }

        StringBuilder text = new StringBuilder();
        for (JsonNode p : parts) text.append(text.length() == 0 ? "" : " ").append(p.get("text").asText());
        return Json.obj("date", date, "source", "rules", "text", text.toString(), "parts", parts);
    }

    /** Für das Dashboard: die von der KI formulierte Fassung des Tages, falls vorhanden, sonst die Regeln. */
    public static ObjectNode forDashboard(long userId, String date, ObjectNode energy, ObjectNode load) {
        ObjectNode rules = rules(userId, date, energy, load);
        ObjectNode saved = BriefingRepository.get(userId, date);
        User user = UserRepository.findById(userId);
        boolean aiAvailable = AiAccess.hasAiAccess(user) && AppConfig.get().ai.configured;
        rules.put("aiAvailable", aiAvailable);
        if (saved != null) {
            rules.put("source", "ai");
            rules.set("text", saved.get("text"));
            rules.set("model", saved.get("model"));
        }
        return rules;
    }

    /** Lässt Claude die Fakten des Tages formulieren und speichert das Ergebnis (einmal pro Tag). */
    public static ObjectNode withAi(long userId, String date) {
        User user = UserRepository.findById(userId);
        AiAccess.assertAiAccess(user);
        if (!AppConfig.get().ai.configured) throw HttpError.badRequest("Auf dem Server ist kein API-Key hinterlegt. Die Kurzmeldung kommt deshalb aus Regeln.");
        ObjectNode existing = BriefingRepository.get(userId, date);
        if (existing != null) return forDashboard(userId, date, null, null);
        AiAccess.reserveTokens(user, AI_MAX_TOKENS + 500);

        ObjectNode rules = rules(userId, date, null, null);
        List<String> facts = new ArrayList<>();
        for (JsonNode p : rules.get("parts")) facts.add(p.get("text").asText());
        if (facts.isEmpty()) facts.add("Noch keine Daten für heute.");
        PlanProvider.Options options = new PlanProvider.Options();
        options.maxTokens = Math.min(AI_MAX_TOKENS, AiAccess.remainingTokens(user));
        options.signal = new StreamSignal();
        String[] model = {null};
        options.onUsage = (usage, m) -> {
            model[0] = m;
            AiAccess.recordUsage(userId, "briefing", usage, m);
        };
        String text;
        try {
            text = ClaudeProvider.briefingText(facts, options);
        } catch (RuntimeException e) {
            throw new HttpError(502, ClaudeProvider.describeAiError(e));
        }
        BriefingRepository.save(userId, date, Json.obj("text", text, "model", model[0], "createdAt", Dates.nowIso()));
        return forDashboard(userId, date, null, null);
    }
}
