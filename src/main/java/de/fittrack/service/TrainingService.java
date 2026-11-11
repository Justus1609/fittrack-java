package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Ics;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.repository.WorkoutRepository;
import de.fittrack.service.ai.AiProviders;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.ai.PlanProvider;
import de.fittrack.service.ai.StreamSignal;
import de.fittrack.service.ai.TemplateProvider;
import de.fittrack.service.ai.TrainingGenerator;
import de.fittrack.service.ai.Validators;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Logger;

/** Trainingslogik: Pläne generieren und speichern, Einheiten abhaken, Kalender-Export (Port von server/services/training.js). */
public final class TrainingService {

    private static final Logger LOG = Logger.getLogger(TrainingService.class.getName());

    private TrainingService() {
    }

    /** Eingaben für die Plan-Generierung (bereits geprüft). */
    public record GenerateInput(String goal, String level, String startDate, String eventDate, Integer weeks, List<Integer> days) {
    }

    /** Zeitraum eines Plans: Start (Montag), Ende, Wochen, Wettkampftag (oder null). */
    public record PlanRange(String planStart, String endDate, int weeks, String eventDate) {
    }

    /** Zahl der Wochen prüfen, bevor die (kostenpflichtige) KI aufgerufen wird. */
    public static PlanRange resolvePlanRange(String goal, String startDate, String eventDate, Integer weeks) {
        JsonNode goalDef = Constants.TRAINING_GOALS.get(goal);
        String planStart = TrainingGenerator.planStartMonday(startDate);
        boolean usesEvent = eventDate != null && !eventDate.isEmpty()
                && List.of("run", "tri").contains(goalDef.get("family").asText());
        int totalWeeks = weeks != null ? weeks : goalDef.get("defaultWeeks").asInt();
        if (usesEvent) {
            if (eventDate.compareTo(planStart) < 0) {
                throw HttpError.badRequest("Der Wettkampf liegt vor dem Planstart am " + planStart + " (Pläne beginnen montags).");
            }
            totalWeeks = Math.floorDiv(Dates.diffDays(planStart, eventDate), 7) + 1;
        }
        if (totalWeeks < 4) throw HttpError.badRequest("Für einen sinnvollen Plan sind mindestens 4 Wochen nötig. Wähle einen späteren Termin.");
        if (totalWeeks > 30) throw HttpError.badRequest("Ein Plan darf höchstens 30 Wochen lang sein. Wähle einen späteren Starttermin.");
        String endDate = usesEvent ? eventDate : Dates.addDays(planStart, totalWeeks * 7L - 1);
        return new PlanRange(planStart, endDate, totalWeeks, usesEvent ? eventDate : null);
    }

    /** {...session, kcalEstimate} */
    private static ObjectNode sessionWithEstimate(ObjectNode session, double weightKg) {
        ObjectNode s = session.deepCopy();
        s.put("kcalEstimate", Calculations.estimateWorkoutKcal(session, weightKg));
        return s;
    }

    static List<String> failedProblems(JsonNode validation) {
        List<String> out = new ArrayList<>();
        for (JsonNode c : validation.get("checks")) {
            if (c.get("passed").asBoolean() || !"error".equals(c.get("severity").asText())) continue;
            if (c.get("problems").isEmpty()) out.add(c.get("label").asText());
            else c.get("problems").forEach(p -> out.add(p.asText()));
        }
        return out;
    }

    private static ObjectNode progress(String message, double progress) {
        return Json.obj("message", message, "progress", progress);
    }

    /**
     * Erstellt einen Plan mit Claude (bei Freigabe + API-Key) oder dem Vorlagen-Generator.
     * Ablauf mit KI: Tokenbudget prüfen → Plan anfordern → Sicherheitsprüfung → bei Fehlern
     * einmal mit den Prüfmeldungen korrigieren lassen → sonst sichtbar auf die Vorlage zurückfallen.
     */
    public static ObjectNode generatePlan(long userId, GenerateInput input, Consumer<ObjectNode> onProgress, StreamSignal signal) throws Exception {
        return generatePlan(userId, input, onProgress, signal, false);
    }

    /**
     * @param templateOnly nur der Vorlagen-Generator, ohne Tageslimit und ohne Verbrauchseintrag
     *                     (für Beispieldaten, die keine API-Kosten verursachen sollen)
     */
    public static ObjectNode generatePlan(long userId, GenerateInput input, Consumer<ObjectNode> onProgress, StreamSignal signal,
                                          boolean templateOnly) throws Exception {
        PlanRange range = resolvePlanRange(input.goal(), input.startDate(), input.eventDate(), input.weeks());
        User user = UserRepository.findById(userId);
        if (!templateOnly) AiAccess.checkDailyLimit(userId);

        PlanProvider.TrainingInput params = new PlanProvider.TrainingInput(input.goal(), input.level(), input.startDate(),
                range.eventDate(), range.weeks(), input.days(), range.planStart());
        PlanProvider provider = templateOnly ? TemplateProvider.INSTANCE : AiProviders.providerFor(user);
        ObjectNode raw = null;
        ObjectNode validation = null;
        String fallbackReason = null;

        PlanProvider.Options options = new PlanProvider.Options();
        options.onProgress = onProgress;
        options.signal = signal;

        if (provider.id().equals("claude")) {
            options.onUsage = (usage, model) -> AiAccess.recordUsage(userId, "training_plan", usage, model);
            long limit = ClaudeProvider.trainingMaxTokens(range.weeks(), input.days().size());
            long minimum = Math.min(limit, 12000);
            try {
                if (AiAccess.remainingTokens(user) < minimum) {
                    fallbackReason = "Dein KI-Tokenlimit für diesen Monat reicht nicht für einen weiteren Plan.";
                } else {
                    onProgress.accept(progress(provider.label() + " plant deine Wochen …", 0.02));
                    options.maxTokens = Math.min(limit, AiAccess.remainingTokens(user));
                    raw = provider.generateTrainingPlan(params, options);
                    validation = Validators.validateTrainingPlan(raw, range.weeks(), input.days());
                    if (!validation.get("valid").asBoolean() && AiAccess.remainingTokens(user) >= minimum) {
                        onProgress.accept(progress("Sicherheitsprüfung nicht bestanden – die KI korrigiert den Plan …", 0.05));
                        PlanProvider.Options retry = options.copy();
                        retry.feedback = failedProblems(validation);
                        retry.maxTokens = Math.min(limit, AiAccess.remainingTokens(user));
                        raw = provider.generateTrainingPlan(params, retry);
                        validation = Validators.validateTrainingPlan(raw, range.weeks(), input.days());
                    }
                    if (!validation.get("valid").asBoolean()) {
                        fallbackReason = "Der KI-Plan hat die Sicherheitsprüfung auch nach einer Korrektur nicht bestanden.";
                    }
                }
            } catch (Exception err) {
                if (signal.aborted()) throw err;
                LOG.warning("[KI] Trainingsplan fehlgeschlagen: " + err.getMessage());
                fallbackReason = ClaudeProvider.describeAiError(err);
            }
            if (fallbackReason != null) {
                onProgress.accept(progress(fallbackReason + " Der Vorlagen-Generator springt ein …", 0.6));
                provider = TemplateProvider.INSTANCE;
                raw = null;
            }
        }

        if (raw == null) {
            raw = TemplateProvider.INSTANCE.generateTrainingPlan(params, options);
            validation = Validators.validateTrainingPlan(raw, range.weeks(), input.days());
            if (!templateOnly) AiAccess.recordUsage(userId, "training_plan", null, null);
        }
        if (!validation.get("valid").asBoolean()) {
            throw new HttpError(422, "Der generierte Plan hat die Sicherheitsprüfung nicht bestanden.", validation.get("checks"));
        }

        onProgress.accept(progress("Plan wird gespeichert …", 0.98));
        UserContext ctx = UserContext.of(userId);
        List<ObjectNode> sessions = new ArrayList<>();
        for (JsonNode w : raw.get("weeks")) {
            int week = w.get("week").asInt();
            for (JsonNode s : w.get("sessions")) {
                ObjectNode session = ((ObjectNode) s).deepCopy();
                int day = session.get("day").asInt();
                session.remove("day");
                session.put("date", Dates.addDays(range.planStart(), (week - 1) * 7L + day));
                session.set("week", w.get("week"));
                session.set("phase", w.get("phase"));
                String date = session.get("date").asText();
                if (date.compareTo(range.planStart()) >= 0 && date.compareTo(range.endDate()) <= 0) {
                    sessions.add(sessionWithEstimate(session, ctx.weightKg()));
                }
            }
        }

        ArrayNode weeks = Json.arr();
        for (JsonNode w : raw.get("weeks")) weeks.add(Analytics.pick(w, "week", "phase", "kind", "focus"));
        ObjectNode data = Json.obj(
                "title", raw.get("title"),
                "summary", raw.get("summary"),
                "params", Json.obj("goal", input.goal(), "level", input.level(), "days", Json.arr(input.days()),
                        "startDate", input.startDate(), "weeks", range.weeks()),
                "weeks", weeks,
                "validation", validation.get("checks"),
                "provider", provider.id(),
                "providerLabel", provider.label(),
                "fallbackReason", fallbackReason,
                "generatedAt", Dates.nowIso());
        long planId = PlanRepository.createPlan(userId, input.goal(), "ai", range.planStart(), range.endDate(), range.eventDate(), data, sessions);
        return PlanRepository.getPlan(userId, planId);
    }

    public static ObjectNode createManualPlan(long userId, String title, String description, String startDate, String endDate, String eventDate) {
        ObjectNode data = Json.obj("title", title, "summary", description != null ? description : "", "weeks", Json.arr(), "validation", Json.arr());
        long planId = PlanRepository.createPlan(userId, "custom", "manual", startDate, endDate, eventDate, data, List.of());
        return PlanRepository.getPlan(userId, planId);
    }

    public static ObjectNode addManualSession(long userId, long planId, ObjectNode session) {
        if (PlanRepository.getPlanRow(userId, planId) == null) throw HttpError.notFound("Plan nicht gefunden.");
        UserContext ctx = UserContext.of(userId);
        ObjectNode full = Json.obj("key", "hart".equals(Json.str(session, "intensity")), "steps", Json.arr(), "type", "custom");
        full.setAll(session);
        long id = PlanRepository.addSession(userId, planId, sessionWithEstimate(full, ctx.weightKg()));
        return PlanRepository.getSession(userId, id);
    }

    public static ObjectNode updateSessionDetails(long userId, long sessionId, ObjectNode patch) {
        ObjectNode session = PlanRepository.getSession(userId, sessionId);
        if (session == null) throw HttpError.notFound("Einheit nicht gefunden.");
        ObjectNode merged = session.deepCopy();
        merged.setAll(patch);
        JsonNode duration = patch.get("durationMin");
        if ((duration != null && !duration.isNull()) || Json.truthy(patch.get("intensity")) || Json.truthy(patch.get("sport"))) {
            UserContext ctx = UserContext.of(userId);
            patch.put("kcalEstimate", Calculations.estimateWorkoutKcal(merged, ctx.weightKg()));
        }
        // Wurde die Einheit schon abgehakt, wandert das zugehörige Training mit
        if (Json.truthy(patch.get("date")) && "done".equals(Json.str(session, "status"))) {
            ObjectNode workout = WorkoutRepository.getWorkoutBySession(userId, sessionId);
            if (workout != null && "plan".equals(Json.str(workout, "source"))) {
                WorkoutRepository.deletePlanWorkoutForSession(userId, sessionId);
                createPlanWorkout(userId, merged, workout);
            }
        }
        return PlanRepository.updateSession(userId, sessionId, patch);
    }

    /** a ?? b ?? null für JSON-Felder. */
    private static JsonNode coalesce(JsonNode... values) {
        for (JsonNode v : values) if (v != null && !v.isNull() && !v.isMissingNode()) return v;
        return null;
    }

    private static void createPlanWorkout(long userId, JsonNode session, JsonNode actual) {
        JsonNode a = actual == null ? Json.obj() : actual;
        ObjectNode workout = Json.obj(
                "date", session.get("date"),
                "sport", session.get("sport"),
                "source", "plan",
                "sessionId", session.get("id"),
                "title", session.get("title"),
                "durationMin", coalesce(a.get("durationMin"), session.get("durationMin")),
                "distanceKm", coalesce(a.get("distanceKm"), session.get("distanceKm")));
        if (session.has("intensity")) workout.set("intensity", session.get("intensity"));
        workout.set("feeling", Json.node(coalesce(a.get("feeling"))));
        workout.set("notes", Json.node(coalesce(a.get("notes"))));
        WorkoutRepository.createWorkout(userId, workout);
    }

    /**
     * Status einer Einheit ändern. „Erledigt“ legt ein Training an
     * (zählt dann für KCAL Battery und Energielevel), alles andere entfernt es wieder.
     */
    public static ObjectNode setSessionStatus(long userId, long sessionId, String status, ObjectNode actual) {
        ObjectNode session = PlanRepository.getSession(userId, sessionId);
        if (session == null) throw HttpError.notFound("Einheit nicht gefunden.");
        if (status.equals("done")) {
            if (WorkoutRepository.getWorkoutBySession(userId, sessionId) == null) createPlanWorkout(userId, session, actual);
        } else {
            WorkoutRepository.deletePlanWorkoutForSession(userId, sessionId);
        }
        return PlanRepository.updateSession(userId, sessionId, Json.obj("status", status, "actual", status.equals("done") ? actual : null));
    }

    public static void deleteSession(long userId, long sessionId) {
        WorkoutRepository.deletePlanWorkoutForSession(userId, sessionId);
        if (!PlanRepository.deleteSession(userId, sessionId)) throw HttpError.notFound("Einheit nicht gefunden.");
    }

    /** Kalenderdatei (.ics) für einen Plan. */
    public record Calendar(String filename, String content) {
    }

    public static Calendar planCalendar(long userId, long planId, String time) {
        ObjectNode plan = PlanRepository.getPlan(userId, planId);
        if (plan == null) throw HttpError.notFound("Plan nicht gefunden.");
        String planTitle = Json.str(plan, "title");
        List<Ics.Event> events = new ArrayList<>();
        for (JsonNode s : plan.get("sessions")) {
            String sport = Json.str(s, "sport");
            String sportLabel = Constants.text(Constants.SPORTS, sport);
            String intensityLabel = Constants.label(Constants.INTENSITIES, Json.str(s, "intensity"));
            JsonNode dist = s.get("distanceKm");
            StringBuilder first = new StringBuilder();
            first.append(sportLabel != null ? sportLabel : sport).append(" · ").append(intensityLabel != null ? intensityLabel : "")
                    .append(" · ").append(jsText(s.get("durationMin"))).append(" min");
            if (Json.truthy(dist)) first.append(" · ca. ").append(jsText(dist).replaceFirst("\\.", ",")).append(" km");
            List<String> details = new ArrayList<>();
            details.add(first.toString());
            String description = Json.str(s, "description");
            if (description != null && !description.isEmpty()) details.add(description);
            for (JsonNode st : Json.arrOrEmpty(s, "steps")) {
                JsonNode dm = st.get("durationMin");
                details.add("• " + jsText(st.get("label")) + (Json.truthy(dm) ? " (" + jsText(dm) + " min)" : ""));
            }
            int weekday = LocalDate.parse(s.get("date").asText()).getDayOfWeek().getValue() - 1;
            JsonNode week = s.get("week");
            details.add(Constants.weekdayLong(weekday) + ", Woche " + (week == null || week.isNull() ? "–" : jsText(week)) + " · " + planTitle);
            String status = Json.str(s, "status");
            JsonNode duration = s.get("durationMin");
            events.add(new Ics.Event(
                    "fittrack-session-" + s.get("id").asText() + "@fittrack.local",
                    s.get("date").asText(),
                    time,
                    duration != null && duration.isNumber() ? (int) Math.round(duration.doubleValue()) : null,
                    ("done".equals(status) ? "✓ " : "") + jsText(s.get("title")),
                    String.join("\n", details),
                    sportLabel != null ? sportLabel : "Training"));
        }
        return new Calendar("trainingsplan-" + plan.get("id").asText() + ".ics", Ics.buildCalendar(planTitle, events));
    }

    /** `${value}` wie in JavaScript. */
    private static String jsText(JsonNode v) {
        if (v == null || v.isMissingNode()) return "undefined";
        if (v.isNull()) return "null";
        if (v.isNumber()) return Js.numberToString(v.doubleValue());
        return v.asText();
    }
}
