package de.fittrack.web.filter;

import de.fittrack.lib.HttpError;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.web.support.ApiRequest;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Nur für Admins (Rolle wird bei jeder Anfrage frisch aus der Datenbank gelesen). */
@WebFilter(filterName = "AdminFilter", urlPatterns = "/api/admin/*")
public class AdminFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        Long userId = ApiRequest.userIdOf(req);
        User user = userId == null ? null : UserRepository.findById(userId);
        if (user == null || !user.isAdmin()) throw HttpError.forbidden("Nur für Admins.");
        chain.doFilter(req, res);
    }
}
