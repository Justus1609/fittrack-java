package de.fittrack.web.support;

import java.io.IOException;
import java.util.Locale;

/**
 * Erkennt Verbindungsabbrüche durch den Client (Tab geschlossen, Abbrechen-Knopf, Netzwerkwechsel).
 * Die sind normal und werden nur auf Stufe FINE geloggt statt als SEVERE mit Stacktrace (Verbesserung 24).
 */
public final class ClientAbort {

    private ClientAbort() {
    }

    public static boolean is(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            // org.apache.catalina.connector.ClientAbortException (ohne Abhängigkeit zu Tomcat-Klassen)
            if (t.getClass().getSimpleName().equals("ClientAbortException")) return true;
            if (t instanceof IOException && t.getMessage() != null) {
                String m = t.getMessage().toLowerCase(Locale.ROOT);
                if (m.contains("broken pipe") || m.contains("connection reset") || m.contains("connection abort")) return true;
            }
            if (t.getCause() == t) break;
        }
        return false;
    }
}
