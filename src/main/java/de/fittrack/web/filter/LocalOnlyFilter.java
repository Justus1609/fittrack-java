package de.fittrack.web.filter;

import de.fittrack.config.AppConfig;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Nur Anfragen von diesem Rechner annehmen.
 *
 * Das Original lauscht nur auf 127.0.0.1. Tomcat lauscht standardmäßig auf allen Netzwerkschnittstellen,
 * dann wäre FitTrack z. B. im WLAN erreichbar. Dieser Filter lehnt deshalb fremde Rechner ab.
 * Abschalten mit LOCAL_ONLY=false (z. B. hinter einem Reverse Proxy mit HTTPS).
 */
@WebFilter(filterName = "LocalOnlyFilter", urlPatterns = "/*")
public class LocalOnlyFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        if (AppConfig.get().localOnly && !isLoopback(req.getRemoteAddr())) {
            res.setStatus(403);
            res.setContentType("text/plain");
            res.setCharacterEncoding("UTF-8");
            res.getWriter().write("FitTrack ist nur von diesem Rechner aus erreichbar.");
            return;
        }
        chain.doFilter(req, res);
    }

    static boolean isLoopback(String address) {
        if (address == null) return false;
        try {
            // Nur IP-Literale auswerten, keine Namensauflösung
            if (!address.matches("[0-9a-fA-F:.%]+")) return false;
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
