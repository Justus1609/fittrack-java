package de.fittrack.config;

import de.fittrack.lib.Crypto;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Einstellungen der Anwendung (Port von server/config.js).
 *
 * Quelle (erste gefundene gewinnt):
 *   1. Umgebungsvariable, z. B. ANTHROPIC_API_KEY
 *   2. Datei ~/.fittrack/fittrack.properties (Zeilen "SCHLÜSSEL=Wert", # für Kommentare)
 *
 * Das Verzeichnis lässt sich mit der Umgebungsvariablen FITTRACK_HOME bzw. der System-Property
 * fittrack.home ändern. Beim ersten Start wird die Datei mit einem zufälligen MASTER_KEY angelegt
 * (Rechte 600). Weder Datei noch Schlüssel liegen in der WAR, Schlüssel werden nie geloggt.
 */
public final class AppConfig {

    private static final Logger LOG = Logger.getLogger(AppConfig.class.getName());
    public static final String FILE_NAME = "fittrack.properties";

    private static volatile AppConfig current;

    public final Path home;
    public final Path configFile;
    public final String dbFile;
    public final int sessionDays = 7;
    /** Wie oft pro Tag ein Nutzer Pläne generieren darf. */
    public final int aiDailyLimit;
    public final boolean secureCookies;
    /** Nur Anfragen von diesem Rechner annehmen (wie das Original, das nur auf 127.0.0.1 lauscht). */
    public final boolean localOnly;
    /** Künstliche Wartezeit des Vorlagen-Generators in Millisekunden. */
    public final int mockAiDelayMs;
    public final Ai ai;
    public final Food food;
    private final byte[] masterKey;

    /** KI-Einstellungen. Der Key selbst wird nur an das SDK übergeben, nie ausgegeben. */
    public static final class Ai {
        private final String apiKey;
        public final boolean configured;
        public final String model;
        public final String effort;
        public final long monthlyTokenLimit;
        public final long globalMonthlyTokenLimit;
        /** Nur für Tests: andere Adresse der API (nachgebauter Server). */
        public final String baseUrl;

        Ai(String apiKey, String model, String effort, long monthly, long global, String baseUrl) {
            this.apiKey = apiKey;
            this.configured = apiKey != null;
            this.model = model;
            this.effort = effort;
            this.monthlyTokenLimit = monthly;
            this.globalMonthlyTokenLimit = global;
            this.baseUrl = baseUrl;
        }

        public String apiKey() {
            return apiKey;
        }

        @Override
        public String toString() {
            return "Ai{configured=" + configured + ", model=" + model + ", effort=" + effort + "}";
        }
    }

    /** Lebensmittel-APIs (USDA FoodData Central, Open Food Facts). */
    public static final class Food {
        private final String usdaApiKey;
        /** Nur für Tests: andere Adresse der USDA-API. */
        public final String usdaBaseUrl;
        /** Open Food Facts (Barcode-Suche, ohne Key). Nur für Tests änderbar. */
        public final String offBaseUrl;

        Food(String usdaApiKey, String usdaBaseUrl, String offBaseUrl) {
            this.usdaApiKey = usdaApiKey;
            this.usdaBaseUrl = usdaBaseUrl;
            this.offBaseUrl = offBaseUrl;
        }

        public String usdaApiKey() {
            return usdaApiKey;
        }

        public boolean usdaConfigured() {
            return usdaApiKey != null;
        }

        @Override
        public String toString() {
            return "Food{usdaConfigured=" + usdaConfigured() + "}";
        }
    }

    private AppConfig(Path home, Path configFile, Settings s) {
        this.home = home;
        this.configFile = configFile;
        this.masterKey = decodeMasterKey(s.get("MASTER_KEY"));
        this.dbFile = s.getOr("DB_FILE", home.resolve("fittrack.db").toString());
        this.aiDailyLimit = (int) s.number("AI_DAILY_LIMIT", 20);
        this.secureCookies = "true".equals(s.get("SECURE_COOKIES"));
        this.localOnly = !"false".equals(s.get("LOCAL_ONLY"));
        String delay = s.get("MOCK_AI_DELAY_MS");
        int delayMs = 600;
        if (delay != null) {
            try {
                delayMs = Integer.parseInt(delay);
            } catch (NumberFormatException ignored) {
                // Standardwert
            }
        }
        this.mockAiDelayMs = delayMs;
        this.ai = new Ai(
                s.get("ANTHROPIC_API_KEY"),
                s.getOr("AI_MODEL", "claude-sonnet-5"),
                s.getOr("AI_EFFORT", "medium"),
                s.number("AI_MONTHLY_TOKEN_LIMIT", 300_000),
                s.number("AI_GLOBAL_MONTHLY_TOKEN_LIMIT", 3_000_000),
                s.get("ANTHROPIC_BASE_URL"));
        this.food = new Food(s.get("USDA_API_KEY"), s.get("USDA_BASE_URL"), s.get("OFF_BASE_URL"));
    }

    public byte[] masterKey() {
        return masterKey.clone();
    }

    public static AppConfig get() {
        AppConfig c = current;
        if (c == null) throw new IllegalStateException("AppConfig.load() wurde nicht aufgerufen.");
        return c;
    }

    public static boolean isLoaded() {
        return current != null;
    }

    /** Lädt die Einstellungen (legt beim ersten Start Verzeichnis und Datei an) und initialisiert die Kryptografie. */
    public static synchronized AppConfig load() {
        Path home = resolveHome();
        Path file = home.resolve(FILE_NAME);
        try {
            ensureConfigFile(home, file);
            Properties props = new Properties();
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            boolean ignoreEnv = Boolean.getBoolean("fittrack.ignoreEnv");
            AppConfig config = new AppConfig(home, file, new Settings(props, ignoreEnv ? Map.of() : System.getenv()));
            Crypto.init(config.masterKey);
            current = config;
            return config;
        } catch (IOException e) {
            throw new UncheckedIOException("Konfiguration konnte nicht gelesen werden: " + file, e);
        }
    }

    private static Path resolveHome() {
        String prop = System.getProperty("fittrack.home");
        if (prop != null && !prop.isBlank()) return Path.of(prop);
        String env = System.getenv("FITTRACK_HOME");
        if (env != null && !env.isBlank()) return Path.of(env);
        return Path.of(System.getProperty("user.home"), ".fittrack");
    }

    private static void ensureConfigFile(Path home, Path file) throws IOException {
        if (!Files.isDirectory(home)) {
            Files.createDirectories(home);
            setPermissions(home, "rwx------");
        }
        if (Files.exists(file)) return;
        String masterKey = Base64.getEncoder().encodeToString(Crypto.randomBytes(32));
        String content = String.join("\n",
                "# FitTrack – Einstellungen. Automatisch beim ersten Start erzeugt.",
                "# Diese Datei NICHT weitergeben oder einchecken!",
                "# Geht MASTER_KEY verloren, sind alle verschlüsselten Daten in der Datenbank unlesbar.",
                "MASTER_KEY=" + masterKey,
                "",
                "# Datenbankdatei (Standard: fittrack.db in diesem Verzeichnis)",
                "# DB_FILE=/pfad/zur/fittrack.db",
                "",
                "# Nur Anfragen von diesem Rechner annehmen (Standard: true)",
                "# LOCAL_ONLY=true",
                "# Hinter HTTPS: Cookies nur verschlüsselt übertragen",
                "# SECURE_COOKIES=false",
                "",
                "# --- KI (Claude API) -------------------------------------------------",
                "# API-Key aus der Claude Console (platform.claude.com). Ohne Key nutzt FitTrack",
                "# den Vorlagen-Generator (ohne KI) und den Demo-Chat.",
                "# ANTHROPIC_API_KEY=sk-ant-...",
                "# AI_MODEL=claude-sonnet-5",
                "# AI_EFFORT=medium",
                "# Tokenlimit pro Nutzer und Monat (Admins können es pro Nutzer ändern)",
                "# AI_MONTHLY_TOKEN_LIMIT=300000",
                "# Gesamtlimit aller Nutzer pro Monat (schützt das API-Guthaben)",
                "# AI_GLOBAL_MONTHLY_TOKEN_LIMIT=3000000",
                "# Maximal so viele Plan-Generierungen pro Nutzer und Tag",
                "# AI_DAILY_LIMIT=20",
                "",
                "# --- Lebensmittel-API (USDA FoodData Central) -----------------------",
                "# Kostenloser Key: https://fdc.nal.usda.gov/api-key-signup (1.000 Anfragen pro Stunde).",
                "# Ohne Key sucht FitTrack nur in der eigenen Lebensmitteldatenbank.",
                "# USDA_API_KEY=...",
                "# Barcode-Suche über Open Food Facts braucht keinen Key (Adresse nur für Tests änderbar)",
                "# OFF_BASE_URL=https://world.openfoodfacts.org",
                "");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        setPermissions(file, "rw-------");
        LOG.info("[config] " + file + " mit neuem, zufälligem MASTER_KEY angelegt.");
    }

    private static void setPermissions(Path path, String perms) {
        try {
            Set<PosixFilePermission> set = PosixFilePermissions.fromString(perms);
            Files.setPosixFilePermissions(path, set);
        } catch (UnsupportedOperationException | IOException e) {
            LOG.warning("[config] Dateirechte für " + path + " konnten nicht gesetzt werden.");
        }
    }

    private static byte[] decodeMasterKey(String value) {
        byte[] key = null;
        if (value != null) {
            try {
                key = Base64.getDecoder().decode(value);
            } catch (IllegalArgumentException ignored) {
                key = null;
            }
        }
        if (key == null || key.length != 32) {
            throw new IllegalStateException("MASTER_KEY muss genau 32 Byte lang sein (Base64-kodiert).");
        }
        return key;
    }

    /** Liest einen Wert: Umgebungsvariable vor Datei, leere Werte zählen als nicht gesetzt. */
    private record Settings(Properties props, Map<String, String> env) {
        String get(String key) {
            String v = env.get(key);
            if (v == null || v.isBlank()) v = props.getProperty(key);
            if (v == null) return null;
            v = v.trim();
            return v.isEmpty() ? null : v;
        }

        String getOr(String key, String fallback) {
            String v = get(key);
            return v == null ? fallback : v;
        }

        /** Wie Number(x) || standard in JavaScript: ungültig oder 0 → Standardwert. */
        long number(String key, long fallback) {
            String v = get(key);
            if (v == null) return fallback;
            try {
                double d = Double.parseDouble(v);
                return d == 0 || !Double.isFinite(d) ? fallback : (long) d;
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
    }
}
