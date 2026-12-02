package de.fittrack.web.servlet;

import de.fittrack.service.telegram.TelegramService;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;

/**
 * Essensplan per Telegram: Einstellungen (Ein/Aus, Essenszeiten), Verbinden und Trennen, Testnachricht.
 * Den Bot selbst richtet der Betreiber einmal ein (TELEGRAM_BOT_TOKEN in fittrack.properties).
 */
@WebServlet(name = "TelegramServlet", urlPatterns = "/api/telegram/*")
public class TelegramServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/telegram", r -> TelegramService.status(r.userId()));
        put("/telegram", r -> TelegramService.save(r.userId(), r.bodyObject()));
        post("/telegram/link", r -> TelegramService.startLink(r.userId()));
        post("/telegram/link/check", r -> TelegramService.checkLink(r.userId()));
        delete("/telegram/link", r -> TelegramService.disconnect(r.userId()));
        post("/telegram/test", r -> TelegramService.sendTest(r.userId()));
    }
}
