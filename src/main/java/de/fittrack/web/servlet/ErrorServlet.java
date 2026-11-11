package de.fittrack.web.servlet;

import de.fittrack.lib.HttpError;
import de.fittrack.web.support.ApiResponses;

import javax.servlet.RequestDispatcher;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Standard-Fehlerseite für alles, was nicht schon die API selbst beantwortet (Verbesserungen 5 und 33).
 *
 * In web.xml als &lt;error-page&gt; ohne Code eingetragen: Sie fängt alle Statuscodes und auch Errors wie
 * OutOfMemoryError ab, die sonst auf Tomcats Fehlerseite landen und dort die Server-Version zeigen.
 * Anfragen an /api/... bekommen JSON wie jede andere API-Antwort, alle anderen eine schlichte HTML-Seite.
 * Die Seite antwortet auf jede HTTP-Methode (auch DELETE auf eine CSS-Datei), ohne Details preiszugeben.
 */
@WebServlet(name = "ErrorServlet", urlPatterns = "/error")
public class ErrorServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = Logger.getLogger(ErrorServlet.class.getName());

    static String messageFor(int status) {
        return switch (status) {
            case 400 -> "Die Anfrage ist ungültig.";
            case 401 -> "Bitte melde dich an.";
            case 403 -> "Zugriff verweigert.";
            case 404 -> "Diese Seite gibt es nicht.";
            case 405 -> "Diese Aktion ist hier nicht erlaubt.";
            case 413 -> "Die Anfrage ist zu groß.";
            case 503 -> "Der Server ist gerade ausgelastet. Bitte versuche es gleich noch einmal.";
            default -> status >= 500 ? "Interner Serverfehler." : "Die Anfrage konnte nicht bearbeitet werden.";
        };
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Object code = req.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int status = code instanceof Integer i ? i : 500;
        Object uriAttr = req.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        String uri = uriAttr instanceof String s ? s : req.getRequestURI();
        Object exception = req.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
        if (exception instanceof Throwable t) {
            LOG.log(Level.SEVERE, "[Fehler] " + req.getMethod() + " " + uri, t);
            if (status < 500) status = 500;
        }
        if (res.isCommitted()) return;
        res.resetBuffer();
        res.setHeader("Cache-Control", "no-store");

        String api = req.getContextPath() + "/api";
        if (uri.equals(api) || uri.startsWith(api + "/")) {
            ApiResponses.error(res, new HttpError(status, messageFor(status)));
            return;
        }
        res.setStatus(status);
        res.setContentType("text/html");
        res.setCharacterEncoding("UTF-8");
        String home = req.getContextPath() + "/";
        String html = "<!doctype html><html lang=\"de\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>FitTrack – " + status + "</title><style>body{font:16px/1.5 system-ui,sans-serif;margin:0;min-height:100vh;display:grid;"
                + "place-items:center;background:#f9f9f7;color:#1a1a1a}@media(prefers-color-scheme:dark){body{background:#0d0d0d;color:#eee}}"
                + "main{text-align:center;padding:24px}h1{font-size:56px;margin:0}a{color:inherit}</style></head><body><main>"
                + "<h1>" + status + "</h1><p>" + messageFor(status) + "</p><p><a href=\"" + home + "\">Zur Startseite</a></p></main></body></html>";
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        res.setContentLength(bytes.length);
        res.getOutputStream().write(bytes);
    }
}
