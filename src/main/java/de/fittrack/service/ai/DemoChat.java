package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Demo-Chat ohne KI (wenn kein API-Key hinterlegt ist) – Port von demoChat.js.
 *
 * Erkennt Stichwörter, ruft dieselben lesenden Tools wie der echte KI-Coach auf und
 * antwortet mit Textbausteinen. So lässt sich der Coach ohne API-Guthaben vorführen.
 */
public final class DemoChat {

    private DemoChat() {
    }

    private static String num(JsonNode v, int d) {
        return v == null || v.isNull() || v.isMissingNode() ? "–" : Js.formatDe(v.asDouble(), d);
    }

    private static String num(JsonNode v) {
        return num(v, 0);
    }

    private static String day(JsonNode iso) {
        if (iso == null || iso.isNull() || iso.asText().isEmpty()) return "–";
        String s = iso.asText();
        return s.substring(8, 10) + "." + s.substring(5, 7) + ".";
    }

    /** Mit Vorzeichen und echtem Minuszeichen wie im Rest der App. */
    private static String signed(JsonNode v, int d) {
        double x = v == null || v.isNull() ? 0 : v.asDouble();
        if (x > 0) return "+" + Js.formatDe(x, d);
        return x < 0 ? "−" + Js.formatDe(-x, d) : num(v, d);
    }

    private static String normalize(String text) {
        return Js.stripAccents(text.toLowerCase(Locale.ROOT));
    }

    private record Topic(String key, List<String> words) {
    }

    // Reihenfolge ist wichtig: spezifische Themen zuerst (z. B. „KCAL Battery“ → Ernährung)
    private static final List<Topic> TOPICS = List.of(
            new Topic("nutrition", List.of("kalorie", "kcal", "gegessen", "essen", "ernahr", "eiweiss", "protein", "makro")),
            new Topic("energy", List.of("energie", "body battery", "erhol", "mude", "heute trainieren", "wie viel kann", "belastung", "trainingslast")),
            new Topic("fitness_age", List.of("fitnessalter", "korperalter", "vo2", "wie fit", "alter")),
            new Topic("weight", List.of("gewicht", "abnehm", "zunehm", "bmi", "kilo", "wiege")),
            new Topic("sleep", List.of("schlaf", "geschlafen")),
            new Topic("heart", List.of("ruhepuls", "puls", "hrv", "herz")),
            new Topic("steps", List.of("schritt")),
            new Topic("training", List.of("plan", "training", "einheit", "lauf", "marathon", "triathlon", "woche", "wettkampf")));

    static String detectTopic(String question) {
        String q = normalize(question);
        for (Topic t : TOPICS) for (String w : t.words()) if (q.contains(w)) return t.key();
        return null;
    }

    private static String metricAnswer(JsonNode m, String label, String unit, int decimals) {
        if (m.get("count").asInt() == 0) {
            return "Für " + label + " liegen in den letzten " + m.get("days").asText() + " Tagen keine Werte vor. "
                    + "Du kannst sie unter **Körperdaten** eintragen oder aus Apple Health importieren.";
        }
        return "Dein letzter Wert für " + label + ": **" + num(m.get("latest").get("value"), decimals) + " " + unit + "** (" + day(m.get("latest").get("date")) + "). "
                + "Im Schnitt der letzten " + m.get("days").asText() + " Tage: " + num(m.get("average"), decimals) + " " + unit
                + ", Spanne " + num(m.get("min"), decimals) + "–" + num(m.get("max"), decimals) + " " + unit + ". "
                + "Veränderung seit " + day(m.get("first").get("date")) + ": " + signed(m.get("change"), decimals) + " " + unit + ".";
    }

    /** Erstellt die Antwort für ein Thema; jedes Tool wird über onStatus angekündigt. */
    private static String answerFor(String topic, long userId, String today, Consumer<String> onStatus) {
        interface ToolCall {
            JsonNode run(String name, ObjectNode input);
        }
        ToolCall tool = (name, input) -> {
            onStatus.accept(ChatTools.TOOL_STATUS.get(name));
            return ChatTools.executeChatTool(userId, name, input, today);
        };
        if (topic == null) topic = "";
        switch (topic) {
            case "energy": {
                JsonNode e = tool.run("get_energy_level", Json.obj());
                return "Dein Energielevel liegt heute bei **" + e.get("energy").asText() + " von 100** (" + e.get("label").asText() + "). "
                        + e.get("recommendation").get("summary").asText() + "\n\n" + e.get("plannedToday").get("check").asText();
            }
            case "fitness_age": {
                JsonNode f = tool.run("get_fitness_age", Json.obj());
                if (!f.get("available").asBoolean()) return f.get("hint").asText();
                return "Dein Fitnessalter liegt bei **" + f.get("fitnessAge").asText() + " Jahren** – tatsächlich bist du " + f.get("actualAge").asText() + ". "
                        + "Grundlage ist eine VO2max von " + num(f.get("vo2max"), 1) + " ml/kg/min (" + f.get("source").asText() + ", " + day(f.get("measuredOn"))
                        + "), Einstufung: " + f.get("category").asText() + ".";
            }
            case "weight":
                return metricAnswer(tool.run("get_body_metrics", Json.obj("metric", "weight", "days", 30)), "Gewicht", "kg", 1);
            case "sleep":
                return metricAnswer(tool.run("get_body_metrics", Json.obj("metric", "sleep_hours", "days", 14)), "Schlaf", "h", 1);
            case "heart": {
                JsonNode rhr = tool.run("get_body_metrics", Json.obj("metric", "resting_hr", "days", 30));
                JsonNode hrv = tool.run("get_body_metrics", Json.obj("metric", "hrv", "days", 30));
                return metricAnswer(rhr, "Ruhepuls", "bpm", 0) + "\n\n" + metricAnswer(hrv, "HRV", "ms", 0);
            }
            case "steps":
                return metricAnswer(tool.run("get_body_metrics", Json.obj("metric", "steps", "days", 14)), "Schritte", "", 0);
            case "nutrition": {
                JsonNode d = tool.run("get_nutrition_day", Json.obj());
                JsonNode w = tool.run("get_nutrition_week", Json.obj());
                double remaining = d.get("kcalBattery").get("remainingKcal").asDouble();
                return "Heute hast du **" + num(d.get("eaten").get("kcal")) + " von " + num(d.get("target").get("kcal")) + " kcal** gegessen, "
                        + (remaining >= 0 ? "noch " + Js.formatDe(remaining, 0) + " kcal offen" : Js.formatDe(-remaining, 0) + " kcal über dem Ziel") + ". "
                        + "Eiweiß: " + num(d.get("eaten").get("proteinG")) + " von " + num(d.get("target").get("proteinG")) + " g.\n\n"
                        + "Diese Woche (" + w.get("summary").get("loggedDays").asText() + " Tage erfasst) liegt deine Bilanz bei "
                        + signed(w.get("summary").get("balanceKcal"), 0) + " kcal.";
            }
            case "training": {
                List<JsonNode> plans = new ArrayList<>();
                for (JsonNode p : tool.run("get_training_plans", Json.obj())) if ("aktiv".equals(Json.str(p, "status"))) plans.add(p);
                List<JsonNode> sessions = new ArrayList<>();
                for (JsonNode s : tool.run("get_training_sessions", Json.obj("from", today, "to", Dates.addDays(today, 6)))) {
                    if ("geplant".equals(Json.str(s, "status"))) sessions.add(s);
                }
                if (plans.isEmpty()) return "Du hast noch keinen aktiven Trainingsplan. Unter **Training → Plan generieren** kannst du einen erstellen.";
                List<String> planLines = new ArrayList<>();
                for (JsonNode p : plans) {
                    String event = Json.truthy(p.get("eventDate")) ? ", Wettkampf am " + day(p.get("eventDate")) : "";
                    planLines.add("- " + Js.text(p.get("title")) + ": " + Js.text(p.get("sessionsDone")) + " von "
                            + Js.text(p.get("sessionsTotal")) + " Einheiten erledigt" + event);
                }
                List<String> next = new ArrayList<>();
                for (JsonNode s : sessions.subList(0, Math.min(3, sessions.size()))) {
                    next.add("- " + day(s.get("date")) + ": " + Js.text(s.get("title")) + " (" + Js.text(s.get("durationMin")) + " min, "
                            + Js.text(s.get("intensity")) + ")");
                }
                return "Deine aktiven Pläne:\n" + String.join("\n", planLines) + (next.isEmpty() ? "" : "\n\nAls Nächstes:\n" + String.join("\n", next));
            }
            default:
                return "Im Demo-Modus verstehe ich nur einfache Fragen zu deinen FitTrack-Daten: Energielevel, Fitnessalter, Gewicht, Schlaf, Ruhepuls/HRV, Schritte, Ernährung und Training. "
                        + "Frag zum Beispiel: „Wie viel kann ich heute trainieren?“ Für freie Fragen braucht FitTrack einen API-Key.";
        }
    }

    private static final Pattern CHUNK = Pattern.compile(
            "[^\\s\\u000B\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+[\\s\\u000B\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]*");

    private static final Pattern WEIGHT = Pattern.compile("(\\d{2,3}(?:[.,]\\d)?)\\s*(?:kg|kilo)");

    /**
     * Vorschläge im Demo-Modus (F11): „Kann ich den langen Lauf verschieben?“, „Ich bin krank, Training ausfallen lassen“,
     * „Ich wiege heute 81,5 kg“. Liefert den Antworttext oder null, wenn die Frage keine Änderung meint.
     */
    static String proposalAnswer(long userId, String today, String question, Consumer<ObjectNode> onEvent) {
        String q = normalize(question);
        boolean move = q.contains("verschieb") || q.contains("tauschen") || q.contains("spater");
        boolean skip = q.contains("auslass") || q.contains("ausfall") || q.contains("absag") || q.contains("krank") || q.contains("streich");
        Matcher weight = WEIGHT.matcher(q);
        if (weight.find() && (q.contains("wiege") || q.contains("gewicht") || q.contains("eintrag"))) {
            ObjectNode card = CoachActions.validate(userId, Json.obj("action", "log_metric", "metric", "weight",
                    "value", Js.toNumber(weight.group(1).replace(',', '.')), "reason", "Gewicht aus deiner Nachricht"), today);
            onEvent.accept(Json.obj("type", "proposal", "proposal", card));
            return "Soll ich das eintragen? Bestätige den Vorschlag unten, dann landet der Wert unter **Körperdaten**.";
        }
        if (!move && !skip) return null;
        ObjectNode next = null;
        for (ObjectNode s : de.fittrack.repository.PlanRepository.sessionsInRange(userId, today, Dates.addDays(today, 7))) {
            if (!"planned".equals(Json.str(s, "status"))) continue;
            // „langer Lauf“ o. Ä. in der Frage: passende Einheit bevorzugen
            if (next == null) next = s;
            if (q.contains("lang") && Json.truthy(s.get("key")) && !Json.truthy(next.get("key"))) next = s;
        }
        if (next == null) return "In den nächsten sieben Tagen ist keine offene Einheit geplant – da gibt es nichts zu verschieben.";
        String card;
        if (skip) {
            ObjectNode c = CoachActions.validate(userId, Json.obj("action", "skip_session", "sessionId", next.get("id"),
                    "reason", "Erholung geht vor, wenn du dich nicht fit fühlst."), today);
            onEvent.accept(Json.obj("type", "proposal", "proposal", c));
            card = c.get("title").asText();
            return "Wenn du dich nicht fit fühlst, ist Pausieren richtig. Mein Vorschlag: " + card + ". Fehlen mehrere Tage, kannst du den Plan unter **Training** an den aktuellen Stand anpassen lassen.";
        }
        String target = Dates.addDays(Json.str(next, "date"), 1);
        if (target.compareTo(today) < 0) target = today;
        ObjectNode c = CoachActions.validate(userId, Json.obj("action", "move_session", "sessionId", next.get("id"), "date", target,
                "reason", "Ein Tag später, damit du erholt in die Einheit gehst."), today);
        onEvent.accept(Json.obj("type", "proposal", "proposal", c));
        return "Klar. Mein Vorschlag: " + c.get("title").asText() + ". Achte darauf, dass danach nicht zwei harte Tage aufeinander folgen.";
    }

    public static void runDemoChat(long userId, String today, String question, Consumer<ObjectNode> onEvent, StreamSignal signal) {
        String proposal;
        try {
            proposal = proposalAnswer(userId, today, question, onEvent);
        } catch (RuntimeException e) {
            proposal = "Den Vorschlag konnte ich nicht vorbereiten: " + e.getMessage();
        }
        String text = proposal != null ? proposal
                : answerFor(detectTopic(question), userId, today, status -> onEvent.accept(Json.obj("type", "status", "text", status)));
        int delayMs = AppConfig.get().mockAiDelayMs > 0 ? 18 : 0;
        // Wortweise ausgeben, damit sich der Demo-Chat wie die echte KI anfühlt
        Matcher m = CHUNK.matcher(text);
        while (m.find()) {
            signal.throwIfAborted();
            onEvent.accept(Json.obj("type", "delta", "text", m.group()));
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new StreamSignal.AbortedException();
                }
            }
        }
    }
}
