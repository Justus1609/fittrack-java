package de.fittrack.cli;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.config.AppConfig;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.DashboardService;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Demo-Daten und Admin-Werkzeug laufen gegen eine eigene Test-Datenbank. */
class CliTest {

    @BeforeAll
    static void init() {
        TestServer.prepareHome(Map.of());
        Database.init(AppConfig.load().dbFile);
    }

    @Test
    void demoDatenWerdenAngelegtUndSindAuswertbar() throws Exception {
        SeedDemo.run();
        User demo = UserRepository.findByEmail(SeedDemo.EMAIL);
        assertEquals("approved", demo.aiStatus());
        JsonNode plans = PlanRepository.listPlans(demo.id()).get(0);
        assertEquals("template", plans.get("provider").asText()); // Seeden ruft nie die KI auf
        assertTrue(plans.get("doneCount").asInt() > 0);
        JsonNode dash = DashboardService.dashboardData(demo.id(), Dates.todayIso());
        assertTrue(dash.get("fitnessAge").get("available").asBoolean());
        assertEquals("Apple Watch", dash.get("fitnessAge").get("source").asText());
        assertTrue(dash.get("training").get("goal").get("daysLeft").asInt() > 0);
        assertEquals("admin", UserRepository.findByEmail(SeedDemo.ADMIN_EMAIL).role());

        // Erneutes Seeden ersetzt die Demo-Konten statt sie zu verdoppeln
        long before = Database.queryLong("SELECT COUNT(*) FROM users");
        SeedDemo.run();
        assertEquals(before, Database.queryLong("SELECT COUNT(*) FROM users"));
    }

    @Test
    void makeAdminMachtEinKontoZumAdmin() {
        assertFalse(MakeAdmin.run("niemand@test.de"));
        UserRepository.createUser("chef2@test.de", "x", de.fittrack.lib.Json.obj("name", "Chef"), Dates.nowIso());
        assertTrue(MakeAdmin.run("chef2@test.de"));
        assertTrue(UserRepository.findByEmail("chef2@test.de").isAdmin());
    }
}
