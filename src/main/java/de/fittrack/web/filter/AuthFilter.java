package de.fittrack.web.filter;

import de.fittrack.lib.HttpError;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Ab hier nur mit Anmeldung (requireAuth im Original).
 * Frei zugänglich sind nur /api/auth/* (Registrierung, Login, …) und die Statusabfrage GET /api/health.
 */
@WebFilter(filterName = "AuthFilter", urlPatterns = "/api/*")
public class AuthFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        String path = ApiServlet.apiPath(req);
        boolean open = path.equals("/auth") || path.startsWith("/auth/") || path.equals("/health");
        if (!open && ApiRequest.userIdOf(req) == null) throw HttpError.unauthorized();
        chain.doFilter(req, res);
    }
}
