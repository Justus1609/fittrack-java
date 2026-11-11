package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.MetricRepository;
import de.fittrack.service.Analytics;
import de.fittrack.service.DashboardService;
import de.fittrack.service.HealthImportService;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;

/** Körperdaten, Apple-Health-Import und Auswertungen (Port von server/routes/body.js). */
@WebServlet(name = "BodyServlet", urlPatterns = {"/api/metrics", "/api/metrics/*", "/api/health/import", "/api/analytics/*", "/api/dashboard"})
public class BodyServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/metrics", this::listMetrics);
        post("/metrics", this::addMetric);
        delete("/metrics/:id", r -> {
            if (!MetricRepository.deleteMetric(r.userId(), r.idParam("id"))) throw HttpError.notFound("Messwert nicht gefunden.");
            return Json.obj("ok", true);
        });
        post("/health/import", this::importHealth);
        get("/analytics/body", r -> {
            int days = Validate.integer(defaultTo(r.q("days"), 90), "Zeitraum", 7, 730);
            return Analytics.bodySummary(r.userId(), dateParam(r), days);
        });
        get("/analytics/energy", r -> {
            String date = dateParam(r);
            int days = Validate.integer(defaultTo(r.q("days"), 14), "Zeitraum", 1, 60);
            return Json.obj("today", Analytics.computeEnergy(r.userId(), date), "history", Analytics.energyHistory(r.userId(), date, days));
        });
        get("/analytics/fitness-age", r -> Analytics.computeFitnessAge(r.userId(), dateParam(r)));
        get("/dashboard", r -> DashboardService.dashboardData(r.userId(), dateParam(r)));
    }

    /** Wie (req.query.x ?? standard): fehlt der Parameter, gilt der Standardwert. */
    static JsonNode defaultTo(JsonNode value, int fallback) {
        return value == null ? IntNode.valueOf(fallback) : value;
    }

    /** Datum aus ?date= oder heute. */
    static String dateParam(ApiRequest r) {
        return dateParam(r, "date", "Datum");
    }

    static String dateParam(ApiRequest r, String name, String label) {
        String d = Validate.isoDateOpt(r.q(name), label);
        return d != null ? d : Dates.todayIso();
    }

    private JsonNode listMetrics(ApiRequest r) {
        String type = Validate.oneOf(r.q("type"), "Typ", Constants.METRIC_TYPES, true);
        String from = Validate.isoDateOpt(r.q("from"), "Von");
        String to = Validate.isoDateOpt(r.q("to"), "Bis");
        return Json.obj("metrics", Json.arr(MetricRepository.listMetrics(r.userId(), type, from, to)));
    }

    private JsonNode addMetric(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String type = Validate.oneOf(body.get("type"), "Messwert", Constants.METRIC_TYPES);
        JsonNode def = Constants.METRIC_TYPES.get(type);
        String date = Validate.isoDate(body.get("date"), "Datum", false, null, Dates.todayIso());
        double value = Validate.number(body.get("value"), def.get("label").asText(), def.get("min").asDouble(), def.get("max").asDouble());
        double rounded = def.get("decimals").asInt() == 0 ? Math.round(value) : Js.round1(value);
        MetricRepository.upsertMetric(r.userId(), date, type, rounded, "manual");
        r.status(201);
        return Json.obj("ok", true);
    }

    /** Nimmt bereits im Browser zusammengefasste Apple-Health-Daten entgegen (in Paketen). */
    private JsonNode importHealth(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        ArrayNode metrics = Validate.array(body.get("metrics"), "Messwerte", 5000, true);
        ArrayNode workouts = Validate.array(body.get("workouts"), "Trainings", 2000, true);
        return Json.obj("result", HealthImportService.importHealthData(r.userId(), metrics, workouts));
    }
}
