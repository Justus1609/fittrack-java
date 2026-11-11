package de.fittrack.web.filter;

import de.fittrack.repository.SessionRepository;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.Cookies;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Liest das Sitzungs-Cookie und hängt Nutzer-ID und Token an die Anfrage (loadSession im Original). */
@WebFilter(filterName = "SessionFilter", urlPatterns = "/api/*")
public class SessionFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        String token = Cookies.read(req, Cookies.SESSION_COOKIE);
        if (token != null) req.setAttribute(ApiRequest.ATTR_SESSION_TOKEN, token);
        Long userId = SessionRepository.findSessionUserId(token);
        if (userId != null) req.setAttribute(ApiRequest.ATTR_USER_ID, userId);
        chain.doFilter(req, res);
    }
}
