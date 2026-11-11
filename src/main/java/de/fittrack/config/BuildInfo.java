package de.fittrack.config;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Properties;

/** Version und Build-Zeit aus build.properties (von Maven befüllt) sowie der Startzeitpunkt der Anwendung. */
public final class BuildInfo {

    public static final String VERSION;
    public static final String BUILD_TIME;
    /** Zeitpunkt, an dem diese Klasse geladen wurde (≈ Start der Webanwendung). */
    public static final Instant STARTED = Instant.now();

    static {
        Properties p = new Properties();
        try (InputStream in = BuildInfo.class.getResourceAsStream("/build.properties")) {
            if (in != null) p.load(in);
        } catch (IOException ignored) {
            // dann bleiben die Standardwerte
        }
        String version = p.getProperty("version", "dev");
        String time = p.getProperty("buildTime", "");
        // Ohne Maven-Filterung (z. B. direkt aus der IDE) stehen die Platzhalter noch drin
        VERSION = version.startsWith("${") ? "dev" : version;
        BUILD_TIME = time.startsWith("${") || time.isEmpty() ? null : time;
    }

    private BuildInfo() {
    }

    public static long uptimeSeconds() {
        return Math.max(0, Instant.now().getEpochSecond() - STARTED.getEpochSecond());
    }
}
