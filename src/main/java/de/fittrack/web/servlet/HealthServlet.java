package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.config.BuildInfo;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;

/**
 * Statusabfrage ohne Anmeldung: GET /api/health → {"status":"ok", …}.
 * Zum Prüfen, ob die Anwendung nach dem Deployen läuft, welche Version (Git-Commit, Build-Zeit)
 * aktiv ist und ob die Datenbank erreichbar ist.
 * (POST /api/health/import für Apple Health liegt im BodyServlet.)
 */
@WebServlet(name = "HealthServlet", urlPatterns = "/api/health")
public class HealthServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/health", this::health);
    }

    private JsonNode health(ApiRequest r) {
        boolean dbOk = Database.queryLong("SELECT 1") == 1;
        return Json.obj(
                "status", dbOk ? "ok" : "error",
                "app", "FitTrack",
                "contextPath", r.raw().getContextPath(),
                "database", dbOk ? "ok" : "error",
                "version", BuildInfo.VERSION,
                "commit", BuildInfo.COMMIT,
                "buildTime", BuildInfo.BUILD_TIME,
                "time", Dates.nowIso());
    }
}
