package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.UserRepository;
import de.fittrack.repository.WorkoutRepository;
import de.fittrack.service.AiAccess;
import de.fittrack.service.PlanWeatherService;
import de.fittrack.service.StrengthService;
import de.fittrack.service.TrainingService;
import de.fittrack.service.ai.AiProviders;
import de.fittrack.service.ai.TrainingGenerator;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;
import de.fittrack.web.support.NdjsonStream;

import javax.servlet.annotation.WebServlet;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Trainingspläne, Einheiten, absolvierte Trainings und Kalender-Export (Port von server/routes/training.js). */
@WebServlet(name = "TrainingServlet", urlPatterns = "/api/training/*")
public class TrainingServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/training/meta", r -> Json.obj(
                "goals", Constants.copyOf(Constants.TRAINING_GOALS),
                "levels", Constants.copyOf(Constants.LEVELS),
                "defaultDays", TrainingGenerator.defaultDaysJson(),
                "nextMonday", TrainingGenerator.planStartMonday(Dates.todayIso()),
                "ai", AiProviders.aiInfo(UserRepository.findById(r.userId()))));
        get("/training/plans", r -> Json.obj("plans", Json.arr(PlanRepository.listPlans(r.userId()))));
        post("/training/plans/generate", this::generate);
        post("/training/plans/:id/replan", this::replan);
        // Wetter jetzt prüfen (sonst automatisch alle paar Stunden)
        post("/training/plans/:id/weather", r -> {
            long id = r.idParam("id");
            PlanWeatherService.Result result = PlanWeatherService.refresh(r.userId(), id, Dates.todayIso());
            if (result == null) throw HttpError.badRequest("Dieser Plan ist für drinnen angelegt; das Wetter spielt keine Rolle.");
            ArrayNode changes = Json.arr();
            for (PlanWeatherService.Change c : result.changes()) changes.add(Json.obj("sessionId", c.sessionId(), "type", c.type(), "text", c.text()));
            return Json.obj("plan", PlanRepository.getPlan(r.userId(), id), "changes", changes);
        });
        post("/training/plans", this::createPlan);
        get("/training/plans/:id", r -> {
            ObjectNode plan = PlanRepository.getPlan(r.userId(), r.idParam("id"));
            if (plan == null) throw HttpError.notFound("Plan nicht gefunden.");
            return Json.obj("plan", plan);
        });
        patch("/training/plans/:id", this::updatePlan);
        delete("/training/plans/:id", r -> {
            if (!PlanRepository.deletePlan(r.userId(), r.idParam("id"))) throw HttpError.notFound("Plan nicht gefunden.");
            return Json.obj("ok", true);
        });
        get("/training/plans/:id/calendar.ics", this::calendar);
        post("/training/plans/:id/sessions", r -> {
            ObjectNode session = parseSession(r.bodyObject(), false);
            r.status(201);
            return Json.obj("session", TrainingService.addManualSession(r.userId(), r.idParam("id"), session));
        });
        patch("/training/sessions/:id", this::updateSession);
        delete("/training/sessions/:id", r -> {
            TrainingService.deleteSession(r.userId(), r.idParam("id"));
            return Json.obj("ok", true);
        });
        get("/training/sessions", r -> {
            String from = Validate.isoDate(r.q("from"), "Von");
            String to = Validate.date(r.q("to"), "Bis").notBefore(from).get();
            return Json.obj("sessions", Json.arr(PlanRepository.sessionsInRange(r.userId(), from, to)));
        });
        get("/training/workouts", r -> {
            String from = Validate.isoDateOpt(r.q("from"), "Von");
            String to = Validate.isoDateOpt(r.q("to"), "Bis");
            return Json.obj("workouts", Json.arr(WorkoutRepository.listWorkouts(r.userId(), from, to)));
        });
        post("/training/workouts", this::createWorkout);
        // Krafttraining: Fortschritt je Übung und „letztes Mal“ als Vorgabe
        get("/training/strength", r -> StrengthService.overview(r.userId()));
        delete("/training/workouts/:id", r -> {
            if (!WorkoutRepository.deleteWorkout(r.userId(), r.idParam("id"))) throw HttpError.notFound("Training nicht gefunden.");
            return Json.obj("ok", true);
        });
    }

    private JsonNode generate(ApiRequest r) throws Exception {
        ObjectNode body = r.bodyObject();
        String goal = Validate.oneOf(body.get("goal"), "Ziel", Constants.TRAINING_GOALS);
        String level = Validate.oneOf(body.get("level"), "Niveau", Constants.LEVELS);
        String startDate = Validate.date(body.get("startDate"), "Start").notBefore(Dates.addDays(Dates.todayIso(), -7)).get();
        String eventDate = Validate.isoDateOpt(body.get("eventDate"), "Wettkampftag");
        Integer weeks = Validate.integerOpt(body.get("weeks"), "Dauer", 4, 30);
        String environment = Validate.oneOf(body.get("environment"), "Trainingsort", Constants.TRAINING_PLACES, true);
        if (Json.truthy(body.get("location"))) PlanWeatherService.saveLocation(r.userId(), PlanWeatherService.parsePlace(body.get("location")));
        List<Integer> days = new ArrayList<>();
        for (JsonNode d : Validate.array(body.get("days"), "Trainingstage", 7, false)) days.add(Validate.integer(d, "Trainingstag", 0, 6));
        List<Integer> uniqueDays = new ArrayList<>(new LinkedHashSet<>(days));
        if (uniqueDays.size() < 3 || uniqueDays.size() > 6) {
            throw HttpError.badRequest("Bitte wähle 3 bis 6 Trainingstage (mindestens ein Ruhetag pro Woche).");
        }
        // Individuell: frei gewählte Sportarten, optional eine eigene Sportart und ein Wunsch für die KI
        de.fittrack.service.ai.PlanProvider.Mix mix = null;
        if ("mix".equals(Constants.TRAINING_GOALS.get(goal).get("family").asText())) {
            List<String> sports = new ArrayList<>();
            for (JsonNode sp : Validate.array(body.get("sports"), "Sportarten", 6, true)) {
                String key = Validate.oneOf(sp, "Sportart", de.fittrack.service.ai.PlanProvider.Mix.ORDER);
                if (!sports.contains(key)) sports.add(key);
            }
            String other = Validate.textOpt(body.get("other"), "Andere Sportart", 40);
            String wish = Validate.textOpt(body.get("wish"), "Wunsch", 300);
            if (sports.isEmpty() && other == null) throw HttpError.badRequest("Wähle mindestens eine Sportart für deinen individuellen Plan.");
            if (sports.equals(List.of("mobility")) && other == null) throw HttpError.badRequest("Nur Mobilität ist kein Trainingsplan – wähle noch eine Sportart dazu.");
            mix = new de.fittrack.service.ai.PlanProvider.Mix(sports, other, wish);
        }
        TrainingService.GenerateInput input = new TrainingService.GenerateInput(goal, level, startDate, eventDate, weeks, uniqueDays, environment, mix);
        TrainingService.resolvePlanRange(goal, startDate, eventDate, weeks); // Zeitraum-Fehler als normaler 400er, bevor der Stream startet
        AiAccess.checkDailyLimit(r.userId());

        // Antwort als Stream: Fortschritt live, keine Timeouts bei langen KI-Antworten
        try (NdjsonStream stream = NdjsonStream.open(r)) {
            try {
                ObjectNode plan = TrainingService.generatePlan(r.userId(), input, p -> {
                    ObjectNode event = Json.obj("type", "progress");
                    event.setAll(p);
                    stream.send(event);
                }, stream.signal());
                stream.send(Json.obj("type", "result", "plan", plan));
            } catch (Exception e) {
                stream.fail(e);
            }
        }
        return null;
    }

    /** Plan an den aktuellen Stand anpassen (F5), als Stream wie die Generierung. */
    private JsonNode replan(ApiRequest r) throws Exception {
        long planId = r.idParam("id");
        String today = Dates.todayIso();
        ObjectNode plan = PlanRepository.getPlan(r.userId(), planId);
        if (plan == null) throw HttpError.notFound("Plan nicht gefunden.");
        // Fehler im Zeitraum oder Plan-Typ als normaler 400er, bevor der Stream startet
        TrainingService.GenerateInput input = TrainingService.replanInput(plan, today);
        TrainingService.resolvePlanRange(input.goal(), input.startDate(), input.eventDate(), input.weeks());
        AiAccess.checkDailyLimit(r.userId());
        try (NdjsonStream stream = NdjsonStream.open(r)) {
            try {
                ObjectNode result = TrainingService.replanPlan(r.userId(), planId, today, p -> {
                    ObjectNode event = Json.obj("type", "progress");
                    event.setAll(p);
                    stream.send(event);
                }, stream.signal());
                stream.send(Json.obj("type", "result", "plan", result));
            } catch (Exception e) {
                stream.fail(e);
            }
        }
        return null;
    }

    private JsonNode createPlan(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String title = Validate.text(body.get("title"), "Titel", 100);
        String description = Validate.textOpt(body.get("description"), "Beschreibung", 1000);
        String startDate = Validate.isoDate(body.get("startDate"), "Start");
        String endDate = Validate.date(body.get("endDate"), "Ende").notBefore(startDate).get();
        String eventDate = Validate.isoDateOpt(body.get("eventDate"), "Wettkampftag");
        r.status(201);
        return Json.obj("plan", TrainingService.createManualPlan(r.userId(), title, description, startDate, endDate, eventDate));
    }

    private JsonNode updatePlan(ApiRequest r) {
        long id = r.idParam("id");
        ObjectNode body = r.bodyObject();
        String status = Validate.oneOf(body.get("status"), "Status", List.of("active", "archived"), true);
        ObjectNode data = Json.obj();
        String title = Validate.textOpt(body.get("title"), "Titel", 100);
        if (title != null && !title.isEmpty()) data.put("title", title);
        String summary = Validate.textOpt(body.get("summary"), "Beschreibung", 1000);
        if (summary != null) data.put("summary", summary);
        String environment = Validate.oneOf(body.get("environment"), "Trainingsort", Constants.TRAINING_PLACES, true);
        if (environment != null) {
            ObjectNode plan = PlanRepository.getPlan(r.userId(), id);
            if (plan == null) throw HttpError.notFound("Plan nicht gefunden.");
            TrainingService.changeEnvironment(r.userId(), plan, environment);
            ObjectNode params = plan.get("params") instanceof ObjectNode o ? o.deepCopy() : Json.obj();
            data.set("params", params.put("environment", environment));
        }
        if (!PlanRepository.updatePlan(r.userId(), id, status, data)) throw HttpError.notFound("Plan nicht gefunden.");
        if (environment != null && !environment.equals("indoor")) PlanWeatherService.refreshQuietly(r.userId(), id, Dates.todayIso());
        return Json.obj("plan", PlanRepository.getPlan(r.userId(), id));
    }

    private JsonNode calendar(ApiRequest r) throws Exception {
        String time = r.query("time");
        if (time != null && time.isEmpty()) time = null;
        if (time != null && !time.matches("^([01]\\d|2[0-3]):[0-5]\\d$")) throw HttpError.badRequest("Uhrzeit bitte als HH:MM angeben.");
        TrainingService.Calendar cal = TrainingService.planCalendar(r.userId(), r.idParam("id"), time);
        byte[] bytes = cal.content().getBytes(StandardCharsets.UTF_8);
        r.response().setContentType("text/calendar");
        r.response().setCharacterEncoding("UTF-8");
        r.response().setHeader("Content-Disposition", "attachment; filename=\"" + cal.filename() + "\"");
        r.response().setContentLength(bytes.length);
        r.response().getOutputStream().write(bytes);
        return null;
    }

    /** Prüft die Felder einer Einheit; partial = nur vorhandene Felder (beim Ändern). */
    static ObjectNode parseSession(JsonNode body, boolean partial) {
        ObjectNode s = Json.obj();
        String date = Validate.date(body.get("date"), "Datum").optional(partial).get();
        if (date != null) s.put("date", date);
        String sport = Validate.oneOf(body.get("sport"), "Sportart", Constants.SPORTS, partial);
        if (sport != null) s.put("sport", sport);
        String title = Validate.text(body.get("title"), "Titel").length(1, 100).optional(partial).get();
        if (title != null) s.put("title", title);
        Double durationMin = Validate.num(body.get("durationMin"), "Dauer").between(5, 600).integer().optional(partial).get();
        if (durationMin != null) s.set("durationMin", Json.num(durationMin));
        Double distanceKm = Validate.numberOpt(body.get("distanceKm"), "Distanz", 0, 400);
        JsonNode rawDistance = body.get("distanceKm");
        if (distanceKm != null) s.set("distanceKm", Json.num(distanceKm));
        else if (rawDistance != null && rawDistance.isNull()) s.putNull("distanceKm");
        String intensity = Validate.oneOf(body.get("intensity"), "Intensität", Constants.INTENSITIES, partial);
        if (intensity != null) s.put("intensity", intensity);
        String description = Validate.textOpt(body.get("description"), "Beschreibung", 1000);
        if (description != null) s.put("description", description);
        String place = Validate.oneOf(body.get("place"), "Ort", List.of("indoor", "outdoor"), true);
        if (place != null) s.put("place", place);
        return s;
    }

    private JsonNode updateSession(ApiRequest r) {
        long id = r.idParam("id");
        ObjectNode body = r.bodyObject();
        String status = Validate.oneOf(body.get("status"), "Status", Constants.SESSION_STATUS, true);
        ObjectNode session = null;
        if (status != null) {
            ObjectNode actual = Json.obj();
            JsonNode a = body.get("actual");
            if (Json.truthy(a)) {
                actual.set("durationMin", Json.node(Validate.num(a.get("durationMin"), "Tatsächliche Dauer").between(1, 600).integer().optional().get()));
                actual.set("distanceKm", Json.node(Validate.numberOpt(a.get("distanceKm"), "Tatsächliche Distanz", 0, 400)));
                actual.set("feeling", Json.node(Validate.num(a.get("feeling"), "Gefühl").between(1, 5).integer().optional().get()));
                actual.set("notes", Json.node(Validate.textOpt(a.get("notes"), "Notiz", 500)));
                ArrayNode exercises = StrengthService.parseExercises(a.get("exercises"));
                if (!exercises.isEmpty()) actual.set("exercises", exercises);
            }
            session = TrainingService.setSessionStatus(r.userId(), id, status, actual);
        }
        ObjectNode patch = parseSession(body, true);
        ObjectNode before = patch.has("date") || patch.has("place") ? PlanRepository.getSession(r.userId(), id) : null;
        if (before != null && (changed(patch, before, "date") || changed(patch, before, "place"))) {
            // Von Hand verschoben oder Ort gewählt: das Wetter ändert diese Einheit nicht mehr automatisch
            patch.put("weatherLocked", true);
            patch.put("placeAuto", false);
            patch.putNull("weatherNote");
        }
        if (!patch.isEmpty()) session = TrainingService.updateSessionDetails(r.userId(), id, patch);
        if (session == null) throw HttpError.badRequest("Keine Änderung angegeben.");
        return Json.obj("session", session);
    }

    private static boolean changed(ObjectNode patch, ObjectNode before, String field) {
        return patch.has(field) && !patch.get(field).asText().equals(Json.str(before, field) == null ? "" : Json.str(before, field));
    }

    private JsonNode createWorkout(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        JsonNode intensityValue = body.get("intensity");
        if (intensityValue == null || intensityValue.isNull()) intensityValue = TextNode.valueOf("mittel");
        String date = Validate.date(body.get("date"), "Datum").notAfter(Dates.todayIso()).get();
        String sport = Validate.oneOf(body.get("sport"), "Sportart", Constants.SPORTS);
        ObjectNode workout = Json.obj(
                "date", date,
                "sport", sport,
                "source", "manual",
                "title", Validate.textOpt(body.get("title"), "Titel", 100),
                "durationMin", Validate.integer(body.get("durationMin"), "Dauer", 1, 1440),
                "distanceKm", Validate.numberOpt(body.get("distanceKm"), "Distanz", 0, 400),
                "intensity", Validate.oneOf(intensityValue, "Intensität", Constants.INTENSITIES),
                "kcal", Validate.integerOpt(body.get("kcal"), "Kalorien", 0, 10000),
                "notes", Validate.textOpt(body.get("notes"), "Notiz", 500));
        if (workout.get("title").isNull()) workout.put("title", Constants.SPORTS.get(sport).asText());
        ArrayNode exercises = StrengthService.parseExercises(body.get("exercises"));
        if (!exercises.isEmpty()) {
            if (!sport.equals("strength")) throw HttpError.badRequest("Übungen mit Sätzen gibt es nur beim Krafttraining.");
            workout.set("exercises", exercises);
        }
        Long id = WorkoutRepository.createWorkout(r.userId(), workout);
        r.status(201);
        return Json.obj("id", id);
    }
}
