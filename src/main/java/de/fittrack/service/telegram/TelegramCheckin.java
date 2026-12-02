package de.fittrack.service.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.service.CheckinService;
import de.fittrack.service.InsightService;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Tages-Check-in in Telegram: eine Nachricht, die Frage für Frage weiterblättert. Antworten gibt es per Knopf
 * (Inline-Tastatur): Ja/Nein oder die Zahlen der Skala, dazu „Überspringen“ und „Zurück“.
 *
 * Der Stand steckt vollständig in den Knöpfen (callback_data „ci:JJJJMMTT:Frage:Aktion“, höchstens 64 Byte), FitTrack
 * merkt sich nichts außer den Antworten. Was in der App schon beantwortet ist, fragt der Bot nicht noch einmal.
 *
 * Nach Mitternacht (bis {@link #DAY_ENDS_AT_HOUR} Uhr) gehört der Check-in noch zum Vortag – wer um 0:30 antwortet,
 * beschreibt den Tag, der gerade zu Ende ging.
 */
public final class TelegramCheckin {

    private static final Logger LOG = Logger.getLogger(TelegramCheckin.class.getName());
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN);
    private static final DateTimeFormatter COMPACT = DateTimeFormatter.BASIC_ISO_DATE;
    static final int DAY_ENDS_AT_HOUR = 4;
    static final String PREFIX = "ci:";

    private TelegramCheckin() {
    }

    /** Zu welchem Tag ein Check-in um diese Uhrzeit gehört. */
    public static String checkinDate(LocalDateTime now) {
        LocalDate d = now.toLocalDate();
        return (now.getHour() < DAY_ENDS_AT_HOUR ? d.minusDays(1) : d).toString();
    }

    /** Nachricht und Knöpfe. */
    record View(String html, ObjectNode markup) {
    }

    // ------------------------------------------------------------------ Darstellung

    /** „Montag, 16. November“, für den Vortag „Gestern, Sonntag, 15. November“. */
    private static String dayTitle(String date) {
        String label = LocalDate.parse(date).format(DAY);
        return Dates.diffDays(date, Dates.todayIso()) == 1 ? "Gestern, " + label : label;
    }

    private static ObjectNode button(String text, String data) {
        return Json.obj("text", text, "callback_data", data);
    }

    private static String data(String date, long qid, String action) {
        return PREFIX + LocalDate.parse(date).format(COMPACT) + ":" + qid + ":" + action;
    }

    /** Knopfreihen für eine Skala: bis 5 Werte eine Reihe, sonst zwei möglichst gleich lange. */
    static List<List<Integer>> scaleRows(int min, int max) {
        List<Integer> all = new ArrayList<>();
        for (int v = min; v <= max; v++) all.add(v);
        if (all.size() <= 5) return List.of(all);
        int first = (all.size() + 1) / 2;
        return List.of(all.subList(0, first), all.subList(first, all.size()));
    }

    /** Eine Frage mit ihren Knöpfen; intro steht darüber (Erinnerung), sonst nur der Kopf. */
    static View question(String date, JsonNode day, int index, String intro) {
        ArrayNode questions = (ArrayNode) day.get("questions");
        JsonNode q = questions.get(index);
        long qid = q.get("id").asLong();
        boolean scale = "scale".equals(Json.str(q, "type"));
        JsonNode answerNode = q.get("answer");
        Integer answer = answerNode == null || answerNode.isNull() ? null : answerNode.asInt();

        StringBuilder html = new StringBuilder();
        if (intro != null) html.append(intro).append("\n\n");
        html.append("📝 <b>Check-in</b> · ").append(dayTitle(date)).append('\n')
                .append("<i>Frage ").append(index + 1).append(" von ").append(questions.size()).append("</i>\n\n")
                .append("<b>").append(TelegramMessages.esc(q.get("text").asText())).append("</b>");
        if (scale) {
            String low = Json.str(q, "lowLabel");
            String high = Json.str(q, "highLabel");
            if (low != null || high != null) {
                html.append('\n').append(q.get("min").asInt()).append(" = ").append(TelegramMessages.esc(low == null ? "niedrig" : low))
                        .append(" · ").append(q.get("max").asInt()).append(" = ").append(TelegramMessages.esc(high == null ? "hoch" : high));
            }
        }
        if (answer != null) html.append("\n\nDeine Antwort: <b>").append(scale ? String.valueOf(answer) : answer == 1 ? "Ja" : "Nein").append("</b>");

        ArrayNode rows = Json.arr();
        if (scale) {
            for (List<Integer> row : scaleRows(q.get("min").asInt(), q.get("max").asInt())) {
                ArrayNode r = Json.arr();
                for (int v : row) r.add(button((answer != null && answer == v ? "✓ " : "") + v, data(date, qid, String.valueOf(v))));
                rows.add(r);
            }
        } else {
            rows.add(Json.arrOf(
                    button((answer != null && answer == 1 ? "✓ " : "") + "Ja", data(date, qid, "1")),
                    button((answer != null && answer == 0 ? "✓ " : "") + "Nein", data(date, qid, "0"))));
        }
        ArrayNode nav = Json.arr();
        if (index > 0) nav.add(button("‹ Zurück", data(date, qid, "b")));
        nav.add(button(answer != null ? "Weiter ›" : "Überspringen", data(date, qid, "s")));
        rows.add(nav);
        return new View(html.toString(), Json.obj("inline_keyboard", rows));
    }

    /** Abschluss: wie viel beantwortet ist, dazu ein Muster aus den Insights (jeden Tag ein anderes). */
    static View summary(long userId, String date, JsonNode day) {
        int answered = day.get("answered").asInt();
        int total = day.get("total").asInt();
        StringBuilder html = new StringBuilder();
        boolean done = answered == total;
        html.append(done ? "✅ <b>Check-in erledigt</b> · " : "📝 <b>Check-in</b> · ").append(dayTitle(date)).append('\n')
                .append(answered).append(" von ").append(total).append(" Fragen beantwortet.");
        if (!done) html.append(" Den Rest kannst du in FitTrack oder mit /checkin nachholen.");
        try {
            JsonNode patterns = InsightService.patterns(userId, Dates.todayIso()).get("patterns");
            if (patterns.size() > 0) {
                JsonNode p = patterns.get((int) (LocalDate.parse(date).toEpochDay() % patterns.size()));
                html.append("\n\n💡 <b>Gut zu wissen:</b> ").append(TelegramMessages.esc(p.get("text").asText()));
            } else {
                html.append("\n\n<i>Nach etwa zwei Wochen mit Antworten zeige ich dir hier, was deinen Schlaf und deine Erholung beeinflusst.</i>");
            }
        } catch (RuntimeException e) {
            LOG.log(Level.FINE, "[Telegram] Insights für die Zusammenfassung nicht verfügbar", e);
        }
        ObjectNode markup = Json.obj("inline_keyboard", Json.arrOf(Json.arrOf(button("Antworten ändern", data(date, 0, "r")))));
        return new View(html.toString(), markup);
    }

    private static int firstOpen(JsonNode day, int after) {
        JsonNode questions = day.get("questions");
        for (int i = after + 1; i < questions.size(); i++) if (questions.get(i).get("answer").isNull()) return i;
        return -1;
    }

    private static int indexOf(JsonNode day, long qid) {
        JsonNode questions = day.get("questions");
        for (int i = 0; i < questions.size(); i++) if (questions.get(i).get("id").asLong() == qid) return i;
        return -1;
    }

    // ------------------------------------------------------------------ Starten (Befehl /checkin und Erinnerung)

    /** Erste offene Frage oder null, wenn es nichts (mehr) zu beantworten gibt. */
    static View firstQuestion(long userId, String date, String intro) {
        ObjectNode day = CheckinService.day(userId, date);
        int index = firstOpen(day, -1);
        return index < 0 ? null : question(date, day, index, intro);
    }

    /** /checkin: startet den Fragebogen im Chat. */
    public static void start(long userId, long chatId, LocalDateTime now) {
        String date = checkinDate(now);
        ObjectNode day = CheckinService.day(userId, date);
        if (day.get("total").asInt() == 0) {
            TelegramClient.sendMessage(chatId, TelegramMessages.noCheckinQuestions());
            return;
        }
        int index = firstOpen(day, -1);
        View view = index < 0 ? summary(userId, date, day) : question(date, day, index, null);
        TelegramClient.sendMessage(chatId, view.html(), view.markup());
    }

    /** Text der Erinnerung oder null, wenn heute schon alles beantwortet ist (dann keine Nachricht). */
    static View reminder(long userId, String date) {
        return firstQuestion(userId, date, "🌙 Zeit für deinen Check-in – ein paar Tipps, dann ist der Tag erfasst.");
    }

    // ------------------------------------------------------------------ Knopfdruck

    /**
     * Verarbeitet einen Knopf aus dem Check-in und blättert die Nachricht weiter.
     *
     * @return Text für die kurze Einblendung in Telegram (oder null)
     */
    public static String handle(long userId, long chatId, long messageId, String callbackData) {
        String[] parts = callbackData.substring(PREFIX.length()).split(":");
        if (parts.length != 3) return "Unbekannter Knopf.";
        String date;
        long qid;
        try {
            date = LocalDate.parse(parts[0], COMPACT).toString();
            qid = Long.parseLong(parts[1]);
        } catch (RuntimeException e) {
            return "Unbekannter Knopf.";
        }
        String action = parts[2];
        if (Dates.diffDays(date, Dates.todayIso()) > CheckinService.MAX_DAYS_BACK) {
            TelegramClient.editMessage(chatId, messageId, "📝 <b>Check-in</b> · " + LocalDate.parse(date).format(DAY)
                    + "\n\n<i>Dieser Check-in ist zu alt. Antworten gehen bis " + CheckinService.MAX_DAYS_BACK + " Tage zurück – mit /checkin startest du den aktuellen.</i>", null);
            return "Dieser Check-in ist zu alt.";
        }

        ObjectNode day = CheckinService.day(userId, date);
        if (day.get("total").asInt() == 0) {
            TelegramClient.editMessage(chatId, messageId, TelegramMessages.noCheckinQuestions(), null);
            return null;
        }
        int index = indexOf(day, qid);
        String toast = null;
        int next;
        switch (action) {
            case "r" -> next = 0;
            case "b" -> next = Math.max(0, index - 1);
            case "s" -> next = index < 0 ? firstOpen(day, -1) : firstOpen(day, index);
            default -> {
                if (index < 0) {
                    toast = "Diese Frage gibt es nicht mehr.";
                    next = firstOpen(day, -1);
                    break;
                }
                try {
                    day = CheckinService.save(userId, Json.obj("date", date,
                            "answers", Json.arrOf(Json.obj("questionId", qid, "value", Integer.parseInt(action)))));
                } catch (NumberFormatException e) {
                    return "Unbekannter Knopf.";
                } catch (HttpError e) {
                    return e.getMessage();
                }
                toast = "Gespeichert";
                next = firstOpen(day, index);
            }
        }
        // Nach dem Weiterblättern ohne offene Frage dahinter: Zusammenfassung (übersprungene bleiben offen)
        View view = next < 0 ? summary(userId, date, day) : question(date, day, next, null);
        TelegramClient.editMessage(chatId, messageId, view.html(), view.markup());
        return toast;
    }
}
