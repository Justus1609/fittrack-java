package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.PlanRepository;

import java.util.List;

/**
 * Vorschläge des KI-Coaches (Erweiterung F11): „Langen Lauf auf Sonntag verschieben?“
 *
 * Die KI schreibt nie selbst in die Datenbank. Sie ruft das Werkzeug propose_action auf; der Server prüft
 * den Vorschlag wie eine Eingabe aus dem Browser und schickt ihn als Bestätigungskarte an die Oberfläche.
 * Erst der Klick des Nutzers ruft die normale API auf – mit derselben Prüfung wie jede andere Änderung.
 */
public final class CoachActions {

    public static final String TOOL_NAME = "propose_action";
    public static final List<String> ACTIONS = List.of("move_session", "skip_session", "complete_session", "log_metric");
    /** Höchstens so viele Vorschläge pro Antwort. */
    public static final int MAX_PER_ANSWER = 3;

    private CoachActions() {
    }

    /** Werkzeug-Definition im Format der übrigen Coach-Tools. */
    public static ObjectNode toolDefinition() {
        return Json.obj(
                "name", TOOL_NAME,
                "description", "Schlägt dem Nutzer eine Änderung vor, die er selbst per Klick bestätigt: eine geplante Einheit verschieben "
                        + "(move_session mit sessionId und neuem date), auslassen (skip_session), als erledigt markieren (complete_session, nur heute "
                        + "oder früher) oder einen Messwert eintragen (log_metric mit metric, value und optional date). Die IDs der Einheiten "
                        + "liefert get_training_sessions. Es wird nichts sofort geändert.",
                "input_schema", Json.obj(
                        "type", "object",
                        "properties", Json.obj(
                                "action", Json.obj("type", "string", "enum", Json.arr(ACTIONS)),
                                "sessionId", Json.obj("type", "integer", "description", "ID der Einheit (bei move/skip/complete)"),
                                "date", Json.obj("type", "string", "format", "date", "description", "Neues Datum (move_session) bzw. Tag des Messwerts"),
                                "metric", Json.obj("type", "string", "enum", Json.arr(Constants.keys(Constants.METRIC_TYPES))),
                                "value", Json.obj("type", "number", "description", "Messwert (log_metric)"),
                                "reason", Json.obj("type", "string", "description", "Kurze Begründung in einem Satz, auf Deutsch")),
                        "required", Json.arrOf("action", "reason"),
                        "additionalProperties", false));
    }

    private static String day(String iso) {
        return Constants.weekdayLong(Dates.weekdayIndex(iso)).substring(0, 2) + ", " + iso.substring(8, 10) + "." + iso.substring(5, 7) + ".";
    }

    private static ObjectNode request(String method, String path, ObjectNode body) {
        return Json.obj("method", method, "path", path, "body", body);
    }

    private static ObjectNode plannedSession(long userId, JsonNode input) {
        long id = Validate.id(input.get("sessionId"), "Einheit");
        ObjectNode session = PlanRepository.getSession(userId, id);
        if (session == null) throw HttpError.notFound("Diese Einheit gibt es nicht.");
        if (!"planned".equals(Json.str(session, "status"))) throw HttpError.badRequest("Die Einheit ist nicht mehr offen.");
        return session;
    }

    /**
     * Prüft einen Vorschlag der KI und baut daraus die Karte für die Oberfläche:
     * { id, action, title, reason, confirmLabel, request: { method, path, body } }.
     */
    public static ObjectNode validate(long userId, JsonNode input, String today) {
        String action = Validate.oneOf(input.get("action"), "Aktion", ACTIONS);
        String reason = Validate.text(input.get("reason"), "Begründung").length(1, 300).optional().get();
        ObjectNode card = Json.obj("id", Crypto.randomToken(8), "action", action, "reason", reason);
        switch (action) {
            case "move_session" -> {
                ObjectNode s = plannedSession(userId, input);
                String date = Validate.date(input.get("date"), "Neues Datum").notBefore(today).notAfter(Dates.addDays(today, 120)).get();
                if (date.equals(Json.str(s, "date"))) throw HttpError.badRequest("Die Einheit liegt schon an diesem Tag.");
                card.put("title", "„" + Json.str(s, "title") + "“ von " + day(Json.str(s, "date")) + " auf " + day(date) + " verschieben");
                card.put("confirmLabel", "Verschieben");
                card.set("request", request("PATCH", "/training/sessions/" + s.get("id").asLong(), Json.obj("date", date)));
            }
            case "skip_session" -> {
                ObjectNode s = plannedSession(userId, input);
                card.put("title", "„" + Json.str(s, "title") + "“ am " + day(Json.str(s, "date")) + " auslassen");
                card.put("confirmLabel", "Auslassen");
                card.set("request", request("PATCH", "/training/sessions/" + s.get("id").asLong(), Json.obj("status", "skipped")));
            }
            case "complete_session" -> {
                ObjectNode s = plannedSession(userId, input);
                if (Json.str(s, "date").compareTo(today) > 0) throw HttpError.badRequest("Einheiten in der Zukunft lassen sich nicht abhaken.");
                card.put("title", "„" + Json.str(s, "title") + "“ am " + day(Json.str(s, "date")) + " als erledigt markieren");
                card.put("confirmLabel", "Abhaken");
                card.set("request", request("PATCH", "/training/sessions/" + s.get("id").asLong(), Json.obj("status", "done")));
            }
            default -> {
                String metric = Validate.oneOf(input.get("metric"), "Messgröße", Constants.METRIC_TYPES);
                JsonNode def = Constants.METRIC_TYPES.get(metric);
                double value = Validate.number(input.get("value"), def.get("label").asText(), def.get("min").asDouble(), def.get("max").asDouble());
                double rounded = def.get("decimals").asInt() == 0 ? Math.round(value) : Js.round1(value);
                String date = Validate.date(input.get("date"), "Datum").optional().notAfter(today).notBefore(Dates.addDays(today, -30)).get();
                if (date == null) date = today;
                String unit = def.get("unit").asText();
                card.put("title", def.get("label").asText() + " " + Js.formatDe(rounded, def.get("decimals").asInt()) + (unit.isEmpty() ? "" : " " + unit)
                        + " für " + (date.equals(today) ? "heute" : day(date)) + " eintragen");
                card.put("confirmLabel", "Eintragen");
                card.set("request", request("POST", "/metrics", Json.obj("type", metric, "value", rounded, "date", date)));
            }
        }
        return card;
    }
}
