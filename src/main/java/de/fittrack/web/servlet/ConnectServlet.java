package de.fittrack.web.servlet;

import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.service.ConnectService;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;

/** Connect: Freunde per Einladungslink, Freigaben, geteilte Daten und gemeinsame Trainings. */
@WebServlet(name = "ConnectServlet", urlPatterns = {"/api/connect", "/api/connect/*"})
public class ConnectServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/connect", r -> ConnectService.overview(r.userId()));
        post("/connect/invite", r -> {
            r.status(201);
            return ConnectService.createInvite(r.userId());
        });
        delete("/connect/invite", r -> {
            ConnectService.revokeInvite(r.userId());
            return Json.obj("ok", true);
        });
        get("/connect/invite/:code", r -> ConnectService.previewInvite(r.userId(), r.param("code")));
        post("/connect/invite/:code/accept", r -> {
            r.status(201);
            return ConnectService.acceptInvite(r.userId(), r.param("code"), r.bodyObject());
        });
        get("/connect/friends/:id", r -> ConnectService.friendView(r.userId(), r.idParam("id")));
        put("/connect/friends/:id/share", r -> ConnectService.setShare(r.userId(), r.idParam("id"), r.bodyObject()));
        delete("/connect/friends/:id", r -> {
            ConnectService.disconnect(r.userId(), r.idParam("id"));
            return Json.obj("ok", true);
        });
        get("/connect/friends/:id/suggestions", r -> ConnectService.suggestions(r.userId(), r.idParam("id"),
                Validate.oneOf(r.q("sport") == null ? Json.node("run") : r.q("sport"), "Sportart", de.fittrack.domain.Constants.SPORTS)));
        post("/connect/joint", r -> {
            r.status(201);
            return Json.obj("joint", ConnectService.invite(r.userId(), r.bodyObject()));
        });
        post("/connect/joint/:id/accept", r -> Json.obj("joint", ConnectService.respond(r.userId(), r.idParam("id"), true)));
        post("/connect/joint/:id/decline", r -> Json.obj("joint", ConnectService.respond(r.userId(), r.idParam("id"), false)));
        post("/connect/joint/:id/cancel", r -> Json.obj("joint", ConnectService.cancel(r.userId(), r.idParam("id"))));
    }
}
