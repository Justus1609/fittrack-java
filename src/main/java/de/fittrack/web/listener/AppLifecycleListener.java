package de.fittrack.web.listener;

import de.fittrack.config.AppConfig;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;
import de.fittrack.repository.SessionRepository;
import de.fittrack.service.ai.ClaudeProvider;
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
 * Konfiguration laden, Datenbank öffnen, abgelaufene Sitzungen stündlich löschen.
 * Beim Herunterfahren werden Timer, Verbindungen und der JDBC-Treiber freigegeben,
 * damit Tomcat beim Neu-Deployen keine Speicherlecks meldet.
 */
@WebListener
public class AppLifecycleListener implements ServletContextListener {

    private static final Logger LOG = Logger.getLogger(AppLifecycleListener.class.getName());
    private ScheduledExecutorService scheduler;

    @Override
    public void contextInitialized(ServletContextEvent event) {
        AppConfig config = AppConfig.load();
        Database.init(config.dbFile);
        SessionRepository.purgeExpiredSessions();

        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fittrack-wartung");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(() -> {
            try {
                SessionRepository.purgeExpiredSessions();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "[Wartung] Sitzungen konnten nicht aufgeräumt werden", e);
            }
        }, 1, 1, TimeUnit.HOURS);
        // Vergleichs-Hash für Logins mit unbekannter E-Mail vorab berechnen (gleiche Antwortzeit ab dem ersten Login)
        scheduler.execute(Crypto::dummyHash);

        LOG.info("[FitTrack] gestartet unter " + event.getServletContext().getContextPath()
                + " – Daten in " + config.home
                + ", KI: " + (config.ai.configured ? "API-Key hinterlegt (" + config.ai.model + ")" : "ohne API-Key (Vorlagen-Generator)")
                + ", USDA: " + (config.food.usdaConfigured() ? "API-Key hinterlegt" : "aus"));
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        if (scheduler != null) scheduler.shutdownNow();
        NdjsonStream.shutdown();
        ClaudeProvider.shutdown();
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
