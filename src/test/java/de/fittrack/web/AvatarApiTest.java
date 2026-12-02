package de.fittrack.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.db.Database;
import de.fittrack.domain.AvatarCatalog;
import de.fittrack.domain.Dates;
import de.fittrack.lib.ImageInfo;
import de.fittrack.lib.Json;
import de.fittrack.repository.AvatarRepository;
import de.fittrack.repository.UserRepository;
import de.fittrack.repository.WorkoutRepository;
import de.fittrack.testsupport.ApiClient;
import de.fittrack.testsupport.TestServer;
import de.fittrack.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Profilbild: Avatar gestalten, Foto hochladen, Objekte per Serie freischalten (Admins haben alle). */
class AvatarApiTest {

    private static String base;

    @BeforeAll
    static void start() {
        System.setProperty("java.awt.headless", "true"); // die Testbilder entstehen mit ImageIO
        base = TestServer.start();
    }

    private static byte[] image(String format, int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) for (int y = 0; y < height; y++) img.setRGB(x, y, new Color(x % 256, y % 256, 120).getRGB());
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            assertTrue(ImageIO.write(img, format, out));
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String dataUrl(String type, byte[] bytes) {
        return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    private static JsonNode item(JsonNode overview, String id) {
        for (JsonNode item : overview.get("items")) if (id.equals(item.get("id").asText())) return item;
        throw new AssertionError("Objekt fehlt: " + id);
    }

    private static void logFood(TestUsers.TestUser u, String date) {
        assertEquals(201, u.api().call("POST", "/nutrition/log", Json.obj("date", date, "meal", "breakfast",
                "foodRef", "mock:haferflocken", "grams", 60)).status());
    }

    @Test
    void standardSindInitialenUndAlleObjekteGesperrt() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-start@test.de");
        JsonNode user = u.api().call("GET", "/profile").data().get("user");
        assertEquals("initials", user.get("avatar").get("mode").asText());
        assertTrue(user.get("avatar").get("photo").isNull());
        assertFalse(user.get("profile").has("avatar"), "Avatar steht als eigenes Feld neben dem Profil");

        ApiClient.Response res = u.api().call("GET", "/avatar");
        assertEquals(200, res.status(), res.text());
        JsonNode data = res.data();
        assertEquals(AvatarCatalog.ITEMS.size(), data.get("items").size());
        for (JsonNode item : data.get("items")) assertFalse(item.get("unlocked").asBoolean(), item.get("id").asText());
        assertEquals(0, data.get("streaks").get("nutrition").get("current").asInt());
        assertEquals(0, data.get("streaks").get("training").get("best").asInt());
        assertEquals(2, data.get("streaks").get("training").get("daysPerWeek").asInt());
        assertFalse(data.get("allUnlocked").asBoolean());
        assertEquals(0, data.get("newlyUnlocked").size());
    }

    @Test
    void avatarSpeichernUndUngueltigeWerteAblehnen() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-save@test.de");
        ApiClient.Response saved = u.api().call("PUT", "/avatar", Json.obj("mode", "avatar", "skin", "s5", "hair", "afro",
                "hairColor", "black", "eyes", "wink", "background", "mint"));
        assertEquals(200, saved.status(), saved.text());
        JsonNode avatar = saved.data().get("user").get("avatar");
        assertEquals("avatar", avatar.get("mode").asText());
        assertEquals("s5", avatar.get("skin").asText());
        assertEquals("afro", avatar.get("hair").asText());
        assertEquals("wink", avatar.get("eyes").asText());
        assertEquals("mint", avatar.get("background").asText());

        // Nur das geänderte Feld mitschicken: der Rest bleibt
        JsonNode changed = u.api().call("PUT", "/avatar", Json.obj("background", "ink")).data().get("user").get("avatar");
        assertEquals("ink", changed.get("background").asText());
        assertEquals("afro", changed.get("hair").asText());

        assertEquals(400, u.api().call("PUT", "/avatar", Json.obj("skin", "gruen")).status());
        assertEquals(400, u.api().call("PUT", "/avatar", Json.obj("hair", "<svg onload=alert(1)>")).status());
        assertEquals(400, u.api().call("PUT", "/avatar", Json.obj("mode", "photo")).status(), "ohne Foto kein Foto-Modus");

        // Profil speichern lässt den Avatar unberührt, und über /profile lässt sich keiner einschleusen
        JsonNode user = u.api().call("PUT", "/profile", Json.obj("name", "Neuer Name", "avatar", Json.obj("skin", "s1"))).data().get("user");
        assertEquals("Neuer Name", user.get("profile").get("name").asText());
        assertEquals("s5", user.get("avatar").get("skin").asText());
        assertEquals("ink", user.get("avatar").get("background").asText());
    }

    @Test
    void gesperrteObjekteSindNurFuerAdminsSofortFrei() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-admin@test.de");
        ApiClient.Response locked = u.api().call("PUT", "/avatar", Json.obj("items", Json.obj("headwear", "cap")));
        assertEquals(403, locked.status(), locked.text());
        assertTrue(locked.data().get("error").asText().contains("Cap"));
        assertEquals(400, u.api().call("PUT", "/avatar", Json.obj("items", Json.obj("eyewear", "cap"))).status(), "falscher Platz");
        assertEquals(400, u.api().call("PUT", "/avatar", Json.obj("items", Json.obj("schuhe", "cap"))).status(), "unbekannter Platz");
        assertEquals(400, u.api().call("PUT", "/avatar", Json.obj("items", Json.obj("headwear", "helm"))).status(), "unbekanntes Objekt");

        UserRepository.setRole(u.id(), "admin");
        JsonNode overview = u.api().call("GET", "/avatar").data();
        assertTrue(overview.get("allUnlocked").asBoolean());
        for (JsonNode item : overview.get("items")) {
            assertTrue(item.get("unlocked").asBoolean(), item.get("id").asText());
            assertFalse(item.get("earned").asBoolean(), "frei durch die Rolle, nicht verdient");
        }
        assertEquals(0, overview.get("newlyUnlocked").size());
        JsonNode avatar = u.api().call("PUT", "/avatar", Json.obj("mode", "avatar",
                "items", Json.obj("headwear", "crown", "eyewear", "sunglasses_fast", "extra", "medal"))).data().get("user").get("avatar");
        assertEquals("crown", avatar.get("items").get("headwear").asText());
        assertEquals("sunglasses_fast", avatar.get("items").get("eyewear").asText());
        assertEquals("medal", avatar.get("items").get("extra").asText());

        // Objekt wieder abnehmen
        avatar = u.api().call("PUT", "/avatar", Json.obj("items", Json.obj("headwear", null))).data().get("user").get("avatar");
        assertTrue(avatar.get("items").get("headwear").isNull());
        assertEquals("medal", avatar.get("items").get("extra").asText());
    }

    @Test
    void ernaehrungsSerieSchaltetObjekteDauerhaftFrei() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-food@test.de");
        String today = Dates.todayIso();
        logFood(u, Dates.addDays(today, -2));
        logFood(u, Dates.addDays(today, -1));
        JsonNode before = u.api().call("GET", "/avatar").data();
        assertEquals(2, before.get("streaks").get("nutrition").get("current").asInt());
        assertFalse(before.get("streaks").get("nutrition").get("doneToday").asBoolean());
        assertFalse(item(before, "glasses_round").get("unlocked").asBoolean());
        assertEquals(2, item(before, "glasses_round").get("progress").asInt());

        logFood(u, today);
        JsonNode data = u.api().call("GET", "/avatar").data();
        assertEquals(3, data.get("streaks").get("nutrition").get("current").asInt());
        assertEquals(3, data.get("streaks").get("nutrition").get("best").asInt());
        assertTrue(data.get("streaks").get("nutrition").get("doneToday").asBoolean());
        assertTrue(item(data, "glasses_round").get("unlocked").asBoolean());
        assertNotNull(item(data, "glasses_round").get("unlockedAt").textValue());
        assertEquals(1, data.get("newlyUnlocked").size());
        assertEquals("Runde Brille", data.get("newlyUnlocked").get(0).get("label").asText());
        assertFalse(item(data, "cap").get("unlocked").asBoolean());
        assertEquals(3, item(data, "cap").get("progress").asInt());

        // „Neu“ wird genau einmal gemeldet
        assertEquals(0, u.api().call("GET", "/avatar").data().get("newlyUnlocked").size());

        assertEquals(200, u.api().call("PUT", "/avatar", Json.obj("mode", "avatar", "items", Json.obj("eyewear", "glasses_round"))).status());
        assertEquals(403, u.api().call("PUT", "/avatar", Json.obj("items", Json.obj("headwear", "cap"))).status());

        // Reißt die Serie (oder werden Einträge gelöscht), bleibt das Objekt
        Database.update("DELETE FROM food_log WHERE user_id = ?", u.id());
        JsonNode after = u.api().call("GET", "/avatar").data();
        assertEquals(0, after.get("streaks").get("nutrition").get("current").asInt());
        assertTrue(item(after, "glasses_round").get("unlocked").asBoolean());
        assertTrue(item(after, "glasses_round").get("earned").asBoolean());
        assertEquals("glasses_round", after.get("avatar").get("items").get("eyewear").asText());
    }

    @Test
    void trainingsSerieZaehltWochenMitZweiTrainingstagen() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-training@test.de");
        String lastMonday = Dates.addDays(Dates.startOfWeek(Dates.todayIso()), -7);
        for (int offset : new int[] {-7, -5, 0, 2}) {
            WorkoutRepository.createWorkout(u.id(), Json.obj("date", Dates.addDays(lastMonday, offset), "sport", "run",
                    "source", "manual", "durationMin", 40));
        }
        JsonNode data = u.api().call("GET", "/avatar").data();
        JsonNode training = data.get("streaks").get("training");
        assertEquals(2, training.get("current").asInt(), "die laufende Woche darf noch offen sein");
        assertEquals(2, training.get("best").asInt());
        assertEquals(0, training.get("daysThisWeek").asInt());
        assertTrue(item(data, "headband").get("unlocked").asBoolean());
        assertTrue(item(data, "towel").get("unlocked").asBoolean());
        assertFalse(item(data, "sunglasses_fast").get("unlocked").asBoolean());
        assertEquals(2, item(data, "sunglasses_fast").get("progress").asInt());
        assertEquals(2, data.get("newlyUnlocked").size());
        assertEquals(200, u.api().call("PUT", "/avatar", Json.obj("items", Json.obj("headwear", "headband", "extra", "towel"))).status());
        // Der Hintergrund Neon-Lime braucht 6 Wochen Training
        ApiClient.Response lime = u.api().call("PUT", "/avatar", Json.obj("background", "lime"));
        assertEquals(403, lime.status(), lime.text());
        assertTrue(lime.data().get("error").asText().contains("Neon-Lime"));
        assertFalse(item(data, "bg_lime").get("unlocked").asBoolean());
        assertEquals("background", item(data, "bg_lime").get("slot").asText());
    }

    @Test
    void hintergrundNeonLimeNachSechsWochenTrainingUndFuerAdminsSofort() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-lime@test.de");
        String thisMonday = Dates.startOfWeek(Dates.todayIso());
        for (int week = 1; week <= 6; week++) {
            String monday = Dates.addDays(thisMonday, -7 * week);
            for (int day : new int[] {0, 3}) {
                WorkoutRepository.createWorkout(u.id(), Json.obj("date", Dates.addDays(monday, day), "sport", "run", "source", "manual", "durationMin", 30));
            }
        }
        JsonNode data = u.api().call("GET", "/avatar").data();
        assertEquals(6, data.get("streaks").get("training").get("current").asInt());
        assertTrue(item(data, "bg_lime").get("unlocked").asBoolean());
        JsonNode avatar = u.api().call("PUT", "/avatar", Json.obj("mode", "avatar", "background", "lime")).data().get("user").get("avatar");
        assertEquals("lime", avatar.get("background").asText());
        // Andere Änderungen lassen den Hintergrund stehen, Objekte im Hintergrund-Platz gibt es nicht
        assertEquals("lime", u.api().call("PUT", "/avatar", Json.obj("skin", "s4")).data().get("user").get("avatar").get("background").asText());
        assertEquals(400, u.api().call("PUT", "/avatar", Json.obj("items", Json.obj("background", "bg_lime"))).status());
        // „Alle Daten zurücksetzen“ nimmt auch den Hintergrund
        assertEquals(200, u.api().call("POST", "/profile/demo-data/clear", Json.obj("password", TestUsers.PASSWORD)).status());
        assertEquals("sand", u.api().call("GET", "/avatar").data().get("avatar").get("background").asText());

        TestUsers.TestUser admin = TestUsers.create(base, "avatar-lime-admin@test.de");
        UserRepository.setRole(admin.id(), "admin");
        assertEquals(200, admin.api().call("PUT", "/avatar", Json.obj("background", "lime")).status());
    }

    @Test
    void fotoHochladenAusliefernUndLoeschen() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-photo@test.de");
        TestUsers.TestUser other = TestUsers.create(base, "avatar-photo-2@test.de");
        byte[] png = image("png", 96, 96);
        assertEquals(404, u.api().call("GET", "/avatar/photo").status());

        ApiClient.Response up = u.api().call("PUT", "/avatar/photo", Json.obj("image", dataUrl("image/png", png)));
        assertEquals(200, up.status(), up.text());
        JsonNode avatar = up.data().get("user").get("avatar");
        assertEquals("photo", avatar.get("mode").asText());
        assertNotNull(avatar.get("photo").textValue());

        ApiClient.Response got = u.api().call("GET", "/avatar/photo");
        assertEquals(200, got.status());
        assertEquals("image/png", got.headers().firstValue("content-type").orElse(""));
        assertEquals(String.valueOf(png.length), got.headers().firstValue("content-length").orElse(""));
        assertEquals("no-store", got.headers().firstValue("cache-control").orElse(""));
        assertEquals("nosniff", got.headers().firstValue("x-content-type-options").orElse(""));
        assertArrayEquals(png, AvatarRepository.findPhoto(u.id()).bytes());
        // In der Datenbank liegt das Bild verschlüsselt
        String stored = Database.queryOne("SELECT data_enc FROM profile_photos WHERE user_id = ?", rs -> rs.getString(1), u.id());
        assertTrue(stored.startsWith("v1."), stored.substring(0, 12));
        // Jeder sieht nur sein eigenes Bild
        assertEquals(404, other.api().call("GET", "/avatar/photo").status());

        // Ein neues Foto ersetzt das alte; zwischen Avatar und Foto lässt sich wechseln
        byte[] jpeg = image("jpg", 128, 128);
        assertEquals(200, u.api().call("PUT", "/avatar/photo", Json.obj("image", dataUrl("image/jpeg", jpeg))).status());
        assertEquals("image/jpeg", u.api().call("GET", "/avatar/photo").headers().firstValue("content-type").orElse(""));
        assertEquals(1, Database.queryLong("SELECT COUNT(*) FROM profile_photos WHERE user_id = ?", u.id()));
        assertEquals("avatar", u.api().call("PUT", "/avatar", Json.obj("mode", "avatar")).data().get("user").get("avatar").get("mode").asText());
        assertEquals("photo", u.api().call("PUT", "/avatar", Json.obj("mode", "photo")).data().get("user").get("avatar").get("mode").asText());

        JsonNode export = u.api().call("GET", "/profile/export").data().get("avatar");
        assertEquals("photo", export.get("settings").get("mode").asText());
        assertEquals("image/jpeg", export.get("photo").get("type").asText());
        assertArrayEquals(jpeg, Base64.getDecoder().decode(export.get("photo").get("dataBase64").asText()));

        JsonNode deleted = u.api().call("DELETE", "/avatar/photo").data().get("user").get("avatar");
        assertEquals("initials", deleted.get("mode").asText());
        assertTrue(deleted.get("photo").isNull());
        assertEquals(404, u.api().call("GET", "/avatar/photo").status());
        assertNull(AvatarRepository.findPhoto(u.id()));
    }

    @Test
    void nurEchteBilderInVernuenftigerGroesseWerdenAngenommen() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-check@test.de");
        byte[] png = image("png", 96, 96);
        byte[] text = "<svg xmlns='http://www.w3.org/2000/svg' onload='alert(1)'/>".getBytes(StandardCharsets.UTF_8);

        assertEquals(400, u.api().call("PUT", "/avatar/photo", Json.obj()).status(), "Bild fehlt");
        assertEquals(400, u.api().call("PUT", "/avatar/photo", Json.obj("image", dataUrl("image/svg+xml", text))).status(), "SVG");
        assertEquals(400, u.api().call("PUT", "/avatar/photo", Json.obj("image", dataUrl("image/png", text))).status(), "Text als PNG");
        assertEquals(400, u.api().call("PUT", "/avatar/photo", Json.obj("image", dataUrl("image/jpeg", png))).status(), "PNG als JPEG");
        assertEquals(400, u.api().call("PUT", "/avatar/photo", Json.obj("image", "data:image/png;base64,###")).status(), "kein Base64");
        assertEquals(400, u.api().call("PUT", "/avatar/photo", Json.obj("image", dataUrl("image/png", image("png", 16, 16)))).status(), "zu klein");
        assertEquals(400, u.api().call("PUT", "/avatar/photo", Json.obj("image", dataUrl("image/png", image("png", 1200, 64)))).status(), "zu breit");
        byte[] huge = new byte[600 * 1024];
        System.arraycopy(png, 0, huge, 0, png.length);
        assertEquals(413, u.api().call("PUT", "/avatar/photo", Json.obj("image", dataUrl("image/png", huge))).status(), "zu groß");

        assertEquals(0, Database.queryLong("SELECT COUNT(*) FROM profile_photos WHERE user_id = ?", u.id()));
        assertEquals("initials", u.api().call("GET", "/profile").data().get("user").get("avatar").get("mode").asText());
    }

    @Test
    void bildkopfWirdOhneBildbibliothekGelesen() {
        ImageInfo png = ImageInfo.read(image("png", 96, 64));
        assertEquals("image/png", png.type());
        assertEquals(96, png.width());
        assertEquals(64, png.height());
        ImageInfo jpeg = ImageInfo.read(image("jpg", 200, 120));
        assertEquals("image/jpeg", jpeg.type());
        assertEquals(200, jpeg.width());
        assertEquals(120, jpeg.height());
        assertNull(ImageInfo.read("GIF89a".getBytes(StandardCharsets.US_ASCII)));
        assertNull(ImageInfo.read(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}));
        assertNull(ImageInfo.read(new byte[0]));
        assertNull(ImageInfo.read(null));
    }

    @Test
    void allesZuruecksetzenNimmtAuchDieVerdientenObjekte() {
        TestUsers.TestUser u = TestUsers.create(base, "avatar-reset@test.de");
        String today = Dates.todayIso();
        for (int i = 0; i < 3; i++) logFood(u, Dates.addDays(today, -i));
        assertTrue(item(u.api().call("GET", "/avatar").data(), "glasses_round").get("unlocked").asBoolean());
        assertEquals(200, u.api().call("PUT", "/avatar", Json.obj("mode", "avatar", "skin", "s4",
                "items", Json.obj("eyewear", "glasses_round"))).status());
        JsonNode export = u.api().call("GET", "/profile/export").data().get("avatar");
        assertEquals("glasses_round", export.get("unlockedItems").get(0).get("item").asText());
        assertTrue(export.get("photo").isNull());

        assertEquals(200, u.api().call("POST", "/profile/demo-data/clear", Json.obj("password", TestUsers.PASSWORD)).status());
        JsonNode data = u.api().call("GET", "/avatar").data();
        assertFalse(item(data, "glasses_round").get("unlocked").asBoolean());
        assertTrue(data.get("avatar").get("items").get("eyewear").isNull(), "abgenommen");
        assertEquals("s4", data.get("avatar").get("skin").asText(), "der Avatar selbst bleibt");
        assertEquals(0, data.get("newlyUnlocked").size());
    }

    @Test
    void ohneAnmeldungGibtEsNichts() {
        ApiClient anonymous = new ApiClient(base);
        assertEquals(401, anonymous.call("GET", "/avatar").status());
        assertEquals(401, anonymous.call("GET", "/avatar/photo").status());
        assertEquals(401, anonymous.call("PUT", "/avatar", Json.obj("mode", "avatar")).status());
    }
}
