package de.fittrack.lib;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Zwischenspeicher für die Dauer einer lesenden Anfrage (Verbesserung 19).
 *
 * Das Dashboard berechnet viele Werte, die denselben Nutzerkontext brauchen (Profil entschlüsseln,
 * aktuelles Gewicht laden). Ohne Cache passiert das pro Berechnung neu. Der ApiBaseFilter öffnet den
 * Cache nur für GET-Anfragen und schließt ihn danach; ändernde Anfragen und Hintergrund-Threads
 * laufen ohne Cache und sehen immer den aktuellen Stand.
 */
public final class RequestCache {

    private static final ThreadLocal<Map<String, Object>> CACHE = new ThreadLocal<>();

    private RequestCache() {
    }

    public static void open() {
        CACHE.set(new HashMap<>());
    }

    public static void close() {
        CACHE.remove();
    }

    public static boolean active() {
        return CACHE.get() != null;
    }

    /** Wert aus dem Cache oder neu berechnet; ohne offenen Cache wird immer berechnet. */
    @SuppressWarnings("unchecked")
    public static <T> T get(String key, Supplier<T> compute) {
        Map<String, Object> map = CACHE.get();
        if (map == null) return compute.get();
        Object value = map.get(key);
        if (value == null) {
            value = compute.get();
            if (value != null) map.put(key, value);
        }
        return (T) value;
    }
}
