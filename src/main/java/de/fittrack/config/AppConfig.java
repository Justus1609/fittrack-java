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
    public final Telegram telegram;
    public final Weather weather;
    /** Kalender-Import: auch Adressen im lokalen Netz erlauben (nur für Tests und eigene Kalenderserver). */
    public final boolean calendarAllowPrivate;
    /** Log-Level für de.fittrack (LOG_LEVEL: SEVERE, WARNING, INFO, FINE, …; Standard INFO). */
    public final java.util.logging.Level logLevel;
    /** Hinweise zu ungültigen Einstellungen (beim Start geloggt und im Admin-Bereich angezeigt). */
    public final java.util.List<String> warnings;
    private final byte[] masterKey;

    /** Erlaubte Werte für AI_EFFORT. */
    public static final java.util.List<String> EFFORTS = java.util.List.of("low", "medium", "high", "xhigh", "max");

    /** KI-Einstellungen. Der Key selbst wird nur an das SDK übergeben, nie ausgegeben. */
    public static final class Ai {
        private final String apiKey;
        public final boolean configured;
        public final String model;
        public final String effort;
        /** Günstiges, schnelles Modell für Essen aus Telegram (Text und Foto). */
        public final String foodModel;
        public final long monthlyTokenLimit;
        public final long globalMonthlyTokenLimit;
        /** Nur für Tests: andere Adresse der API (nachgebauter Server). */
        public final String baseUrl;

        Ai(String apiKey, String model, String effort, String foodModel, long monthly, long global, String baseUrl) {
            this.apiKey = apiKey;
            this.configured = apiKey != null;
            this.model = model;
            this.effort = effort;
            this.foodModel = foodModel;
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

    /**
     * Telegram-Bot, der den Essensplan zu den gewünschten Zeiten verschickt.
     * Der Token wird nur an die Bot-API übergeben, nie ausgegeben oder geloggt.
     */
    public static final class Telegram {
        private final String token;
        public final boolean configured;
        /** Nur für Tests: andere Adresse der Bot-API (nachgebauter Server). */
        public final String baseUrl;
        /** Abstand in Sekunden, in dem FitTrack auf fällige Nachrichten und neue Verbindungen prüft (0 = aus). */
        public final int intervalSeconds;

        Telegram(String token, String baseUrl, int intervalSeconds) {
            this.token = token;
            this.configured = token != null;
            this.baseUrl = baseUrl;
            this.intervalSeconds = intervalSeconds;
        }

        public String token() {
            return token;
        }

        @Override
        public String toString() {
            return "Telegram{configured=" + configured + "}";
        }
    }

    /**
     * Wetter (Open-Meteo): Vorhersage, Klimawerte und Ortssuche, kostenlos und ohne Key.
     * baseUrl ersetzt nur in Tests alle drei Adressen (nachgebauter Server).
     */
    public static final class Weather {
        public final boolean enabled;
        public final String baseUrl;

        Weather(boolean enabled, String baseUrl) {
            this.enabled = enabled;
            this.baseUrl = baseUrl;
        }

        @Override
        public String toString() {
            return "Weather{enabled=" + enabled + "}";
        }
    }

    private AppConfig(Path home, Path configFile, Settings s) {
        java.util.List<String> warn = new java.util.ArrayList<>();
        this.home = home;
        this.configFile = configFile;
        this.masterKey = decodeMasterKey(s.get("MASTER_KEY"));
        this.dbFile = s.getOr("DB_FILE", home.resolve("fittrack.db").toString());
        this.aiDailyLimit = (int) s.positive("AI_DAILY_LIMIT", 20, warn);
        this.secureCookies = s.bool("SECURE_COOKIES", false, warn);
        this.localOnly = s.bool("LOCAL_ONLY", true, warn);
        int delayMs = 600;
        String delay = s.get("MOCK_AI_DELAY_MS");
        if (delay != null) {
            try {
                delayMs = Integer.parseInt(delay);
                if (delayMs < 0 || delayMs > 60_000) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                delayMs = 600;
                warn.add("MOCK_AI_DELAY_MS=" + delay + " ist ungültig (0–60000 Millisekunden). Es gilt 600.");
            }
        }
        this.mockAiDelayMs = delayMs;

        String model = s.getOr("AI_MODEL", "claude-sonnet-5");
        if (!model.matches("claude-[a-z0-9.-]+")) {
            warn.add("AI_MODEL=" + model + " ist kein gültiger Modellname (z. B. claude-sonnet-5). Es gilt claude-sonnet-5.");
            model = "claude-sonnet-5";
        } else if (!ModelPrices.PRICES.containsKey(model)) {
            warn.add("Für AI_MODEL=" + model + " ist kein Preis hinterlegt; die Kostenschätzung im Admin-Bereich fehlt für dieses Modell.");
        }
        String effort = s.getOr("AI_EFFORT", "medium");
        if (!EFFORTS.contains(effort)) {
            warn.add("AI_EFFORT=" + effort + " ist ungültig (erlaubt: " + String.join(", ", EFFORTS) + "). Es gilt medium.");
            effort = "medium";
        }
        String foodModel = s.getOr("AI_FOOD_MODEL", "claude-haiku-5-5");
        if (!foodModel.matches("claude-[a-z0-9.-]+")) {
            warn.add("AI_FOOD_MODEL=" + foodModel + " ist kein gültiger Modellname. Es gilt claude-haiku-5-5.");
            foodModel = "claude-haiku-5-5";
        }
        this.ai = new Ai(
                s.get("ANTHROPIC_API_KEY"),
                model,
                effort,
                foodModel,
                s.positive("AI_MONTHLY_TOKEN_LIMIT", 300_000, warn),
                s.positive("AI_GLOBAL_MONTHLY_TOKEN_LIMIT", 3_000_000, warn),
                s.get("ANTHROPIC_BASE_URL"));
        String apiKey = s.get("ANTHROPIC_API_KEY");
        if (apiKey != null && !apiKey.startsWith("sk-ant-") && s.get("ANTHROPIC_BASE_URL") == null) {
            warn.add("ANTHROPIC_API_KEY sieht nicht wie ein Claude-API-Key aus (beginnt nicht mit sk-ant-).");
        }
        this.food = new Food(s.get("USDA_API_KEY"), s.get("USDA_BASE_URL"), s.get("OFF_BASE_URL"));

        String botToken = s.get("TELEGRAM_BOT_TOKEN");
        if (botToken != null && !botToken.matches("\\d{5,}:[A-Za-z0-9_-]{30,}") && s.get("TELEGRAM_BASE_URL") == null) {
            warn.add("TELEGRAM_BOT_TOKEN sieht nicht wie ein Bot-Token aus (Form: 123456789:ABC…, von @BotFather).");
        }
        int interval = 30;
        String intervalText = s.get("TELEGRAM_INTERVAL_SECONDS");
        if (intervalText != null) {
            try {
                interval = Integer.parseInt(intervalText);
                if (interval < 0 || interval > 3600) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                interval = 30;
                warn.add("TELEGRAM_INTERVAL_SECONDS=" + intervalText + " ist ungültig (0–3600 Sekunden). Es gilt 30.");
            }
        }
        this.telegram = new Telegram(botToken, s.get("TELEGRAM_BASE_URL"), interval);
        this.weather = new Weather(s.bool("WEATHER_ENABLED", true, warn), s.get("WEATHER_BASE_URL"));
        this.calendarAllowPrivate = s.bool("CALENDAR_ALLOW_PRIVATE", false, warn);

        java.util.logging.Level level = java.util.logging.Level.INFO;
        String logLevel = s.get("LOG_LEVEL");
        if (logLevel != null) {
            try {
                level = java.util.logging.Level.parse(logLevel.toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                warn.add("LOG_LEVEL=" + logLevel + " ist ungültig (z. B. INFO, FINE, WARNING). Es gilt INFO.");
            }
        }
        this.logLevel = level;
        this.warnings = java.util.List.copyOf(warn);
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
                "# Modell für Essen per Telegram (Foto oder Text ins Tagebuch): schnell und günstig",
                "# AI_FOOD_MODEL=claude-haiku-5-5",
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
                "",
                "# --- Telegram (Essensplan zu festen Zeiten zuschicken) ---------------",
                "# Bot bei @BotFather in Telegram anlegen (/newbot) und den Token hier eintragen.",
                "# Danach verbindet jeder Nutzer sein Telegram im Profil der App.",
                "# TELEGRAM_BOT_TOKEN=123456789:ABC...",
                "",
                "# --- Wetter (Open-Meteo, kostenlos und ohne Key) --------------------",
                "# Trainingspläne für draußen prüfen die Vorhersage der nächsten 16 Tage.",
                "# Ausschalten, wenn der Server keine Anfragen ins Internet schicken soll:",
                "# WEATHER_ENABLED=true",
                "",
                "# --- Protokoll ------------------------------------------------------",
                "# Log-Level für FitTrack (SEVERE, WARNING, INFO, FINE). Ausgabe zusätzlich in logs/fittrack.*.log",
                "# LOG_LEVEL=INFO",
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

        /** Positive Ganzzahl; ungültige Werte (Text, 0, negativ) ergeben den Standardwert und eine Warnung. */
        long positive(String key, long fallback, java.util.List<String> warnings) {
            String v = get(key);
            if (v == null) return fallback;
            try {
                double d = Double.parseDouble(v);
                if (d > 0 && Double.isFinite(d) && d == Math.rint(d)) return (long) d;
            } catch (NumberFormatException ignored) {
                // unten: Warnung
            }
            warnings.add(key + "=" + v + " ist ungültig (positive ganze Zahl erwartet). Es gilt " + fallback + ".");
            return fallback;
        }

        /** true/false; andere Werte ergeben den Standardwert und eine Warnung. */
        boolean bool(String key, boolean fallback, java.util.List<String> warnings) {
            String v = get(key);
            if (v == null) return fallback;
            if (v.equalsIgnoreCase("true")) return true;
            if (v.equalsIgnoreCase("false")) return false;
            warnings.add(key + "=" + v + " ist ungültig (true oder false). Es gilt " + fallback + ".");
            return fallback;
        }
    }
}
