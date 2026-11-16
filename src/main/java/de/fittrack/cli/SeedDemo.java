package de.fittrack.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.AvatarService;
import de.fittrack.service.DemoDataService;
import de.fittrack.service.InsightDemoData;

import java.util.List;

/**
 * Legt Demo-Zugänge mit realistischen Daten an (Port von scripts/seed-demo.js):
 * 90 Tage Körperdaten, ein laufender Halbmarathon-Plan, Ernährungstagebuch der letzten 14 Tage
 * und ein Essensplan. Vorhandene Demo-Konten werden vorher gelöscht, eigene Konten bleiben unberührt.
 * Die Zugangsdaten stehen in der README (sie werden hier bewusst nicht ausgegeben).
 *
 * Aufruf: ./mvnw -q compile exec:java -Dexec.mainClass=de.fittrack.cli.SeedDemo
 *
 * Die Daten selbst erzeugt {@link DemoDataService}, derselbe Code wie hinter dem Knopf
 * „Beispieldaten laden“ im Profil. Pläne kommen immer vom Vorlagen-Generator (keine API-Kosten).
 */
public final class SeedDemo {

    static final String EMAIL = "demo@fittrack.local";
    static final String ADMIN_EMAIL = "admin@fittrack.local";
    // Feste Demo-Passwörter wie im Original (siehe README) – nur für lokale Vorführungen
    private static final String PASSWORD = "Demo1234!";
    private static final String ADMIN_PASSWORD = "Admin1234!";

    private SeedDemo() {
    }

    public static void main(String[] args) throws Exception {
        AppConfig config = AppConfig.load();
        Database.init(config.dbFile);
        try {
            run();
        } finally {
            Database.close();
        }
    }

    private static long createSimpleUser(String email, String password, String name, ObjectNode extra) {
        ObjectNode profile = Json.obj("name", name, "birthDate", "1998-08-21", "sex", "female", "calcBasis", "average", "heightCm", 170,
                "activityLevel", "light", "nutritionGoal", "maintain");
        profile.setAll(extra);
        return UserRepository.createUser(email, Crypto.hashPassword(password), profile, Dates.nowIso());
    }

    private static void avatar(long userId, String skin, String hair, String hairColor, String eyes, String background, ObjectNode items) {
        AvatarService.save(UserRepository.findById(userId), Json.obj("mode", "avatar", "skin", skin, "hair", hair,
                "hairColor", hairColor, "eyes", eyes, "background", background, "items", items));
    }

    public static void run() throws Exception {
        // Vorhandene Demo-Konten entfernen (eigene Konten bleiben unberührt)
        for (String email : List.of(EMAIL, ADMIN_EMAIL, "lena@fittrack.local", "tom@fittrack.local")) {
            User existing = UserRepository.findByEmail(email);
            if (existing != null) UserRepository.deleteUser(existing.id());
        }

        long adminId = createSimpleUser(ADMIN_EMAIL, ADMIN_PASSWORD, "Admin FitTrack", Json.obj());
        UserRepository.setRole(adminId, "admin");
        UserRepository.setAiStatus(adminId, "approved");
        InsightDemoData.seed(adminId); // Beispielfragen mit 6 Wochen Antworten, damit Insights sofort Muster zeigt
        long lenaId = createSimpleUser("lena@fittrack.local", "Lena1234!", "Lena Beispiel", Json.obj());
        long tomId = createSimpleUser("tom@fittrack.local", "Tom12345!", "Tom Test", Json.obj("sex", "male", "heightCm", 184));

        long userId = UserRepository.createUser(EMAIL, Crypto.hashPassword(PASSWORD), Json.obj(
                "name", "Alex Demo", "birthDate", "1993-05-14", "sex", "male", "calcBasis", "average", "heightCm", 181,
                "activityLevel", "light", "nutritionGoal", "lose_slow", "targetWeightKg", 78), Dates.nowIso());
        ObjectNode summary = DemoDataService.seed(userId);
        UserRepository.setAiStatus(userId, "approved");

        // Profilbilder: Der Demo-Nutzer trägt, was seine Serien freigeschaltet haben (14 Tage Tagebuch, 6 Wochen Training),
        // der Admin hat alle Objekte, Lena und Tom haben einen Avatar ohne Objekte.
        ObjectNode worn = Json.obj();
        for (JsonNode item : AvatarService.overview(UserRepository.findById(userId)).get("items")) {
            boolean wanted = List.of("cap", "sunglasses_fast").contains(item.get("id").asText());
            if (wanted && item.get("unlocked").asBoolean()) worn.set(item.get("slot").asText(), item.get("id"));
        }
        // 7 Wochen Training in Folge: Der Hintergrund in Neon-Lime (ab 6 Wochen) ist freigeschaltet
        avatar(userId, "s3", "short", "darkbrown", "focused", "lime", worn);
        avatar(adminId, "s2", "side", "gray", "relaxed", "ink", Json.obj("headwear", "crown", "eyewear", "aviator", "extra", "chain"));
        avatar(lenaId, "s1", "long", "blond", "lashes", "rose", Json.obj());
        avatar(tomId, "s5", "curly", "black", "smile", "mint", Json.obj());

        System.out.println("Demo-Zugänge angelegt (Zugangsdaten siehe README):");
        System.out.println("  Nutzer (KI freigegeben): " + EMAIL);
        System.out.println("  Admin:                   " + ADMIN_EMAIL);
        System.out.println("  Wartende KI-Anfragen:    lena@fittrack.local, tom@fittrack.local");
        System.out.println("  Plan: " + summary.get("plan").get("title").asText() + " (" + summary.get("plan").get("sessions").asInt() + " Einheiten, "
                + summary.get("plan").get("done").asInt() + " erledigt), Wettkampf am " + summary.get("plan").get("eventDate").asText());
        System.out.println("  Tagebuch: " + summary.get("foodLogEntries").asInt() + " Einträge, 90 Tage Körperdaten, 1 Essensplan");
    }
}
