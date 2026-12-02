package de.fittrack.cli;

import de.fittrack.config.AppConfig;
import de.fittrack.db.Database;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Sichert Datenbank und Master-Key zusammen (Verbesserung 9).
 *
 * Beides gehört immer in dieselbe Sicherung: Ohne den MASTER_KEY aus fittrack.properties ist die Datenbank
 * nicht lesbar. Die Datenbank wird mit „VACUUM INTO“ kopiert. Das ergibt eine vollständige, in sich
 * stimmige Datei, auch wenn Tomcat gerade läuft und Änderungen noch in fittrack.db-wal liegen
 * (ein einfaches cp der .db-Datei würde diese Änderungen verlieren).
 *
 * Aufruf: ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.Backup
 *         ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.Backup -Dexec.args="/pfad/zum/zielordner"
 * Ohne Ziel landet die Sicherung in ~/.fittrack/backups/JJJJMMTT-HHMMSS/.
 *
 * Zurückspielen: Tomcat stoppen, fittrack.db und fittrack.properties aus der Sicherung nach ~/.fittrack/
 * kopieren, dort fittrack.db-wal und fittrack.db-shm löschen, Tomcat starten.
 */
public final class Backup {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private Backup() {
    }

    public static void main(String[] args) {
        AppConfig config = AppConfig.load();
        Database.init(config.dbFile);
        try {
            Path dir = run(args.length > 0 && !args[0].isBlank() ? Path.of(args[0]) : null);
            System.out.println("Sicherung angelegt: " + dir);
            System.out.println("Enthält fittrack.db und fittrack.properties (mit dem Master-Key). Beide zusammen aufbewahren.");
        } finally {
            Database.close();
        }
    }

    /**
     * Legt die Sicherung an. Konfiguration und Datenbank müssen geladen sein.
     *
     * @param targetDir Zielordner oder null für ~/.fittrack/backups/&lt;Zeitstempel&gt;
     * @return der Ordner mit der Sicherung
     */
    public static Path run(Path targetDir) {
        AppConfig config = AppConfig.get();
        Path dir = targetDir;
        if (dir == null) {
            // Zwei Sicherungen in derselben Sekunde bekommen eigene Ordner (…-2, …-3)
            String stamp = LocalDateTime.now().format(STAMP);
            dir = config.home.resolve("backups").resolve(stamp);
            for (int n = 2; Files.exists(dir); n++) dir = config.home.resolve("backups").resolve(stamp + "-" + n);
        }
        try {
            Files.createDirectories(dir);
            restrict(dir, "rwx------");
            Path db = dir.resolve("fittrack.db");
            if (Files.exists(db)) throw new IllegalStateException("In " + dir + " liegt schon eine Sicherung. Bitte einen leeren Ordner wählen.");
            Database.exec("VACUUM INTO '" + db.toAbsolutePath().toString().replace("'", "''") + "'");
            restrict(db, "rw-------");
            Path props = dir.resolve(AppConfig.FILE_NAME);
            Files.copy(config.configFile, props, StandardCopyOption.REPLACE_EXISTING);
            restrict(props, "rw-------");
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException("Sicherung nach " + dir + " fehlgeschlagen", e);
        }
    }

    /** Nur der eigene Benutzer darf lesen: Die Sicherung enthält den Master-Key. Unter Windows ohne Wirkung. */
    static void restrict(Path path, String permissions) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Dateisystem ohne POSIX-Rechte
        }
    }
}
