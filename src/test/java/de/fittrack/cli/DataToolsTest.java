package de.fittrack.cli;

import de.fittrack.config.AppConfig;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Sicherung und Übernahme der Node-Daten (Verbesserung 9) gegen eigene, temporäre Verzeichnisse. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DataToolsTest {

    private static Path nodeProject;

    /**
     * Baut ein „Node-Projekt“ nach: .env mit eigenem Master-Key und server/data/fittrack.db mit einem Konto.
     * Das Datenbank- und Verschlüsselungsformat ist dasselbe, deshalb erzeugt die Java-Version die Vorlage.
     */
    @BeforeAll
    static void init() throws Exception {
        Path oldHome = Files.createTempDirectory("fittrack-node-home");
        System.setProperty("fittrack.home", oldHome.toString());
        System.setProperty("fittrack.ignoreEnv", "true");
        AppConfig old = AppConfig.load();
        Database.init(old.dbFile);
        UserRepository.createUser("alt@test.de", "x", Json.obj("name", "Aus Node"), Dates.nowIso());
        Database.exec("PRAGMA wal_checkpoint(TRUNCATE)");
        Database.close();

        nodeProject = Files.createTempDirectory("fittrack-node-projekt");
        Files.createDirectories(nodeProject.resolve("server/data"));
        Files.copy(Path.of(old.dbFile), nodeProject.resolve("server/data/fittrack.db"));
        String key = Base64.getEncoder().encodeToString(old.masterKey());
        Files.writeString(nodeProject.resolve(".env"), "# Node-Version\nMASTER_KEY=" + key + "\nPORT=3000\n", StandardCharsets.UTF_8);

        // Ab hier das eigentliche Java-Verzeichnis mit anderem Schlüssel und einem eigenen Konto
        TestServer.prepareHome(Map.of("AI_DAILY_LIMIT", "7"));
        Database.init(AppConfig.load().dbFile);
        UserRepository.createUser("neu@test.de", "x", Json.obj("name", "Aus Java"), Dates.nowIso());
    }

    @Test
    @Order(1)
    void sicherungEnthaeltDatenbankUndSchluessel() throws Exception {
        Path dir = Backup.run(Files.createTempDirectory("fittrack-backup").resolve("ziel"));
        assertTrue(Files.size(dir.resolve("fittrack.db")) > 0);
        assertEquals(Files.readString(AppConfig.get().configFile), Files.readString(dir.resolve("fittrack.properties")));
        // Ein zweiter Lauf in denselben Ordner überschreibt nichts
        assertThrows(IllegalStateException.class, () -> Backup.run(dir));

        // Die Sicherung ist eine vollständige Datenbank: mit ihr lässt sich das Konto wieder lesen
        Database.init(dir.resolve("fittrack.db").toString());
        assertNotNull(UserRepository.findByEmail("neu@test.de"));
        Database.init(AppConfig.get().dbFile);
    }

    @Test
    @Order(2)
    void uebernahmeBrichtAbWennSchonKontenDaSindOderDerSchluesselNichtPasst() throws Exception {
        Database.close();
        ImportNodeData.ImportException e = assertThrows(ImportNodeData.ImportException.class, () -> ImportNodeData.run(nodeProject, false));
        assertTrue(e.getMessage().contains("--force"));

        Path wrong = Files.createTempDirectory("fittrack-node-falsch");
        Files.createDirectories(wrong.resolve("server/data"));
        Files.copy(nodeProject.resolve("server/data/fittrack.db"), wrong.resolve("server/data/fittrack.db"));
        Files.writeString(wrong.resolve(".env"), "MASTER_KEY=" + Base64.getEncoder().encodeToString(new byte[32]) + "\n");
        e = assertThrows(ImportNodeData.ImportException.class, () -> ImportNodeData.run(wrong, true));
        assertTrue(e.getMessage().contains("passt nicht"));
        assertThrows(ImportNodeData.ImportException.class, () -> ImportNodeData.run(Files.createTempDirectory("leer"), true));

        // Nichts wurde geändert: Das Java-Konto ist noch da und lesbar
        Database.init(AppConfig.get().dbFile);
        assertNotNull(UserRepository.findByEmail("neu@test.de"));
    }

    @Test
    @Order(3)
    void uebernahmeErsetztDatenbankUndSchluesselUndSichertVorher() throws Exception {
        Database.close();
        ImportNodeData.Result result = ImportNodeData.run(nodeProject, true);
        assertEquals(1, result.users());
        assertTrue(Files.exists(result.backup().resolve("fittrack.db")));
        assertTrue(Files.readString(result.backup().resolve("fittrack.properties")).contains("MASTER_KEY="));

        AppConfig config = AppConfig.get();
        Database.init(config.dbFile);
        User user = UserRepository.findByEmail("alt@test.de");
        assertNotNull(user);
        assertEquals("Aus Node", user.profile().get("name").asText());
        assertNull(UserRepository.findByEmail("neu@test.de"));
        // Übrige Einstellungen bleiben erhalten, nur der Schlüssel wurde ersetzt
        assertEquals(7, config.aiDailyLimit);
        List<String> keys = Files.readAllLines(config.configFile).stream().filter(l -> l.startsWith("MASTER_KEY=")).toList();
        assertEquals(List.of(ImportNodeData.envValue(nodeProject.resolve(".env"), "MASTER_KEY")).toString(),
                keys.stream().map(l -> l.substring("MASTER_KEY=".length())).toList().toString());
    }
}
