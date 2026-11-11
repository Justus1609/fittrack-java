package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.HttpError;
import de.fittrack.repository.User;
import de.fittrack.service.CalendarService;
import de.fittrack.service.TrainingService;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;
import java.nio.charset.StandardCharsets;

/**
 * Kalender-Abo (Erweiterung F4): GET /api/calendar/&lt;token&gt;.ics liefert alle Einheiten der aktiven Pläne.
 *
 * Kalender-Apps schicken kein Cookie mit; die Anmeldung ist das geheime Token in der Adresse (256 Bit Zufall,
 * in der Datenbank nur als HMAC). Deshalb ist der Pfad im AuthFilter freigegeben. Ungültige Tokens bekommen
 * dieselbe Antwort wie abgeschaltete Abos (404), damit sich gültige nicht erraten lassen.
 */
@WebServlet(name = "CalendarFeedServlet", urlPatterns = "/api/calendar/*")
public class CalendarFeedServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/calendar/:file", this::feed);
    }

    private JsonNode feed(ApiRequest r) throws Exception {
        String file = r.param("file");
        String token = file.endsWith(".ics") ? file.substring(0, file.length() - 4) : file;
        User user = CalendarService.userForToken(token);
        if (user == null) throw HttpError.notFound("Dieses Kalender-Abo gibt es nicht (mehr).");
        String time = r.query("time");
        if (time != null && !time.matches("^([01]\\d|2[0-3]):[0-5]\\d$")) time = null;
        byte[] bytes = TrainingService.subscriptionCalendar(user.id(), time).getBytes(StandardCharsets.UTF_8);
        r.response().setContentType("text/calendar");
        r.response().setCharacterEncoding("UTF-8");
        r.response().setHeader("Content-Disposition", "inline; filename=\"fittrack.ics\"");
        r.response().setContentLength(bytes.length);
        r.response().getOutputStream().write(bytes);
        return null;
    }
}
