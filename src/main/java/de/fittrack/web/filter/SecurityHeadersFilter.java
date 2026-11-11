package de.fittrack.web.filter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Sicherheits-Header für alle Antworten – dieselben, die helmet() im Original setzt.
 *
 * Content-Security-Policy: nur eigene Skripte (keine Inline-Skripte), Web Worker nur von der eigenen
 * Herkunft, keine Einbettung in fremde Seiten. "upgrade-insecure-requests" fehlt bewusst (lokal ohne HTTPS).
 */
@WebFilter(filterName = "SecurityHeadersFilter", urlPatterns = "/*")
public class SecurityHeadersFilter extends HttpFilter {

    private static final long serialVersionUID = 1L;

    static final String CSP = String.join(";",
            "default-src 'self'",
            "base-uri 'self'",
            "font-src 'self' https: data:",
            "form-action 'self'",
            "frame-ancestors 'self'",
            "img-src 'self' data:",
            "object-src 'none'",
            "script-src 'self'",
            "script-src-attr 'none'",
            "style-src 'self' https: 'unsafe-inline'",
            "worker-src 'self'");

    /**
     * Welche Geräte-Funktionen die Seite nutzen darf (Verbesserung 34): Kamera für den Barcode-Scanner (F1),
     * Mikrofon für die Spracheingabe im Tagebuch (F2), alles andere ist aus.
     */
    static final String PERMISSIONS = String.join(", ",
            "camera=(self)", "microphone=(self)", "geolocation=()", "payment=()", "usb=()", "serial=()", "bluetooth=()",
            "magnetometer=()", "gyroscope=()", "accelerometer=()", "browsing-topics=()");

    @Override
    protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
        res.setHeader("Content-Security-Policy", CSP);
        res.setHeader("Cross-Origin-Opener-Policy", "same-origin");
        res.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        res.setHeader("Origin-Agent-Cluster", "?1");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Permissions-Policy", PERMISSIONS);
        res.setHeader("X-DNS-Prefetch-Control", "off");
        res.setHeader("X-Download-Options", "noopen");
        res.setHeader("X-Frame-Options", "SAMEORIGIN");
        res.setHeader("X-Permitted-Cross-Domain-Policies", "none");
        res.setHeader("X-XSS-Protection", "0");
        chain.doFilter(req, res);
    }
}
