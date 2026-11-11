package de.fittrack.service.ai;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Abbruchsignal für lange Vorgänge (entspricht AbortController/AbortSignal im Original).
 * Verlässt der Browser die Seite, wird abgebrochen; laufende KI-Anfragen werden dann geschlossen
 * und verbrauchen keine weiteren Tokens.
 */
public final class StreamSignal {

    private volatile boolean aborted;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public boolean aborted() {
        return aborted;
    }

    public void abort() {
        if (aborted) return;
        aborted = true;
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
                // Aufräumen darf den Abbruch nicht verhindern
            }
        }
    }

    /** Wird beim Abbruch ausgeführt (sofort, falls schon abgebrochen). */
    public void onAbort(Runnable r) {
        listeners.add(r);
        if (aborted) r.run();
    }

    public void removeOnAbort(Runnable r) {
        listeners.remove(r);
    }

    /** Wirft {@link AbortedException}, wenn abgebrochen wurde. */
    public void throwIfAborted() {
        if (aborted) throw new AbortedException();
    }

    /** Vorgang wurde abgebrochen (Browser hat die Verbindung geschlossen). */
    public static final class AbortedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public AbortedException() {
            super("Abgebrochen");
        }
    }
}
