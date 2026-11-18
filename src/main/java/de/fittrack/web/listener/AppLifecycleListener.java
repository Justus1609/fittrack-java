package de.fittrack.web.listener;

import de.fittrack.config.AppConfig;
import de.fittrack.config.BuildInfo;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;
import de.fittrack.repository.LoginChallengeRepository;
import de.fittrack.repository.SessionRepository;
import de.fittrack.service.PlanWeatherService;
import de.fittrack.service.WeatherService;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.food.OpenFoodFactsProvider;
import de.fittrack.service.food.UsdaProvider;
import de.fittrack.service.telegram.TelegramClient;
import de.fittrack.service.telegram.TelegramCoach;
import de.fittrack.service.telegram.TelegramService;
import de.fittrack.web.support.NdjsonStream;

import javax.servlet.ServletContextEvent;
import javax.servlet.ServletContextListener;
import javax.servlet.annotation.WebListener;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Collections;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Start und Ende der Anwendung (entspricht server/index.js):
 * Konfiguration laden (ungültige Werte als Warnung melden), Datenbank öffnen, abgelaufene Sitzungen
 * und Anmeldeschritte stündlich löschen, Essenspläne per Telegram verschicken (wenn ein Bot eingerichtet ist).
 * Beim Herunterfahren werden Timer, Verbindungen und der JDBC-Treiber freigegeben,
 * damit Tomcat beim Neu-Deployen keine Speicherlecks meldet.
 */
@WebListener
public class AppLifecycleListener implements ServletContextListener {

    private static final Logger LOG = Logger.getLogger(AppLifecycleListener.class.getName());
    private ScheduledExecutorService scheduler;
    private ScheduledExecutorService telegram;

    @Override
    public void contextInitialized(ServletContextEvent event) {
        AppConfig config = AppConfig.load();
        // Log-Level aus der Konfiguration (LOG_LEVEL); die Ausgabe in logs/fittrack.*.log regelt WEB-INF/classes/logging.properties
        Logger.getLogger("de.fittrack").setLevel(config.logLevel);
        for (String warning : config.warnings) LOG.warning("[config] " + warning);
        Database.init(config.dbFile);
        SessionRepository.purgeExpiredSessions();
        LoginChallengeRepository.purgeExpired();

        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fittrack-wartung");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(() -> {
            try {
                SessionRepository.purgeExpiredSessions();
                LoginChallengeRepository.purgeExpired();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "[Wartung] Sitzungen konnten nicht aufgeräumt werden", e);
            }
        }, 1, 1, TimeUnit.HOURS);
        // Vergleichs-Hash für Logins mit unbekannter E-Mail vorab berechnen (gleiche Antwortzeit ab dem ersten Login)
        scheduler.execute(Crypto::dummyHash);
        // Wetter: Trainingspläne für draußen alle 3 Stunden gegen die Vorhersage prüfen (erster Lauf nach 2 Minuten)
        if (config.weather.enabled) {
            scheduler.scheduleWithFixedDelay(() -> {
                try {
                    PlanWeatherService.refreshAll();
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "[Wetter] Prüfung der Trainingspläne fehlgeschlagen", e);
                }
            }, 2 * 60, 3 * 60 * 60, TimeUnit.SECONDS);
        }

        // Connect: Einladungen zu gemeinsamen Trainings und Antworten auch per Telegram (nur an verbundene Nutzer)
        de.fittrack.service.ConnectService.setNotifier(new de.fittrack.service.telegram.TelegramConnect());

        // Telegram (eigener Thread, damit eine hängende Verbindung die Wartung nicht aufhält):
        // regelmäßig eingehende Nachrichten abholen und fällige Mahlzeiten verschicken
        if (config.telegram.configured && config.telegram.intervalSeconds > 0) {
            telegram = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "fittrack-telegram");
                t.setDaemon(true);
                return t;
            });
            telegram.scheduleWithFixedDelay(TelegramService::tick, 5, config.telegram.intervalSeconds, TimeUnit.SECONDS);
            // Nachrichten an den Bot (Verbinden, Befehle, Fragen an den Coach) sofort abholen
            TelegramService.startPolling();
        }

        LOG.info("[FitTrack] Version " + BuildInfo.VERSION + (BuildInfo.COMMIT != null ? " (" + BuildInfo.COMMIT + ")" : "")
                + " gestartet unter " + event.getServletContext().getContextPath()
                + " – Daten in " + config.home
                + ", KI: " + (config.ai.configured ? "API-Key hinterlegt (" + config.ai.model + ")" : "ohne API-Key (Vorlagen-Generator)")
                + ", USDA: " + (config.food.usdaConfigured() ? "API-Key hinterlegt" : "aus")
                + ", Telegram: " + (config.telegram.configured ? "Bot hinterlegt" : "aus"));
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        if (scheduler != null) scheduler.shutdownNow();
        if (telegram != null) telegram.shutdownNow();
        TelegramService.stopPolling();
        TelegramCoach.shutdown();
        TelegramClient.shutdown();
        NdjsonStream.shutdown();
        ClaudeProvider.shutdown();
        UsdaProvider.shutdown();
        OpenFoodFactsProvider.shutdown();
        WeatherService.shutdown();
        de.fittrack.service.CalendarImportService.shutdown();
        Database.close();
        ClassLoader own = Thread.currentThread().getContextClassLoader();
        for (Driver driver : Collections.list(DriverManager.getDrivers())) {
            if (driver.getClass().getClassLoader() == own) {
                try {
                    DriverManager.deregisterDriver(driver);
                } catch (SQLException e) {
                    LOG.warning("[FitTrack] JDBC-Treiber konnte nicht abgemeldet werden: " + e.getMessage());
                }
            }
        }
        LOG.info("[FitTrack] beendet.");
    }
}
