package de.fittrack.web.support;

import de.fittrack.lib.HttpError;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fehlversuche pro Konto (Verbesserung 34). Das Rate-Limit pro IP-Adresse schützt nicht, wenn ein Angreifer
 * viele Adressen nutzt; deshalb zählt FitTrack zusätzlich falsche Passwörter, TOTP- und Wiederherstellungscodes
 * pro Konto. Nach {@link #MAX_FAILURES} Fehlversuchen ist das Konto für {@link #WINDOW_MS} gesperrt.
 *
 * Der Schlüssel ist der E-Mail-Suchindex bzw. die Nutzer-ID, nie die E-Mail im Klartext.
 */
public final class LoginAttempts {

    static final int MAX_FAILURES = 10;
    static final long WINDOW_MS = 15 * 60 * 1000L;

    private static final Map<String, long[]> FAILURES = new ConcurrentHashMap<>(); // [count, resetAt]

    private LoginAttempts() {
    }

    /** Wirft 429, wenn das Konto gerade gesperrt ist. */
    public static void check(String key) {
        long now = System.currentTimeMillis();
        long[] entry = FAILURES.get(key);
        if (entry == null) return;
        if (entry[1] <= now) {
            FAILURES.remove(key, entry);
            return;
        }
        if (entry[0] >= MAX_FAILURES) {
            long retryAfter = (long) Math.ceil((entry[1] - now) / 1000.0);
            throw new HttpError(429, "Zu viele Fehlversuche für dieses Konto. Bitte warte 15 Minuten.", null, retryAfter);
        }
    }

    public static void failure(String key) {
        long now = System.currentTimeMillis();
        if (FAILURES.size() > 10_000) FAILURES.values().removeIf(e -> e[1] <= now);
        FAILURES.compute(key, (k, e) -> {
            if (e == null || e[1] <= now) return new long[] {1, now + WINDOW_MS};
            e[0] += 1;
            return e;
        });
    }

    public static void success(String key) {
        FAILURES.remove(key);
    }

    /** Nur für Tests. */
    static void reset() {
        FAILURES.clear();
    }
}
