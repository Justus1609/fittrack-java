package de.fittrack.web.servlet;

import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;

/**
 * Alle übrigen /api/…-Pfade: ohne Anmeldung 401 (AuthFilter), sonst 404 „Unbekannter API-Endpunkt.“
 * (Die Antwort erzeugt ApiServlet, wenn keine Route passt.)
 */
@WebServlet(name = "ApiNotFoundServlet", urlPatterns = "/api/*")
public class ApiNotFoundServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;
}
