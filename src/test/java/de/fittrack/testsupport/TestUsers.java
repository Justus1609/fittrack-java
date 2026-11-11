package de.fittrack.testsupport;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.SessionRepository;
import de.fittrack.repository.UserRepository;

/**
 * Legt Testkonten direkt in der Datenbank an und meldet sie an, ohne /auth/register aufzurufen.
 * So zählen sie nicht gegen das Rate-Limit für Anmeldungen (20 pro 15 Minuten und IP-Adresse).
 */
public final class TestUsers {

    public static final String PASSWORD = "sicher12345";

    private TestUsers() {
    }

    public record TestUser(long id, String email, ApiClient api) {
    }

    public static TestUser create(String base, String email) {
        ObjectNode profile = Json.obj("name", "Testperson", "birthDate", "1990-05-05", "sex", "female", "calcBasis", "average",
                "heightCm", 170, "activityLevel", "light", "nutritionGoal", "maintain");
        long id = UserRepository.createUser(email, Crypto.hashPassword(PASSWORD), profile, Dates.nowIso());
        MetricRepository.upsertMetric(id, Dates.todayIso(), "weight", 64, "manual");
        SessionRepository.NewSession session = SessionRepository.createSession(id, 7, "Testgerät");
        return new TestUser(id, email, new ApiClient(base).withSession(session.token()));
    }
}
