package de.fittrack.web.servlet;

import de.fittrack.lib.Json;
import de.fittrack.service.CheckinService;
import de.fittrack.service.InsightService;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;

/** Insights: Tages-Check-in (eigene Fragen und Antworten) und die daraus gefundenen Muster. */
@WebServlet(name = "InsightServlet", urlPatterns = {"/api/insights", "/api/insights/*"})
public class InsightServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/insights", r -> InsightService.overview(r.userId(), BodyServlet.dateParam(r)));
        get("/insights/checkin", r -> CheckinService.day(r.userId(), BodyServlet.dateParam(r)));
        put("/insights/checkin", r -> CheckinService.save(r.userId(), r.bodyObject()));
        get("/insights/questions", r -> CheckinService.questionsOverview(r.userId()));
        post("/insights/questions", r -> {
            r.status(201);
            return Json.obj("question", CheckinService.addQuestion(r.userId(), r.bodyObject()));
        });
        put("/insights/questions/order", r -> CheckinService.reorder(r.userId(), r.bodyObject()));
        patch("/insights/questions/:id", r -> Json.obj("question", CheckinService.updateQuestion(r.userId(), r.idParam("id"), r.bodyObject())));
        delete("/insights/questions/:id", r -> {
            CheckinService.deleteQuestion(r.userId(), r.idParam("id"));
            return Json.obj("ok", true);
        });
    }
}
