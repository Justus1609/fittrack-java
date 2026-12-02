package de.fittrack.web.servlet;

import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.service.CalendarFitService;
import de.fittrack.service.CalendarImportService;
import de.fittrack.domain.Dates;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;

/** Kalender-Import: eigene Kalender verbinden, Trainingszeiten festlegen, Pläne an den Kalender anpassen. */
@WebServlet(name = "CalendarImportServlet", urlPatterns = {"/api/calendar-import", "/api/calendar-import/*"})
public class CalendarImportServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/calendar-import", r -> CalendarImportService.overview(r.userId()));
        post("/calendar-import", r -> {
            r.status(201);
            return CalendarImportService.add(r.userId(), r.bodyObject());
        });
        put("/calendar-import/window", r -> CalendarImportService.setWindow(r.userId(), r.bodyObject()));
        get("/calendar-import/weekdays", r -> CalendarImportService.weekdayHints(r.userId()));
        get("/calendar-import/events", r -> {
            String from = BodyServlet.dateParam(r, "from", "Von");
            String to = Validate.isoDateOpt(r.q("to"), "Bis");
            String until = to != null ? to : Dates.addDays(from, 6);
            if (Dates.diffDays(from, until) > 62 || until.compareTo(from) < 0) throw de.fittrack.lib.HttpError.badRequest("Höchstens zwei Monate auf einmal.");
            com.fasterxml.jackson.databind.node.ArrayNode events = Json.arr();
            for (CalendarImportService.Busy b : CalendarImportService.events(r.userId(), from, until)) events.add(b.json());
            return Json.obj("from", from, "to", until, "events", events);
        });
        post("/calendar-import/fit/:planId", r -> {
            com.fasterxml.jackson.databind.node.ObjectNode body = r.bodyObject();
            Boolean apply = Validate.bool(body.get("apply"), "Übernehmen", true);
            Integer weeks = Validate.integerOpt(body.get("weeks"), "Wochen", 1, 12);
            return CalendarFitService.fit(r.userId(), r.idParam("planId"), weeks == null ? 4 : weeks, apply != null && apply);
        });
        delete("/calendar-import/:id", r -> {
            CalendarImportService.delete(r.userId(), r.idParam("id"));
            return CalendarImportService.overview(r.userId());
        });
    }
}
