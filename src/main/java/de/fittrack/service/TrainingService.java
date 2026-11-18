package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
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
    public record GenerateInput(String goal, String level, String startDate, String eventDate, Integer weeks, List<Integer> days,
                                String environment, PlanProvider.Mix mix) {
        /** Ohne Angabe zum Trainingsort (kein Wetter). */
        public GenerateInput(String goal, String level, String startDate, String eventDate, Integer weeks, List<Integer> days) {
            this(goal, level, startDate, eventDate, weeks, days, null, null);
        }

        public GenerateInput(String goal, String level, String startDate, String eventDate, Integer weeks, List<Integer> days, String environment) {
            this(goal, level, startDate, eventDate, weeks, days, environment, null);
        }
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
        if (!templateOnly) AiAccess.checkDailyLimit(userId);
        // Trainingsort und Erfahrungswerte zum Wetter: gehen in den Prompt und in den Plan
        String environment = input.environment();
        ArrayNode climate = null;
        if (environment != null && !environment.equals("indoor")) {
            WeatherService.Place place = PlanWeatherService.location(UserRepository.findById(userId));
            if (place != null) {
                onProgress.accept(progress("Wetter-Erfahrungswerte für " + place.name() + " laden …", 0.01));
                climate = PlanWeatherService.climateWeeks(place, range.planStart(), range.weeks());
            }
        }
        // Kalender (Feature 4): feste Sporttermine und volle Tage gehen in den Prompt
        List<String> promptEnv = new ArrayList<>(PlanWeatherService.promptLines(environment, climate));
        boolean calendar = !templateOnly && CalendarImportService.connected(userId);
        if (calendar) {
            onProgress.accept(progress("Termine aus deinem Kalender lesen …", 0.02));
            String until = Dates.addDays(range.planStart(), Math.min(range.weeks(), 8) * 7 - 1);
            try {
                promptEnv.addAll(CalendarImportService.promptLines(userId, range.planStart(), until));
            } catch (RuntimeException e) {
                calendar = false;
            }
        }
        Produced produced = produce(userId, input, range, onProgress, signal, templateOnly, List.of(), promptEnv);

        onProgress.accept(progress("Plan wird gespeichert …", 0.97));
        List<ObjectNode> sessions = toSessions(userId, produced.raw(), range, 0, environment);
        ObjectNode params = Json.obj("goal", input.goal(), "level", input.level(), "days", Json.arr(input.days()),
                "startDate", input.startDate(), "weeks", range.weeks());
        if (environment != null) params.put("environment", environment);
        if (input.mix() != null) params.set("mix", input.mix().json());
        ObjectNode data = Json.obj(
                "title", produced.raw().get("title"),
                "summary", produced.raw().get("summary"),
                "params", params,
                "weeks", weekMeta(produced.raw(), 0),
                "validation", produced.validation().get("checks"),
                "provider", produced.provider().id(),
                "providerLabel", produced.provider().label(),
                "fallbackReason", produced.fallbackReason(),
                "generatedAt", Dates.nowIso());
        if (climate != null) data.set("weather", Json.obj("climate", climate, "climateHint", PlanWeatherService.climateHint(environment, climate)));
        long planId = PlanRepository.createPlan(userId, input.goal(), "ai", range.planStart(), range.endDate(), range.eventDate(), data, sessions);
        if (environment != null && !environment.equals("indoor")) {
            onProgress.accept(progress("Wetter der nächsten 16 Tage prüfen …", 0.99));
            PlanWeatherService.refreshQuietly(userId, planId, Dates.todayIso());
        }
        if (calendar) {
            onProgress.accept(progress("Einheiten in freie Zeiten deines Kalenders legen …", 0.99));
            try {
                CalendarFitService.fit(userId, planId, Math.min(range.weeks(), 8), true);
            } catch (RuntimeException e) {
                LOG.warning("[Kalender] Anpassen des neuen Plans fehlgeschlagen: " + e.getMessage());
            }
        }
        return PlanRepository.getPlan(userId, planId);
    }

    /** Ergebnis der Generierung: geprüfter Rohplan, Prüfergebnis, tatsächlicher Generator und ggf. Grund für den Ersatz. */
    private record Produced(ObjectNode raw, ObjectNode validation, PlanProvider provider, String fallbackReason) {
    }

    /**
     * Erstellt den Rohplan mit Claude (bei Freigabe + API-Key) oder dem Vorlagen-Generator.
     * Ablauf mit KI: Tokenbudget prüfen → Plan anfordern → Sicherheitsprüfung → bei Fehlern
     * einmal mit den Prüfmeldungen korrigieren lassen → sonst sichtbar auf die Vorlage zurückfallen.
     *
     * @param context Stichpunkte zum bisherigen Verlauf (nur beim Neuplanen)
     */
    private static Produced produce(long userId, GenerateInput input, PlanRange range, Consumer<ObjectNode> onProgress, StreamSignal signal,
                                    boolean templateOnly, List<String> context, List<String> environment) throws Exception {
        User user = UserRepository.findById(userId);
        PlanProvider.TrainingInput params = new PlanProvider.TrainingInput(input.goal(), input.level(), input.startDate(),
                range.eventDate(), range.weeks(), input.days(), range.planStart(), input.mix());
        PlanProvider provider = templateOnly ? TemplateProvider.INSTANCE : AiProviders.providerFor(user);
        ObjectNode raw = null;
        ObjectNode validation = null;
        String fallbackReason = null;

        PlanProvider.Options options = new PlanProvider.Options();
        options.onProgress = onProgress;
        options.signal = signal;
        options.context = context;
        options.environment = environment;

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
                    List<String> mixProblems = mixProblems(raw, input.mix());
                    if ((!validation.get("valid").asBoolean() || !mixProblems.isEmpty()) && AiAccess.remainingTokens(user) >= minimum) {
                        onProgress.accept(progress("Sicherheitsprüfung nicht bestanden – die KI korrigiert den Plan …", 0.05));
                        PlanProvider.Options retry = options.copy();
                        List<String> feedback = new ArrayList<>(failedProblems(validation));
                        feedback.addAll(mixProblems);
                        retry.feedback = feedback;
                        retry.maxTokens = Math.min(limit, AiAccess.remainingTokens(user));
                        raw = provider.generateTrainingPlan(params, retry);
                        validation = Validators.validateTrainingPlan(raw, range.weeks(), input.days());
                        mixProblems = mixProblems(raw, input.mix());
                    }
                    if (!validation.get("valid").asBoolean() || !mixProblems.isEmpty()) {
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
        return new Produced(raw, validation, provider, fallbackReason);
    }

    /** Individueller Plan: Sportarten, die nicht gewählt wurden (als Rückmeldung für die KI). */
    static List<String> mixProblems(ObjectNode raw, PlanProvider.Mix mix) {
        if (mix == null || raw == null) return List.of();
        java.util.Set<String> allowed = mix.allowed();
        java.util.Set<String> wrong = new java.util.TreeSet<>();
        for (JsonNode w : Json.arrOrEmpty(raw, "weeks")) {
            for (JsonNode s : Json.arrOrEmpty(w, "sessions")) {
                String sport = Json.str(s, "sport");
                if (sport != null && !allowed.contains(sport)) wrong.add(sport);
            }
        }
        if (wrong.isEmpty()) return List.of();
        return List.of("Nur diese Sportarten verwenden: " + String.join(", ", allowed) + " (nicht: " + String.join(", ", wrong) + ").");
    }

    /** Einheiten mit Datum, Woche, Phase und Kalorienschätzung; weekOffset verschiebt die Wochennummern (Neuplanung). */
    private static List<ObjectNode> toSessions(long userId, ObjectNode raw, PlanRange range, int weekOffset, String environment) {
        UserContext ctx = UserContext.of(userId);
        List<ObjectNode> sessions = new ArrayList<>();
        for (JsonNode w : raw.get("weeks")) {
            int week = w.get("week").asInt();
            for (JsonNode s : w.get("sessions")) {
                ObjectNode session = ((ObjectNode) s).deepCopy();
                int day = session.get("day").asInt();
                session.remove("day");
                session.put("date", Dates.addDays(range.planStart(), (week - 1) * 7L + day));
                session.put("week", week + weekOffset);
                session.set("phase", w.get("phase"));
                String place = PlanWeatherService.initialPlace(environment, Json.str(session, "sport"));
                if (place != null) session.put("place", place);
                String date = session.get("date").asText();
                if (date.compareTo(range.planStart()) >= 0 && date.compareTo(range.endDate()) <= 0) {
                    sessions.add(sessionWithEstimate(session, ctx.weightKg()));
                }
            }
        }
        return sessions;
    }

    private static ArrayNode weekMeta(ObjectNode raw, int weekOffset) {
        ArrayNode weeks = Json.arr();
        for (JsonNode w : raw.get("weeks")) {
            ObjectNode meta = Analytics.pick(w, "week", "phase", "kind", "focus");
            meta.put("week", w.get("week").asInt() + weekOffset);
            weeks.add(meta);
        }
        return weeks;
    }

    // ------------------------------------------------------------------ Neuplanung nach Ausfall (F5)

    /** Eine Stufe leichter, wenn zuletzt viel ausgefallen ist. */
    static String easierLevel(String level) {
        return switch (level) {
            case "advanced" -> "intermediate";
            case "intermediate" -> "beginner";
            default -> "beginner";
        };
    }

    /** Was in den letzten vier Wochen passiert ist (für Prompt, Niveau-Anpassung und Anzeige). */
    record History(int planned, int done, int skipped, int missed, int lastDoneDaysAgo, List<String> lines) {
        double completion() {
            return planned == 0 ? 1 : (double) done / planned;
        }
    }

    static History history(List<JsonNode> sessions, String today) {
        String from = Dates.addDays(today, -28);
        int planned = 0;
        int done = 0;
        int skipped = 0;
        int missed = 0;
        String lastDone = null;
        for (JsonNode s : sessions) {
            String date = Json.str(s, "date");
            String status = Json.str(s, "status");
            if ("done".equals(status) && (lastDone == null || date.compareTo(lastDone) > 0)) lastDone = date;
            if (date.compareTo(from) < 0 || date.compareTo(today) >= 0) continue;
            planned++;
            if ("done".equals(status)) done++;
            else if ("skipped".equals(status)) skipped++;
            else missed++;
        }
        int lastDoneDaysAgo = lastDone == null ? -1 : Dates.diffDays(lastDone, today);
        List<String> lines = new ArrayList<>();
        lines.add("Letzte 4 Wochen: " + done + " von " + planned + " Einheiten erledigt, " + skipped + " ausgelassen, " + missed + " nicht eingetragen.");
        lines.add(lastDone == null ? "Noch keine Einheit dieses Plans erledigt." : "Letzte erledigte Einheit vor " + lastDoneDaysAgo + " Tagen.");
        return new History(planned, done, skipped, missed, lastDoneDaysAgo, lines);
    }

    /**
     * Passt einen laufenden Plan an den aktuellen Stand an (z. B. nach Krankheit): Erledigte und ausgelassene
     * Einheiten bleiben, alle offenen ab heute werden ersetzt. Die neuen Wochen beginnen am nächsten Montag
     * (bzw. heute, wenn Montag ist) und enden wie bisher am Wettkampftag bzw. Planende. Bei geringer
     * Erfüllung in den letzten vier Wochen wird eine Stufe leichter geplant. KI, Sicherheitsprüfung und
     * Vorlagen-Generator arbeiten wie bei einem neuen Plan.
     */
    public static ObjectNode replanPlan(long userId, long planId, String today, Consumer<ObjectNode> onProgress, StreamSignal signal) throws Exception {
        ObjectNode plan = PlanRepository.getPlan(userId, planId);
        if (plan == null) throw HttpError.notFound("Plan nicht gefunden.");
        GenerateInput input = replanInput(plan, today);
        PlanRange range = resolveReplanRange(plan, input);
        AiAccess.checkDailyLimit(userId);

        List<JsonNode> sessions = new ArrayList<>();
        plan.get("sessions").forEach(sessions::add);
        History hist = history(sessions, today);
        int weekOffset = Math.floorDiv(Dates.diffDays(Json.str(plan, "startDate"), range.planStart()), 7);
        List<String> context = new ArrayList<>(hist.lines());
        context.add("Bisher " + weekOffset + " Wochen des Plans absolviert; die neue Woche 1 ist Woche " + (weekOffset + 1) + " des Gesamtplans.");
        String level = input.level();
        if (hist.planned() >= 4 && hist.completion() < 0.5 && !level.equals("beginner")) {
            level = easierLevel(level);
            context.add("Wegen der Ausfälle eine Stufe leichter geplant (" + Constants.LEVELS.get(level).asText() + ").");
        }
        GenerateInput adjusted = new GenerateInput(input.goal(), level, range.planStart(), input.eventDate(), input.weeks(), input.days(),
                input.environment(), input.mix());
        onProgress.accept(progress("Bisherigen Verlauf auswerten …", 0.01));
        ArrayNode climate = plan.path("weather").get("climate") instanceof ArrayNode c ? c : null;
        Produced produced = produce(userId, adjusted, range, onProgress, signal, false, context,
                PlanWeatherService.promptLines(input.environment(), climate));

        onProgress.accept(progress("Plan wird angepasst …", 0.98));
        List<ObjectNode> newSessions = toSessions(userId, produced.raw(), range, weekOffset, input.environment());
        ArrayNode weeks = Json.arr();
        for (JsonNode w : Json.arrOrEmpty(plan, "weeks")) if (w.get("week").asInt() <= weekOffset) weeks.add(w);
        weekMeta(produced.raw(), weekOffset).forEach(weeks::add);
        ObjectNode params = plan.has("params") ? ((ObjectNode) plan.get("params")).deepCopy() : Json.obj();
        params.put("level", level);
        ArrayNode replans = plan.has("replans") && plan.get("replans").isArray() ? ((ArrayNode) plan.get("replans")).deepCopy() : Json.arr();
        replans.add(Json.obj("at", Dates.nowIso(), "from", range.planStart(), "weeks", range.weeks(), "level", level,
                "provider", produced.provider().id(), "summary", String.join(" ", context)));
        ObjectNode patch = Json.obj(
                "weeks", weeks,
                "params", params,
                "validation", produced.validation().get("checks"),
                "provider", produced.provider().id(),
                "providerLabel", produced.provider().label(),
                "fallbackReason", produced.fallbackReason(),
                "replans", replans,
                "replannedAt", Dates.nowIso());
        Database.transaction(() -> {
            PlanRepository.deletePlannedSessionsFrom(userId, planId, today);
            PlanRepository.addSessions(userId, planId, newSessions);
            PlanRepository.updatePlan(userId, planId, null, patch);
        });
        if (input.environment() != null && !input.environment().equals("indoor")) PlanWeatherService.refreshQuietly(userId, planId, today);
        ObjectNode result = PlanRepository.getPlan(userId, planId);
        result.set("replan", replans.get(replans.size() - 1));
        return result;
    }

    /** Eingaben der Neuplanung aus dem gespeicherten Plan (nur generierte Pläne haben Ziel, Niveau und Trainingstage). */
    public static GenerateInput replanInput(ObjectNode plan, String today) {
        JsonNode params = plan.get("params");
        if (!"ai".equals(Json.str(plan, "origin")) || params == null || !params.has("goal") || !params.has("days")) {
            throw HttpError.badRequest("Nur generierte Pläne lassen sich automatisch anpassen. Eigene Pläne kannst du direkt bearbeiten.");
        }
        if (!"active".equals(Json.str(plan, "status"))) throw HttpError.badRequest("Archivierte Pläne lassen sich nicht anpassen.");
        List<Integer> days = new ArrayList<>();
        params.get("days").forEach(d -> days.add(d.asInt()));
        String start = TrainingGenerator.planStartMonday(today);
        String event = Json.str(plan, "eventDate");
        Integer weeks = null;
        if (event == null) {
            String end = Json.str(plan, "endDate");
            if (end.compareTo(start) < 0) throw HttpError.badRequest("Der Plan ist bereits abgelaufen.");
            weeks = Math.floorDiv(Dates.diffDays(start, end), 7) + 1;
        } else if (event.compareTo(today) < 0) {
            throw HttpError.badRequest("Der Wettkampf liegt in der Vergangenheit.");
        }
        return new GenerateInput(Json.str(params, "goal"), Json.str(params, "level"), start, event, weeks, days, Json.str(params, "environment"),
                PlanProvider.Mix.fromJson(params.get("mix")));
    }

    private static PlanRange resolveReplanRange(ObjectNode plan, GenerateInput input) {
        try {
            return resolvePlanRange(input.goal(), input.startDate(), input.eventDate(), input.weeks());
        } catch (HttpError e) {
            if (e.status() == 400 && e.getMessage().contains("mindestens 4 Wochen")) {
                throw HttpError.badRequest("Bis zum " + (input.eventDate() != null ? "Wettkampf" : "Planende")
                        + " bleiben weniger als 4 Wochen. Passe die restlichen Einheiten bitte direkt im Plan an.");
            }
            throw e;
        }
    }

    /**
     * Trainingsort eines Plans ändern: Alle offenen Lauf-, Rad- und Gehen-Einheiten ab heute bekommen den neuen Ort,
     * Hinweise des Wetters fallen weg (die nächste Prüfung setzt sie neu). Erledigtes bleibt unverändert.
     */
    public static void changeEnvironment(long userId, ObjectNode plan, String environment) {
        String today = Dates.todayIso();
        Database.transaction(() -> {
            for (JsonNode s : plan.get("sessions")) {
                if (!"planned".equals(Json.str(s, "status")) || Json.str(s, "date").compareTo(today) < 0) continue;
                String place = PlanWeatherService.initialPlace(environment, Json.str(s, "sport"));
                if (place == null) continue;
                ObjectNode patch = Json.obj("place", place, "placeAuto", false);
                patch.putNull("weatherNote");
                if (environment.equals("indoor")) patch.putNull("weather");
                PlanRepository.updateSession(userId, s.get("id").asLong(), patch);
            }
        });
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
        return Database.transaction(() -> updateSessionDetailsInTransaction(userId, sessionId, patch));
    }

    private static ObjectNode updateSessionDetailsInTransaction(long userId, long sessionId, ObjectNode patch) {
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
        if (a.has("exercises")) workout.set("exercises", a.get("exercises"));
        WorkoutRepository.createWorkout(userId, workout);
    }

    /**
     * Status einer Einheit ändern. „Erledigt“ legt ein Training an
     * (zählt dann für KCAL Battery und Energielevel), alles andere entfernt es wieder.
     */
    public static ObjectNode setSessionStatus(long userId, long sessionId, String status, ObjectNode actual) {
        // In einer Transaktion: Ein Doppelklick auf „Erledigt“ legt sonst zwei Trainings für eine Einheit an
        return Database.transaction(() -> setSessionStatusInTransaction(userId, sessionId, status, actual));
    }

    private static ObjectNode setSessionStatusInTransaction(long userId, long sessionId, String status, ObjectNode actual) {
        ObjectNode session = PlanRepository.getSession(userId, sessionId);
        if (session == null) throw HttpError.notFound("Einheit nicht gefunden.");
        if (actual != null && actual.has("exercises") && !"strength".equals(Json.str(session, "sport"))) {
            throw HttpError.badRequest("Übungen mit Sätzen gibt es nur beim Krafttraining.");
        }
        if (status.equals("done")) {
            if (WorkoutRepository.getWorkoutBySession(userId, sessionId) == null) createPlanWorkout(userId, session, actual);
        } else {
            WorkoutRepository.deletePlanWorkoutForSession(userId, sessionId);
        }
        return PlanRepository.updateSession(userId, sessionId, Json.obj("status", status, "actual", status.equals("done") ? actual : null));
    }

    public static void deleteSession(long userId, long sessionId) {
        Database.transaction(() -> {
            WorkoutRepository.deletePlanWorkoutForSession(userId, sessionId);
            if (!PlanRepository.deleteSession(userId, sessionId)) throw HttpError.notFound("Einheit nicht gefunden.");
        });
    }

    /** Kalenderdatei (.ics) für einen Plan. */
    public record Calendar(String filename, String content) {
    }

    public static Calendar planCalendar(long userId, long planId, String time) {
        ObjectNode plan = PlanRepository.getPlan(userId, planId);
        if (plan == null) throw HttpError.notFound("Plan nicht gefunden.");
        String planTitle = Json.str(plan, "title");
        return new Calendar("trainingsplan-" + plan.get("id").asText() + ".ics", Ics.buildCalendar(planTitle, eventsOf(plan, time)));
    }

    /**
     * Kalender-Abo (F4): alle Einheiten aller aktiven Pläne, ab vier Wochen in der Vergangenheit.
     * Der Kalender des Nutzers fragt die Adresse regelmäßig ab und übernimmt Änderungen.
     */
    public static String subscriptionCalendar(long userId, String time) {
        String from = Dates.addDays(Dates.todayIso(), -28);
        List<Ics.Event> events = new ArrayList<>();
        for (ObjectNode p : PlanRepository.listPlans(userId)) {
            if (!"active".equals(Json.str(p, "status")) || Json.str(p, "endDate").compareTo(from) < 0) continue;
            ObjectNode plan = PlanRepository.getPlan(userId, p.get("id").asLong());
            ArrayNode recent = Json.arr();
            for (JsonNode s : plan.get("sessions")) if (s.get("date").asText().compareTo(from) >= 0) recent.add(s);
            plan.set("sessions", recent);
            events.addAll(eventsOf(plan, time));
        }
        return Ics.buildCalendar("FitTrack Training", events);
    }

    private static List<Ics.Event> eventsOf(ObjectNode plan, String time) {
        String planTitle = Json.str(plan, "title");
        List<Ics.Event> events = new ArrayList<>();
        for (JsonNode s : plan.get("sessions")) {
            String sport = Json.str(s, "sport");
            String sportLabel = Constants.text(Constants.SPORTS, sport);
            String intensityLabel = Constants.label(Constants.INTENSITIES, Json.str(s, "intensity"));
            JsonNode dist = s.get("distanceKm");
            StringBuilder first = new StringBuilder();
            first.append(sportLabel != null ? sportLabel : sport).append(" · ").append(intensityLabel != null ? intensityLabel : "")
                    .append(" · ").append(Js.text(s.get("durationMin"))).append(" min");
            if (Json.truthy(dist)) first.append(" · ca. ").append(Js.text(dist).replaceFirst("\\.", ",")).append(" km");
            List<String> details = new ArrayList<>();
            details.add(first.toString());
            String description = Json.str(s, "description");
            if (description != null && !description.isEmpty()) details.add(description);
            for (JsonNode st : Json.arrOrEmpty(s, "steps")) {
                JsonNode dm = st.get("durationMin");
                details.add("• " + Js.text(st.get("label")) + (Json.truthy(dm) ? " (" + Js.text(dm) + " min)" : ""));
            }
            int weekday = LocalDate.parse(s.get("date").asText()).getDayOfWeek().getValue() - 1;
            JsonNode week = s.get("week");
            details.add(Constants.weekdayLong(weekday) + ", Woche " + (week == null || week.isNull() ? "–" : Js.text(week)) + " · " + planTitle);
            String status = Json.str(s, "status");
            JsonNode duration = s.get("durationMin");
            events.add(new Ics.Event(
                    "fittrack-session-" + s.get("id").asText() + "@fittrack.local",
                    s.get("date").asText(),
                    // Gemeinsame Trainings haben eine feste Uhrzeit, sonst gilt die gewählte Standardzeit
                    Json.str(s, "time") != null && Json.str(s, "time").matches("([01]\\d|2[0-3]):[0-5]\\d") ? Json.str(s, "time") : time,
                    duration != null && duration.isNumber() ? (int) Math.round(duration.doubleValue()) : null,
                    ("done".equals(status) ? "✓ " : "") + Js.text(s.get("title")),
                    String.join("\n", details),
                    sportLabel != null ? sportLabel : "Training"));
        }
        return events;
    }
}
