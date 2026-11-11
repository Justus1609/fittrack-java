package de.fittrack.cli;

import de.fittrack.config.AppConfig;
import de.fittrack.db.Database;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;

import java.util.Locale;

/**
 * Macht ein bestehendes Konto zum Admin (inkl. KI-Zugriff) – Port von scripts/make-admin.js.
 *
 * Aufruf: ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.MakeAdmin -Dexec.args="deine@email.de"
 * (nutzt dieselbe Konfiguration und Datenbank wie Tomcat, also ~/.fittrack/)
 */
public final class MakeAdmin {

    private MakeAdmin() {
    }

    public static void main(String[] args) {
        String email = args.length > 0 ? args[0].trim().toLowerCase(Locale.ROOT) : "";
        if (email.isEmpty()) {
            System.err.println("Bitte E-Mail angeben: -Dexec.args=\"deine@email.de\"");
            System.exit(1);
        }
        AppConfig config = AppConfig.load();
        Database.init(config.dbFile);
        try {
            System.exit(run(email) ? 0 : 1);
        } finally {
            Database.close();
        }
    }

    /** @return false, wenn es kein Konto mit der E-Mail gibt */
    public static boolean run(String email) {
        User user = UserRepository.findByEmail(email);
        if (user == null) {
            System.err.println("Kein Konto mit der E-Mail " + email + " gefunden. Bitte zuerst in FitTrack registrieren.");
            return false;
        }
        UserRepository.setRole(user.id(), "admin");
        UserRepository.setAiStatus(user.id(), "approved");
        System.out.println(user.profile().path("name").asText("Konto") + " (" + email + ") ist jetzt Admin und hat KI-Zugriff.");
        return true;
    }
}
