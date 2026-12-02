package de.fittrack.cli;

import de.fittrack.config.AppConfig;
import de.fittrack.db.Database;
import de.fittrack.lib.Crypto;
import de.fittrack.repository.UserRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Übernimmt Datenbank und Master-Key der Node-Version (Verbesserung 9).
 *
 * Das Verschlüsselungsformat beider Versionen ist identisch. Eine Datenbank des Originals ist deshalb
 * lesbar, sobald sie zusammen mit ihrem MASTER_KEY (aus der .env des Node-Projekts) übernommen wird.
 *
 * Aufruf (Tomcat vorher stoppen!):
 *   ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.ImportNodeData -Dexec.args="/pfad/zum/node-projekt"
 *   … -Dexec.args="/pfad/zum/node-projekt --force"   ersetzt auch eine Datenbank, in der schon Konten sind
 *
 * Ablauf:
 *   1. MASTER_KEY und DB_FILE aus der .env lesen (Standard: server/data/fittrack.db).
 *   2. Kopie der Node-Datenbank öffnen, fehlende Spalten ergänzen und prüfen, ob sich alle Konten mit dem
 *      Schlüssel entschlüsseln lassen. Das Original wird nie verändert.
 *   3. Vorhandene Java-Daten nach ~/.fittrack/backups/ sichern.
 *   4. Datenbank ersetzen und MASTER_KEY in fittrack.properties eintragen (übrige Einstellungen bleiben).
 */
public final class ImportNodeData {

    private ImportNodeData() {
    }

    /** Ergebnis der Übernahme. */
    public record Result(int users, Path backup) {
    }

    /** Fehler mit einer Meldung für die Kommandozeile (kein Stacktrace nötig). */
    public static final class ImportException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ImportException(String message) {
            super(message);
        }
    }

    public static void main(String[] args) {
        List<String> paths = new ArrayList<>();
        boolean force = false;
        for (String arg : args) {
            if (arg.equals("--force")) force = true;
            else if (!arg.isBlank()) paths.add(arg);
        }
        if (paths.size() != 1) {
            System.err.println("Bitte den Ordner des Node-Projekts angeben: -Dexec.args=\"/pfad/zum/node-projekt\"");
            System.exit(1);
        }
        try {
            Result result = run(Path.of(paths.get(0)), force);
            System.out.println(result.users() + " Konto/Konten übernommen.");
            if (result.backup() != null) System.out.println("Die bisherigen Daten liegen in " + result.backup());
            System.out.println("Tomcat jetzt starten. Anmelden geht mit den Zugangsdaten aus der Node-Version.");
        } catch (ImportException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    public static Result run(Path nodeProject, boolean force) {
        Path envFile = nodeProject.resolve(".env");
        if (!Files.isRegularFile(envFile)) throw new ImportException("Keine .env in " + nodeProject + " gefunden. Ist das der Ordner des Node-Projekts?");
        String keyText = envValue(envFile, "MASTER_KEY");
        byte[] nodeKey = decodeKey(keyText);
        String dbSetting = envValue(envFile, "DB_FILE");
        Path source = dbSetting != null ? nodeProject.resolve(dbSetting) : nodeProject.resolve("server").resolve("data").resolve("fittrack.db");
        if (!Files.isRegularFile(source)) throw new ImportException("Datenbank des Node-Projekts nicht gefunden: " + source);

        AppConfig config = AppConfig.load();
        String envKey = System.getenv("MASTER_KEY");
        if (!Boolean.getBoolean("fittrack.ignoreEnv") && envKey != null && !envKey.isBlank() && !envKey.trim().equals(keyText)) {
            throw new ImportException("Die Umgebungsvariable MASTER_KEY ist gesetzt und hat Vorrang vor fittrack.properties. "
                    + "Bitte entfernen, sonst passt der Schlüssel nach der Übernahme nicht zur Datenbank.");
        }
        Path target = Path.of(config.dbFile).toAbsolutePath();
        if (target.equals(source.toAbsolutePath())) throw new ImportException("Quelle und Ziel sind dieselbe Datei: " + target);

        Path work = null;
        try {
            // Schritt 3 zuerst prüfen: Sind im Ziel schon Konten?
            Path backup = null;
            if (Files.exists(target)) {
                Database.init(target.toString());
                try {
                    long existing = Database.queryLong("SELECT COUNT(*) FROM users");
                    if (existing > 0 && !force) {
                        throw new ImportException("In " + target + " gibt es schon " + existing + " Konto/Konten. "
                                + "Mit --force werden sie ersetzt (vorher wird eine Sicherung angelegt).");
                    }
                    backup = Backup.run(null);
                } finally {
                    Database.close();
                }
            }

            // Schritt 2: Kopie prüfen und für die Java-Version vorbereiten
            work = Files.createTempDirectory("fittrack-import");
            Path copy = work.resolve("fittrack.db");
            Files.copy(source, copy);
            for (String suffix : List.of("-wal", "-shm")) {
                Path extra = Path.of(source + suffix);
                if (Files.exists(extra)) Files.copy(extra, Path.of(copy + suffix));
            }
            Path ready = work.resolve("ready.db");
            int users;
            Crypto.init(nodeKey);
            Database.init(copy.toString());
            try {
                users = UserRepository.listUsers().size(); // entschlüsselt E-Mail und Profil jedes Kontos
                Database.exec("VACUUM INTO '" + ready.toString().replace("'", "''") + "'");
            } catch (Crypto.CryptoException e) {
                Database.close();
                AppConfig.load(); // wieder der bisherige Schlüssel
                throw new ImportException("Der MASTER_KEY aus " + envFile + " passt nicht zur Datenbank " + source + ". Es wurde nichts geändert.");
            } finally {
                Database.close();
            }

            // Schritt 4: ersetzen
            Files.createDirectories(target.getParent());
            for (String suffix : List.of("-wal", "-shm")) Files.deleteIfExists(Path.of(target + suffix));
            Files.move(ready, target, StandardCopyOption.REPLACE_EXISTING);
            Backup.restrict(target, "rw-------");
            writeMasterKey(config.configFile, keyText);
            AppConfig.load(); // ab jetzt gilt der übernommene Schlüssel
            return new Result(users, backup);
        } catch (IOException e) {
            throw new UncheckedIOException("Datenübernahme fehlgeschlagen", e);
        } finally {
            deleteQuietly(work);
        }
    }

    /** Liest einen Wert aus einer .env-Datei (Zeilen „SCHLÜSSEL=Wert“, # für Kommentare, Anführungszeichen optional). */
    static String envValue(Path envFile, String key) {
        try {
            for (String line : Files.readAllLines(envFile, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.startsWith("#") || !trimmed.startsWith(key + "=")) continue;
                String value = trimmed.substring(key.length() + 1).trim();
                if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'"))) {
                    value = value.substring(1, value.length() - 1);
                }
                return value.isEmpty() ? null : value;
            }
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] decodeKey(String value) {
        byte[] key = null;
        if (value != null) {
            try {
                key = Base64.getDecoder().decode(value);
            } catch (IllegalArgumentException ignored) {
                key = null;
            }
        }
        if (key == null || key.length != 32) throw new ImportException("In der .env fehlt ein gültiger MASTER_KEY (32 Byte, Base64).");
        return key;
    }

    /** Ersetzt die MASTER_KEY-Zeile; alle anderen Einstellungen und Kommentare bleiben stehen. */
    private static void writeMasterKey(Path configFile, String key) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(configFile, StandardCharsets.UTF_8));
        boolean replaced = false;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().startsWith("MASTER_KEY=")) {
                lines.set(i, "MASTER_KEY=" + key);
                replaced = true;
            }
        }
        if (!replaced) lines.add("MASTER_KEY=" + key);
        Files.writeString(configFile, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        Backup.restrict(configFile, "rw-------");
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try (var files = Files.list(dir)) {
            for (Path p : files.toList()) Files.deleteIfExists(p);
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
            // temporäres Verzeichnis, räumt das Betriebssystem auf
        }
    }
}
