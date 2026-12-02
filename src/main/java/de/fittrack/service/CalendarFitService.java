package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.IcsImport;
import de.fittrack.lib.Json;
import de.fittrack.repository.CalendarSourceRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.service.CalendarImportService.Busy;
import de.fittrack.service.CalendarImportService.Slot;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Trainingsplan an den Kalender anpassen. Regeln (bewusst einfach und nachvollziehbar):
 * <ol>
 *   <li>Passt die Einheit an ihren Tag (freies Fenster lang genug, kein Sporttermin, der sie ersetzt), bekommt sie eine
 *       Uhrzeit – werktags bevorzugt ab 17 Uhr, am Wochenende ab 9 Uhr.</li>
 *   <li>Sonst wird sie auf den nächstgelegenen freien Tag derselben Woche verschoben (an dem keine andere Einheit liegt;
 *       harte Einheiten nicht auf Tage mit Sportterminen oder direkt danach).</li>
 *   <li>Gibt es keinen solchen Tag und steht an dem Tag ein Sporttermin, entfällt die Einheit – der Termin zählt als
 *       Training. Ohne Sporttermin bleibt sie mit einem Hinweis stehen.</li>
 * </ol>
 * Erledigte und ausgelassene Einheiten bleiben unberührt; Einheiten mit fester Uhrzeit (gemeinsame Trainings) auch.
 */
public final class CalendarFitService {

    static final int DEFAULT_WEEKS = 4;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN);

    private CalendarFitService() {
    }

    private static boolean hard(JsonNode s) {
        String i = Json.str(s, "intensity");
        return "hart".equals(i) || "wettkampf".equals(i);
    }

    private static Busy sportEvent(List<Busy> day) {
        if (day == null) return null;
        for (Busy b : day) if (b.sport() != null) return b;
        return null;
    }

    private static String dayLabel(String date) {
        return LocalDate.parse(date).format(DAY);
    }

    /** Vorschlag (apply = false) oder Umsetzung (apply = true) für die Einheiten eines Plans ab heute. */
    public static ObjectNode fit(long userId, long planId, int weeks, boolean apply) {
        ObjectNode plan = PlanRepository.getPlan(userId, planId);
        if (plan == null) throw HttpError.notFound("Plan nicht gefunden.");
        if (!CalendarImportService.connected(userId)) throw HttpError.badRequest("Verbinde zuerst deinen Kalender (Profil → Kalender verbinden).");
        String today = Dates.todayIso();
        String to = Dates.addDays(today, weeks * 7 - 1);
        String horizon = Dates.addDays(Dates.startOfWeek(to), 6);
        Map<String, List<Busy>> events = CalendarImportService.byDate(userId, today, horizon);
        String[] window = CalendarSourceRepository.window(userId);

        // Belegte Tage: Einheiten aller aktiven Pläne (auch gemeinsame Trainings)
        Map<String, Integer> occupied = new HashMap<>();
        for (ObjectNode s : PlanRepository.sessionsInRange(userId, today, horizon)) {
            if (!"skipped".equals(Json.str(s, "status"))) occupied.merge(s.get("date").asText(), 1, Integer::sum);
        }
        List<JsonNode> sessions = new ArrayList<>();
        for (JsonNode s : plan.get("sessions")) {
            String d = s.get("date").asText();
            if ("planned".equals(Json.str(s, "status")) && d.compareTo(today) >= 0 && d.compareTo(to) <= 0 && !s.has("jointId")) sessions.add(s);
        }
        sessions.sort((a, b) -> a.get("date").asText().compareTo(b.get("date").asText()));

        ArrayNode changes = Json.arr();
        int timed = 0;
        for (JsonNode s : sessions) {
            String date = s.get("date").asText();
            int minutes = Math.max(15, s.path("durationMin").asInt(60));
            boolean hard = hard(s);
            Busy sport = sportEvent(events.get(date));
            LocalTime start = CalendarImportService.bestStart(date, CalendarImportService.freeSlots(window, events.get(date)), minutes);
            String reason = null;
            if (sport != null && (hard || sport.sport().equals(Json.str(s, "sport")))) {
                reason = "Am " + dayLabel(date) + " steht „" + sport.title() + "“ im Kalender";
            } else if (start == null) {
                Busy blocker = events.getOrDefault(date, List.of()).stream().filter(Busy::blocksDay).findFirst().orElse(null);
                reason = blocker != null ? "Am " + dayLabel(date) + " steht „" + blocker.title() + "“ (ganztägig) im Kalender"
                        : "Am " + dayLabel(date) + " ist kein Fenster von " + minutes + " Minuten frei";
            }
            String title = s.path("title").asText("Einheit");
            long id = s.get("id").asLong();
            if (reason == null) {
                String time = IcsImport.hhmm(start);
                if (!time.equals(Json.str(s, "time"))) {
                    changes.add(Json.obj("sessionId", id, "kind", "time", "title", title, "date", date, "time", time, "from", Json.str(s, "time")));
                    timed++;
                }
                continue;
            }
            // Ausweichtag in derselben Woche, nächstgelegener zuerst
            String monday = Dates.startOfWeek(date);
            String best = null;
            LocalTime bestStart = null;
            int bestDistance = Integer.MAX_VALUE;
            for (String d : Dates.dateRange(monday, Dates.addDays(monday, 6))) {
                if (d.equals(date) || d.compareTo(today) < 0 || occupied.getOrDefault(d, 0) > 0) continue;
                List<Busy> dayEvents = events.get(d);
                if (sportEvent(dayEvents) != null && hard) continue;
                if (hard && sportEvent(events.get(Dates.addDays(d, -1))) != null) continue;
                if (sportEvent(dayEvents) != null && sportEvent(dayEvents).sport().equals(Json.str(s, "sport"))) continue;
                LocalTime st = CalendarImportService.bestStart(d, CalendarImportService.freeSlots(window, dayEvents), minutes);
                if (st == null) continue;
                int distance = Math.abs(Dates.diffDays(date, d));
                if (distance < bestDistance) {
                    best = d;
                    bestStart = st;
                    bestDistance = distance;
                }
            }
            if (best != null) {
                occupied.merge(date, -1, Integer::sum);
                occupied.merge(best, 1, Integer::sum);
                changes.add(Json.obj("sessionId", id, "kind", "move", "title", title, "date", date, "to", best, "time", IcsImport.hhmm(bestStart),
                        "reason", reason + " – verschoben auf " + dayLabel(best) + ", " + IcsImport.hhmm(bestStart) + " Uhr"));
            } else if (sport != null) {
                changes.add(Json.obj("sessionId", id, "kind", "skip", "title", title, "date", date,
                        "reason", reason + " – kein freier Ausweichtag; „" + sport.title() + "“ zählt als Training"));
            } else {
                changes.add(Json.obj("sessionId", id, "kind", "conflict", "title", title, "date", date,
                        "reason", reason + " und die Woche ist voll – bitte selbst entscheiden"));
            }
        }

        if (apply) {
            Database.transaction(() -> {
                for (JsonNode c : changes) {
                    long id = c.get("sessionId").asLong();
                    switch (c.get("kind").asText()) {
                        case "time" -> PlanRepository.updateSession(userId, id, Json.obj("time", c.get("time")));
                        case "move" -> PlanRepository.updateSession(userId, id, Json.obj("date", c.get("to"), "time", c.get("time"),
                                "calendarNote", c.get("reason")));
                        case "skip" -> PlanRepository.updateSession(userId, id, Json.obj("status", "skipped", "calendarNote", c.get("reason")));
                        default -> PlanRepository.updateSession(userId, id, Json.obj("calendarNote", c.get("reason")));
                    }
                }
                PlanRepository.updatePlan(userId, planId, null, Json.obj("calendarFit", Json.obj("at", Dates.nowIso(), "changes", changes.size())));
            });
        }
        int moved = 0;
        int skipped = 0;
        int conflicts = 0;
        for (JsonNode c : changes) {
            switch (c.get("kind").asText()) {
                case "move" -> moved++;
                case "skip" -> skipped++;
                case "conflict" -> conflicts++;
                default -> { }
            }
        }
        List<String> sportLines = new ArrayList<>();
        for (ObjectNode r : CalendarImportService.recurringSport(CalendarImportService.events(userId, today, to))) {
            if (r.get("recurring").asBoolean()) {
                String sport = r.get("sport").asText();
                sportLines.add(r.get("weekdayLabel").asText() + " " + r.get("start").asText() + " " + r.get("title").asText()
                        + ("other".equals(sport) ? "" : " (" + Constants.text(Constants.SPORTS, sport) + ")"));
            }
        }
        return Json.obj("applied", apply, "weeks", weeks, "sessions", sessions.size(), "changes", changes,
                "summary", Json.obj("timed", timed, "moved", moved, "skipped", skipped, "conflicts", conflicts),
                "sportEvents", Json.arr(sportLines));
    }
}
