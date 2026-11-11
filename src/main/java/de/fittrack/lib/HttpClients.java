package de.fittrack.lib;

import java.net.http.HttpClient;
import java.util.logging.Logger;

/**
 * Freigeben von java.net.http.HttpClient beim Herunterfahren (Verbesserung 20).
 *
 * Ab Java 21 ist HttpClient AutoCloseable; close() beendet den SelectorManager-Thread sofort.
 * Unter Java 17 gibt es kein close(): Dann wird nur die Referenz verworfen und der Thread endet,
 * sobald die Garbage Collection den Client entfernt. Kompiliert wird für Java 17, deshalb die
 * Prüfung zur Laufzeit statt eines direkten Aufrufs.
 */
public final class HttpClients {

    private static final Logger LOG = Logger.getLogger(HttpClients.class.getName());

    private HttpClients() {
    }

    public static void close(HttpClient client) {
        if (client == null) return;
        if (client instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                LOG.fine("[HTTP] Client ließ sich nicht schließen: " + e.getMessage());
            }
        }
    }
}
