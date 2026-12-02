package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.CheckinRepository;
import de.fittrack.repository.CheckinRepository.Answer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tages-Check-in: eigene Fragen (Ja/Nein oder Skala), die der Nutzer täglich beantwortet.
 * Die Antworten wertet {@link InsightService} zusammen mit Schlaf, HRV, Ruhepuls und Energielevel aus.
 *
 * Eine Antwort gehört zu dem Tag, den sie beschreibt („Hast du heute Koffein getrunken?“). Sie lässt sich bis
 * {@link #MAX_DAYS_BACK} Tage rückwirkend eintragen, damit ein vergessener Abend nachgeholt werden kann.
 */
public final class CheckinService {

    public static final String YES_NO = "yes_no";
    public static final String SCALE = "scale";
    static final Set<String> TYPES = Set.of(YES_NO, SCALE);
    public static final int MAX_QUESTIONS = 20;
    public static final int MAX_DAYS_BACK = 14;

    /**
     * Vorlage für eine Frage. Die Satzbausteine machen die Insights lesbar:
     * yes/no = „Wenn du Koffein getrunken hast, …“ / „… als an Tagen ohne Koffein“,
     * Skala = „Wenn du viel Stress hattest (6–10), …“ / „… als an ruhigeren Tagen (1–5)“.
     * higherIsGood: ob ein hoher Skalenwert gut ist (Farbe, wenn die Frage selbst Zielwert ist), null = neutral.
     */
    public record Template(String id, String text, String label, String type, int min, int max, String lowLabel, String highLabel,
                           String whenPhrase, String elsePhrase, Boolean higherIsGood, String yesShort, String noShort) {
    }

    public static final Map<String, Template> TEMPLATES = new LinkedHashMap<>();

    static {
        for (Template t : List.of(
                new Template("caffeine", "Hast du heute Koffein getrunken?", "Koffein", YES_NO, 0, 1, null, null,
                        "Wenn du Koffein getrunken hast", "an Tagen ohne Koffein", null, "mit Koffein", "ohne"),
                new Template("caffeine_late", "Hattest du nach 15 Uhr noch Koffein?", "Koffein am Nachmittag", YES_NO, 0, 1, null, null,
                        "Wenn du nach 15 Uhr noch Koffein hattest", "an Tagen ohne späten Koffein", null, "Koffein ab 15 Uhr", "ohne"),
                new Template("alcohol", "Hast du heute Alkohol getrunken?", "Alkohol", YES_NO, 0, 1, null, null,
                        "Wenn du Alkohol getrunken hast", "an Tagen ohne Alkohol", null, "mit Alkohol", "ohne"),
                new Template("stress", "Wie viel Stress hattest du heute?", "Stress", SCALE, 1, 10, "kaum", "sehr viel",
                        "Wenn du viel Stress hattest", "an ruhigeren Tagen", false, "viel Stress", "wenig"),
                new Template("mood", "Wie war deine Stimmung heute?", "Stimmung", SCALE, 1, 10, "schlecht", "sehr gut",
                        "Wenn deine Stimmung gut war", "an Tagen mit gedrückter Stimmung", true, "gute Stimmung", "gedrückt"),
                new Template("screen", "Warst du in der letzten Stunde vor dem Schlafen am Bildschirm?", "Bildschirm vor dem Schlafen", YES_NO, 0, 1, null, null,
                        "Wenn du vor dem Schlafen am Bildschirm warst", "an Abenden ohne Bildschirm", null, "mit Bildschirm", "ohne"),
                new Template("late_meal", "Hast du nach 21 Uhr noch gegessen?", "Spätes Essen", YES_NO, 0, 1, null, null,
                        "Wenn du nach 21 Uhr noch gegessen hast", "an Tagen mit früherem Abendessen", null, "spät gegessen", "früher"),
                new Template("outdoors", "Warst du heute mindestens 30 Minuten draußen?", "Draußen", YES_NO, 0, 1, null, null,
                        "Wenn du mindestens 30 Minuten draußen warst", "an Tagen drinnen", null, "draußen", "drinnen"),
                new Template("relax", "Hast du heute meditiert oder bewusst entspannt?", "Entspannung", YES_NO, 0, 1, null, null,
                        "Wenn du bewusst entspannt hast", "an Tagen ohne Entspannung", null, "entspannt", "ohne"),
                new Template("soreness", "Wie stark war dein Muskelkater heute?", "Muskelkater", SCALE, 0, 10, "keiner", "stark",
                        "Wenn du starken Muskelkater hattest", "an Tagen mit wenig Muskelkater", false, "Muskelkater", "kaum"))) {
            TEMPLATES.put(t.id(), t);
        }
    }

    private CheckinService() {
    }

    // ------------------------------------------------------------------ Fragen

    static boolean isScale(JsonNode q) {
        return SCALE.equals(Json.str(q, "type"));
    }

    public static Template templateOf(JsonNode q) {
        String id = Json.str(q, "template");
        return id == null ? null : TEMPLATES.get(id);
    }

    /** Fragen für die Oberfläche, ohne interne Felder. */
    static ObjectNode publicQuestion(ObjectNode q) {
        ObjectNode out = Json.obj("id", q.get("id"), "text", q.get("text"), "label", q.get("label"), "type", q.get("type"),
                "active", q.get("active"), "template", q.get("template"));
        if (isScale(q)) {
            out.set("min", q.get("min"));
            out.set("max", q.get("max"));
            out.set("lowLabel", q.get("lowLabel"));
            out.set("highLabel", q.get("highLabel"));
        }
        return out;
    }

    public static ArrayNode templates() {
        ArrayNode out = Json.arr();
        for (Template t : TEMPLATES.values()) {
            ObjectNode o = Json.obj("id", t.id(), "text", t.text(), "label", t.label(), "type", t.type());
            if (SCALE.equals(t.type())) {
                o.put("min", t.min());
                o.put("max", t.max());
                o.put("lowLabel", t.lowLabel());
                o.put("highLabel", t.highLabel());
            }
            out.add(o);
        }
        return out;
    }

    /** Alle Fragen (auch pausierte) und die Vorlagen, die noch nicht benutzt werden. */
    public static ObjectNode questionsOverview(long userId) {
        ArrayNode list = Json.arr();
        Set<String> used = new java.util.HashSet<>();
        for (ObjectNode q : CheckinRepository.questions(userId)) {
            list.add(publicQuestion(q));
            if (q.hasNonNull("template")) used.add(q.get("template").asText());
        }
        ArrayNode templates = Json.arr();
        for (JsonNode t : templates()) if (!used.contains(t.get("id").asText())) templates.add(t);
        return Json.obj("questions", list, "templates", templates, "maxQuestions", MAX_QUESTIONS);
    }

    /** Prüft Eingaben für eine Frage. Mit template gelten dessen Werte als Vorgabe, Text und Kurzname bleiben änderbar. */
    static ObjectNode validateQuestion(JsonNode body, ObjectNode existing) {
        String templateId = existing != null ? Json.str(existing, "template") : Validate.oneOf(body.get("template"), "Vorlage", TEMPLATES.keySet(), true);
        Template t = templateId == null ? null : TEMPLATES.get(templateId);
        JsonNode textIn = body.has("text") ? body.get("text") : existing != null ? existing.get("text") : t != null ? Json.node(t.text()) : null;
        JsonNode labelIn = body.has("label") ? body.get("label") : existing != null ? existing.get("label") : t != null ? Json.node(t.label()) : null;
        String text = Validate.text(textIn, "Frage").length(3, 120).get();
        String label = Validate.text(labelIn, "Kurzname").length(2, 28).get();
        // Der Typ einer bestehenden Frage bleibt, sonst passen alte Antworten nicht mehr
        String type = existing != null ? Json.str(existing, "type") : t != null ? t.type() : Validate.oneOf(body.get("type"), "Art der Frage", TYPES);
        ObjectNode data = Json.obj("text", text, "label", label, "type", type, "template", templateId);
        if (SCALE.equals(type)) {
            int min;
            int max;
            if (existing != null) {
                min = existing.get("min").asInt();
                max = existing.get("max").asInt();
            } else if (t != null) {
                min = t.min();
                max = t.max();
            } else {
                min = Validate.integer(body.has("min") ? body.get("min") : Json.node(1), "Kleinster Wert", 0, 9);
                max = Validate.integer(body.has("max") ? body.get("max") : Json.node(10), "Größter Wert", 2, 10);
                if (max - min < 2) throw HttpError.badRequest("Die Skala braucht mindestens drei Stufen.");
            }
            String low = body.has("lowLabel") ? Validate.textOpt(body.get("lowLabel"), "Beschriftung links", 20)
                    : existing != null ? Json.str(existing, "lowLabel") : t != null ? t.lowLabel() : null;
            String high = body.has("highLabel") ? Validate.textOpt(body.get("highLabel"), "Beschriftung rechts", 20)
                    : existing != null ? Json.str(existing, "highLabel") : t != null ? t.highLabel() : null;
            data.put("min", min);
            data.put("max", max);
            data.put("lowLabel", low);
            data.put("highLabel", high);
        }
        return data;
    }

    public static ObjectNode addQuestion(long userId, JsonNode body) {
        if (CheckinRepository.countQuestions(userId) >= MAX_QUESTIONS) {
            throw HttpError.badRequest("Höchstens " + MAX_QUESTIONS + " Fragen. Lösche eine Frage, die du nicht mehr brauchst.");
        }
        ObjectNode data = validateQuestion(body, null);
        long id = CheckinRepository.addQuestion(userId, data);
        return publicQuestion(CheckinRepository.question(userId, id));
    }

    public static ObjectNode updateQuestion(long userId, long id, JsonNode body) {
        ObjectNode existing = CheckinRepository.question(userId, id);
        if (existing == null) throw HttpError.notFound("Frage nicht gefunden.");
        if (body.has("text") || body.has("label") || body.has("lowLabel") || body.has("highLabel")) {
            CheckinRepository.updateQuestion(userId, id, validateQuestion(body, existing));
        }
        Boolean active = Validate.bool(body.get("active"), "Aktiv", true);
        if (active != null) CheckinRepository.setActive(userId, id, active);
        return publicQuestion(CheckinRepository.question(userId, id));
    }

    public static void deleteQuestion(long userId, long id) {
        if (!CheckinRepository.deleteQuestion(userId, id)) throw HttpError.notFound("Frage nicht gefunden.");
    }

    public static ObjectNode reorder(long userId, JsonNode body) {
        ArrayNode ids = Validate.array(body.get("ids"), "Reihenfolge", MAX_QUESTIONS, false);
        List<Long> list = new ArrayList<>();
        for (JsonNode id : ids) list.add(Validate.id(id, "Frage"));
        CheckinRepository.reorder(userId, list);
        return questionsOverview(userId);
    }

    // ------------------------------------------------------------------ Antworten

    static String validDay(JsonNode value) {
        String today = Dates.todayIso();
        String date = Validate.date(value, "Datum").notAfter(today).get();
        if (Dates.diffDays(date, today) > MAX_DAYS_BACK) {
            throw HttpError.badRequest("Antworten lassen sich höchstens " + MAX_DAYS_BACK + " Tage rückwirkend eintragen.");
        }
        return date;
    }

    /** Fragebogen eines Tages: aktive Fragen mit der Antwort (oder null). Pausierte Fragen nur, wenn sie an dem Tag beantwortet wurden. */
    public static ObjectNode day(long userId, String date) {
        Map<Long, Double> answers = new HashMap<>();
        for (Answer a : CheckinRepository.answers(userId, date, date)) answers.put(a.questionId(), a.value());
        ArrayNode questions = Json.arr();
        int answered = 0;
        for (ObjectNode q : CheckinRepository.questions(userId)) {
            long id = q.get("id").asLong();
            Double value = answers.get(id);
            if (!q.get("active").asBoolean() && value == null) continue;
            ObjectNode out = publicQuestion(q);
            out.put("answer", value);
            questions.add(out);
            if (value != null) answered++;
        }
        String today = Dates.todayIso();
        return Json.obj("date", date, "today", today, "earliest", Dates.addDays(today, -MAX_DAYS_BACK),
                "questions", questions, "answered", answered, "total", questions.size());
    }

    /** Antworten für einen Tag speichern: { date, answers: [{ questionId, value }] }, value null = Antwort entfernen. */
    public static ObjectNode save(long userId, JsonNode body) {
        String date = validDay(body.get("date"));
        ArrayNode answers = Validate.array(body.get("answers"), "Antworten", MAX_QUESTIONS, false);
        Map<Long, ObjectNode> questions = new HashMap<>();
        for (ObjectNode q : CheckinRepository.questions(userId)) questions.put(q.get("id").asLong(), q);
        de.fittrack.db.Database.transaction(() -> {
            for (JsonNode a : answers) {
                long qid = Validate.id(a.get("questionId"), "Frage");
                ObjectNode q = questions.get(qid);
                if (q == null) throw HttpError.notFound("Frage nicht gefunden.");
                JsonNode v = a.get("value");
                if (v == null || v.isNull()) {
                    CheckinRepository.deleteAnswer(userId, qid, date);
                    continue;
                }
                double value;
                if (isScale(q)) {
                    value = Validate.integer(v, q.get("label").asText(), q.get("min").asInt(), q.get("max").asInt());
                } else if (v.isBoolean()) {
                    value = v.booleanValue() ? 1 : 0;
                } else {
                    value = Validate.integer(v, q.get("label").asText(), 0, 1);
                }
                CheckinRepository.saveAnswer(userId, qid, date, value);
            }
        });
        return day(userId, date);
    }

    /** Für den Datenexport (DSGVO Art. 20). */
    public static ObjectNode exportData(long userId) {
        ArrayNode questions = Json.arr();
        Map<Long, String> labels = new HashMap<>();
        for (ObjectNode q : CheckinRepository.questions(userId)) {
            questions.add(publicQuestion(q));
            labels.put(q.get("id").asLong(), q.get("label").asText());
        }
        ArrayNode answers = Json.arr();
        for (Answer a : CheckinRepository.answers(userId, "0000-01-01", "9999-12-31")) {
            answers.add(Json.obj("questionId", a.questionId(), "question", labels.get(a.questionId()), "date", a.date(), "value", a.value()));
        }
        return Json.obj("questions", questions, "answers", answers);
    }
}
