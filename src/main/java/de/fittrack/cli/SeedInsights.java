package de.fittrack.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.db.Database;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.InsightDemoData;

import java.util.Locale;

/**
 * Legt für ein bestehendes Konto Beispielfragen im Tages-Check-in und 6 Wochen Antworten an (siehe {@link InsightDemoData}).
 * Vorhandene Antworten und Messwerte bleiben unverändert.
 *
 * Aufruf: ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.SeedInsights -Dexec.args="deine@email.de"
 *         ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.SeedInsights -Dexec.args="--admin"   (erstes Admin-Konto)
 */
public final class SeedInsights {

    private SeedInsights() {
    }

    public static void main(String[] args) {
        String arg = args.length > 0 ? args[0].trim().toLowerCase(Locale.ROOT) : "";
        if (arg.isEmpty()) {
            System.err.println("Bitte E-Mail oder --admin angeben: -Dexec.args=\"deine@email.de\"");
            System.exit(1);
        }
        AppConfig config = AppConfig.load();
        Database.init(config.dbFile);
        try {
            System.exit(run(arg) ? 0 : 1);
        } finally {
            Database.close();
        }
    }

    /** @return false, wenn es das Konto nicht gibt */
    public static boolean run(String emailOrAdmin) {
        User user;
        if ("--admin".equals(emailOrAdmin)) {
            Long id = Database.queryOne("SELECT id FROM users WHERE role = 'admin' ORDER BY id LIMIT 1", rs -> rs.getLong(1));
            user = id == null ? null : UserRepository.findById(id);
        } else {
            user = UserRepository.findByEmail(emailOrAdmin);
        }
        if (user == null) {
            System.err.println("Kein passendes Konto gefunden.");
            return false;
        }
        ObjectNode r = InsightDemoData.seed(user.id());
        System.out.println("Tages-Check-in für " + user.profile().path("name").asText("Konto") + ": "
                + r.get("questionsCreated").asInt() + " Fragen neu, " + r.get("answers").asInt() + " Antworten ("
                + r.get("from").asText() + " bis " + r.get("to").asText() + ")"
                + (r.get("metrics").asInt() > 0 ? ", " + r.get("metrics").asInt() + " fehlende Messwerte ergänzt" : ", Antworten passend zu vorhandenen Messwerten"));
        return true;
    }
}
