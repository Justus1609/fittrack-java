package de.fittrack.web.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.service.ai.StreamSignal;

import javax.servlet.ServletOutputStream;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Streaming-Antworten im NDJSON-Format: eine JSON-Zeile pro Ereignis (Port von server/lib/ndjson.js).
 * Genutzt für KI-Funktionen, die länger dauern (Fortschritt live, keine Timeouts).
 *
 * Wichtig: Alle Prüfungen (Anmeldung, Freigabe, Limits) passieren VOR open().
 * Danach ist der HTTP-Status gesendet; Fehler kommen als { type: 'error' }-Zeile.
 *
 * Unterschied zu Node: Ein Servlet merkt erst beim Schreiben, dass der Browser die Verbindung
 * geschlossen hat. Deshalb wird während langer Pausen alle 5 Sekunden eine Leerzeile geschickt
 * (das Frontend ignoriert Leerzeilen). Schlägt das Schreiben fehl, wird abgebrochen.
 */
public final class NdjsonStream implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(NdjsonStream.class.getName());
    private static final long HEARTBEAT_MS = 5000;
    private static final ScheduledExecutorService HEARTBEATS = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "fittrack-ndjson-heartbeat");
        t.setDaemon(true);
        return t;
    });

    private final HttpServletResponse res;
    private final ServletOutputStream out;
    private final StreamSignal signal = new StreamSignal();
    private final ScheduledFuture<?> heartbeat;
    private volatile long lastWrite = System.currentTimeMillis();
    private boolean ended;

    private NdjsonStream(HttpServletResponse res) throws IOException {
        this.res = res;
        res.setStatus(200);
        res.setContentType("application/x-ndjson");
        res.setCharacterEncoding("UTF-8");
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("X-Accel-Buffering", "no");
        this.out = res.getOutputStream();
        res.flushBuffer(); // Header sofort senden
        this.heartbeat = HEARTBEATS.scheduleAtFixedRate(this::beat, HEARTBEAT_MS, HEARTBEAT_MS, TimeUnit.MILLISECONDS);
    }

    public static NdjsonStream open(ApiRequest r) throws IOException {
        return new NdjsonStream(r.response());
    }

    /** Beim Herunterfahren der Anwendung: Hintergrund-Thread beenden (sonst meldet Tomcat ein Leck). */
    public static void shutdown() {
        HEARTBEATS.shutdownNow();
    }

    public StreamSignal signal() {
        return signal;
    }

    private void beat() {
        if (System.currentTimeMillis() - lastWrite >= HEARTBEAT_MS) write("\n");
    }

    private synchronized void write(String text) {
        if (ended || signal.aborted()) return;
        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            lastWrite = System.currentTimeMillis();
        } catch (IOException | IllegalStateException e) {
            // Browser hat die Verbindung geschlossen → laufende KI-Anfragen stoppen (spart Tokens)
            signal.abort();
        }
    }

    public void send(JsonNode event) {
        write(Json.stringify(event) + "\n");
    }

    public void fail(Throwable err) {
        if (signal.aborted()) return;
        if (!(err instanceof HttpError)) LOG.log(Level.SEVERE, "[Stream]", err);
        ObjectNode event = Json.obj("type", "error");
        if (err instanceof HttpError e) {
            event.put("status", e.status());
            event.put("message", e.getMessage());
            if (e.details() != null) event.set("details", e.details());
        } else {
            event.put("status", 500);
            event.put("message", "Interner Serverfehler.");
        }
        send(event);
    }

    public synchronized void end() {
        if (ended) return;
        ended = true;
        heartbeat.cancel(false);
        try {
            out.flush();
        } catch (IOException ignored) {
            // Verbindung schon geschlossen
        }
    }

    @Override
    public void close() {
        end();
    }

    HttpServletResponse response() {
        return res;
    }
}
