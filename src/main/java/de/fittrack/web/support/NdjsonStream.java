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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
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
 *
 * Nebenläufigkeit: Der Taktgeber ist ein einziger Thread für alle Streams und schreibt nie selbst.
 * Schreibvorgänge sind pro Stream über ein Lock geordnet; wartet ein Schreibvorgang länger als 30 Sekunden
 * auf das Lock (Client liest nicht mehr), wird nur dieser Stream abgebrochen.
 */
public final class NdjsonStream implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(NdjsonStream.class.getName());
    /** Abstand der Leerzeilen; nur Tests setzen einen kürzeren Wert. */
    static volatile long heartbeatMs = 5000;
    /** So lange wartet ein Schreibvorgang auf einen anderen, bevor der Stream als hängend abgebrochen wird. */
    static final long WRITE_LOCK_TIMEOUT_MS = 30_000;
    /** Taktgeber für alle Streams. Er schreibt nie selbst, damit ein hängender Client die anderen nicht aufhält. */
    private static final ScheduledExecutorService HEARTBEATS = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "fittrack-ndjson-heartbeat");
        t.setDaemon(true);
        return t;
    });
    /** Hier laufen die eigentlichen Leerzeilen-Schreibvorgänge (pro Stream höchstens einer gleichzeitig). */
    private static final ExecutorService HEARTBEAT_WRITERS = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "fittrack-ndjson-heartbeat-writer");
        t.setDaemon(true);
        return t;
    });

    private final ServletOutputStream out;
    private final StreamSignal signal = new StreamSignal();
    private final ScheduledFuture<?> heartbeat;
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicBoolean beating = new AtomicBoolean();
    private volatile long lastWrite = System.currentTimeMillis();
    private volatile boolean ended;

    private NdjsonStream(HttpServletResponse res) throws IOException {
        res.setStatus(200);
        res.setContentType("application/x-ndjson");
        res.setCharacterEncoding("UTF-8");
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("X-Accel-Buffering", "no");
        this.out = res.getOutputStream();
        res.flushBuffer(); // Header sofort senden
        long interval = heartbeatMs;
        this.heartbeat = HEARTBEATS.scheduleAtFixedRate(this::beat, interval, interval, TimeUnit.MILLISECONDS);
    }

    public static NdjsonStream open(ApiRequest r) throws IOException {
        return new NdjsonStream(r.response());
    }

    /** Für Tests: Stream direkt auf eine Antwort öffnen. */
    static NdjsonStream open(HttpServletResponse res) throws IOException {
        return new NdjsonStream(res);
    }

    /** Beim Herunterfahren der Anwendung: Hintergrund-Threads beenden (sonst meldet Tomcat ein Leck). */
    public static void shutdown() {
        HEARTBEATS.shutdownNow();
        HEARTBEAT_WRITERS.shutdownNow();
    }

    public StreamSignal signal() {
        return signal;
    }

    /**
     * Leerzeile, wenn länger nichts geschrieben wurde. Läuft im Taktgeber-Thread und gibt die Arbeit nur weiter:
     * Ist gerade ein Schreibvorgang aktiv (Lock belegt) oder hängt der vorige Heartbeat noch, passiert nichts.
     */
    private void beat() {
        if (ended || signal.aborted() || System.currentTimeMillis() - lastWrite < heartbeatMs) return;
        if (!beating.compareAndSet(false, true)) return;
        try {
            HEARTBEAT_WRITERS.execute(() -> {
                try {
                    if (lock.tryLock()) {
                        try {
                            writeLocked("\n");
                        } finally {
                            lock.unlock();
                        }
                    }
                } finally {
                    beating.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            beating.set(false); // Anwendung fährt herunter
        }
    }

    private void write(String text) {
        try {
            if (!lock.tryLock(WRITE_LOCK_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                // Ein anderer Schreibvorgang hängt (Client liest nicht mehr) → aufgeben, KI-Anfrage stoppen
                LOG.fine("[Stream] Schreiben blockiert, Stream wird abgebrochen.");
                signal.abort();
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            signal.abort();
            return;
        }
        try {
            writeLocked(text);
        } finally {
            lock.unlock();
        }
    }

    private void writeLocked(String text) {
        if (ended || signal.aborted()) return;
        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            lastWrite = System.currentTimeMillis();
        } catch (IOException | IllegalStateException e) {
            // Browser hat die Verbindung geschlossen → laufende KI-Anfragen stoppen (spart Tokens). Das ist normal, kein Fehler.
            LOG.fine("[Stream] Verbindung vom Client geschlossen: " + e);
            signal.abort();
        }
    }

    public void send(JsonNode event) {
        write(Json.stringify(event) + "\n");
    }

    public void fail(Throwable err) {
        if (signal.aborted()) return;
        if (ClientAbort.is(err)) return;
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

    public void end() {
        if (ended) return;
        heartbeat.cancel(false);
        boolean locked = false;
        try {
            locked = lock.tryLock(WRITE_LOCK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            ended = true;
            if (locked) out.flush();
        } catch (IOException ignored) {
            // Verbindung schon geschlossen
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ended = true;
        } finally {
            if (locked) lock.unlock();
        }
    }

    @Override
    public void close() {
        end();
    }
}
