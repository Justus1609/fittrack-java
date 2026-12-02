package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.AvatarCatalog;
import de.fittrack.domain.AvatarCatalog.Item;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.ImageInfo;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.AvatarRepository;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.repository.WorkoutRepository;

import java.util.Base64;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Profilbild eines Nutzers: Anfangsbuchstaben, gezeichneter Avatar oder eigenes Foto – und die Objekte
 * für den Avatar, die es für Serien gibt (Tage in Folge mit Ernährungstagebuch, Wochen in Folge mit Training).
 *
 * Regeln:
 *  - Ein Objekt ist freigeschaltet, sobald die längste Serie seine Schwelle erreicht hat. Die Freischaltung
 *    wird gespeichert und bleibt, auch wenn die Serie später reißt oder alte Einträge gelöscht werden.
 *  - Admins haben immer alle Objekte.
 *  - Die Einstellungen liegen verschlüsselt im Profil (Schlüssel "avatar"), das Foto verschlüsselt in profile_photos.
 */
public final class AvatarService {

    /** Größte Bilddatei. Das Frontend verkleinert Fotos vor dem Hochladen auf 320 × 320 Pixel (rund 30 KB). */
    public static final int MAX_PHOTO_BYTES = 500 * 1024;
    private static final int MIN_PHOTO_SIDE = 64;
    private static final int MAX_PHOTO_SIDE = 1024;
    private static final List<String> PHOTO_TYPES = List.of("image/jpeg", "image/png");

    private AvatarService() {
    }

    // ------------------------------------------------------------------ Einstellungen

    /** Vollständige Einstellungen eines Nutzers; fehlende oder unbekannte Werte werden durch den Standard ersetzt. */
    public static ObjectNode config(User user) {
        return normalize(user.profile().get("avatar"));
    }

    static ObjectNode normalize(JsonNode stored) {
        String photo = Json.str(stored, "photo");
        String mode = pick(stored, "mode", AvatarCatalog.MODES, "initials");
        if (mode.equals("photo") && photo == null) mode = "initials";
        ObjectNode items = Json.obj();
        JsonNode storedItems = stored == null ? null : stored.get("items");
        for (String slot : AvatarCatalog.SLOTS) {
            Item item = AvatarCatalog.item(Json.str(storedItems, slot));
            items.put(slot, item != null && item.slot().equals(slot) ? item.id() : null);
        }
        ObjectNode out = Json.obj();
        out.put("mode", mode);
        out.put("skin", pick(stored, "skin", AvatarCatalog.SKIN_TONES, "s2"));
        out.put("hair", pick(stored, "hair", AvatarCatalog.HAIR_STYLES, "short"));
        out.put("hairColor", pick(stored, "hairColor", AvatarCatalog.HAIR_COLORS, "brown"));
        out.put("eyes", pick(stored, "eyes", AvatarCatalog.EYES, "round"));
        out.put("background", pick(stored, "background", AvatarCatalog.BACKGROUNDS, "sand"));
        out.set("items", items);
        // Zeitpunkt des hochgeladenen Fotos (zugleich Versionsnummer der Bildadresse) oder null
        out.put("photo", photo);
        return out;
    }

    private static String pick(JsonNode stored, String field, List<String> allowed, String fallback) {
        String value = Json.str(stored, field);
        return value != null && allowed.contains(value) ? value : fallback;
    }

    private static void store(User user, ObjectNode config) {
        ObjectNode profile = user.profile().deepCopy();
        profile.set("avatar", config);
        UserRepository.updateProfile(user.id(), profile);
    }

    /**
     * Ändert die Einstellungen. Es müssen nur die Felder mitkommen, die sich ändern.
     * Objekte, die der Nutzer noch nicht freigeschaltet hat, werden mit 403 abgelehnt.
     */
    public static ObjectNode save(User user, ObjectNode body) {
        ObjectNode next = config(user);
        change(next, body, "mode", "Darstellung", AvatarCatalog.MODES);
        change(next, body, "skin", "Hautfarbe", AvatarCatalog.SKIN_TONES);
        change(next, body, "hair", "Frisur", AvatarCatalog.HAIR_STYLES);
        change(next, body, "hairColor", "Haarfarbe", AvatarCatalog.HAIR_COLORS);
        change(next, body, "eyes", "Augenpartie", AvatarCatalog.EYES);
        change(next, body, "background", "Hintergrund", AvatarCatalog.BACKGROUNDS);
        Item lockedBackground = AvatarCatalog.backgroundItem(next.get("background").asText());
        boolean backgroundChanged = body.has("background") && !next.get("background").equals(config(user).get("background"));
        Set<String> allowed = null;
        if (lockedBackground != null && backgroundChanged) {
            allowed = unlockedIds(user);
            if (!allowed.contains(lockedBackground.id())) throw HttpError.forbidden("„" + lockedBackground.label() + "“ ist noch nicht freigeschaltet.");
        }

        if (body.has("items")) {
            ObjectNode wanted = Validate.object(body.get("items"), "Objekte");
            if (allowed == null) allowed = unlockedIds(user);
            ObjectNode items = (ObjectNode) next.get("items");
            for (Iterator<Map.Entry<String, JsonNode>> it = wanted.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> entry = it.next();
                String slot = entry.getKey();
                if (!AvatarCatalog.SLOTS.contains(slot)) throw HttpError.badRequest("Objekte hat einen ungültigen Wert.");
                if (Validate.isEmpty(entry.getValue())) {
                    items.putNull(slot);
                    continue;
                }
                Item item = entry.getValue().isTextual() ? AvatarCatalog.item(entry.getValue().textValue()) : null;
                if (item == null || !item.slot().equals(slot)) throw HttpError.badRequest("Objekte hat einen ungültigen Wert.");
                if (!allowed.contains(item.id())) throw HttpError.forbidden("„" + item.label() + "“ ist noch nicht freigeschaltet.");
                items.put(slot, item.id());
            }
        }
        if (next.get("mode").asText().equals("photo") && next.get("photo").isNull()) {
            throw HttpError.badRequest("Lade zuerst ein Foto hoch.");
        }
        store(user, next);
        return next;
    }

    private static void change(ObjectNode config, ObjectNode body, String field, String label, List<String> allowed) {
        String value = Validate.oneOf(body.get(field), label, allowed, true);
        if (value != null) config.put(field, value);
    }

    // ------------------------------------------------------------------ Foto

    /**
     * Speichert ein Foto, das als Data-URL kommt ("data:image/jpeg;base64,…"), und stellt das Profilbild darauf um.
     * Geprüft wird der Inhalt, nicht die Angabe des Browsers: Nur echte JPEG- und PNG-Dateien werden angenommen.
     */
    public static ObjectNode savePhoto(User user, JsonNode image) {
        if (image == null || !image.isTextual() || image.textValue().isEmpty()) throw HttpError.badRequest("Bild fehlt.");
        String dataUrl = image.textValue();
        String type = null;
        for (String candidate : PHOTO_TYPES) {
            if (dataUrl.startsWith("data:" + candidate + ";base64,")) type = candidate;
        }
        if (type == null) throw HttpError.badRequest("Bitte ein Bild im Format JPEG oder PNG hochladen.");
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(dataUrl.substring(dataUrl.indexOf(',') + 1));
        } catch (IllegalArgumentException e) {
            throw HttpError.badRequest("Das Bild ist beschädigt. Bitte wähle es noch einmal aus.");
        }
        if (bytes.length > MAX_PHOTO_BYTES) throw new HttpError(413, "Das Bild ist zu groß (höchstens 500 KB).");
        ImageInfo info = ImageInfo.read(bytes);
        if (info == null || !info.type().equals(type)) throw HttpError.badRequest("Die Datei ist kein gültiges JPEG- oder PNG-Bild.");
        if (info.width() < MIN_PHOTO_SIDE || info.height() < MIN_PHOTO_SIDE || info.width() > MAX_PHOTO_SIDE || info.height() > MAX_PHOTO_SIDE) {
            throw HttpError.badRequest("Das Bild muss zwischen " + MIN_PHOTO_SIDE + " und " + MAX_PHOTO_SIDE + " Pixel breit und hoch sein.");
        }
        return Database.transaction(() -> {
            ObjectNode config = config(user);
            config.put("photo", AvatarRepository.savePhoto(user.id(), info.type(), bytes));
            config.put("mode", "photo");
            store(user, config);
            return config;
        });
    }

    /** Löscht das Foto. War es das aktuelle Profilbild, zeigt FitTrack wieder die Anfangsbuchstaben. */
    public static ObjectNode deletePhoto(User user) {
        return Database.transaction(() -> {
            AvatarRepository.deletePhoto(user.id());
            ObjectNode config = config(user);
            config.putNull("photo");
            if (config.get("mode").asText().equals("photo")) config.put("mode", "initials");
            store(user, config);
            return config;
        });
    }

    // ------------------------------------------------------------------ Serien und Objekte

    private record Progress(Streaks.Streak nutrition, Streaks.Streak training, boolean loggedToday, int trainingDaysThisWeek) {
        Streaks.Streak of(Item item) {
            return item.track().equals(AvatarCatalog.TRACK_NUTRITION) ? nutrition : training;
        }
    }

    private static Progress progress(long userId) {
        String today = Dates.todayIso();
        List<String> foodDays = NutritionRepository.loggedDays(userId, today);
        List<String> workoutDays = WorkoutRepository.workoutDays(userId, today);
        return new Progress(
                Streaks.daily(foodDays, today),
                Streaks.weekly(workoutDays, today, AvatarCatalog.TRAINING_DAYS_PER_WEEK),
                !foodDays.isEmpty() && foodDays.get(foodDays.size() - 1).equals(today),
                Streaks.daysInWeekOf(workoutDays, today));
    }

    /** Schaltet alle Objekte frei, deren Schwelle die längste Serie erreicht hat, und liefert die neu dazugekommenen. */
    private static List<Item> unlockEarned(long userId, Progress progress, Map<String, String> unlocked) {
        List<Item> fresh = new java.util.ArrayList<>();
        for (Item item : AvatarCatalog.ITEMS) {
            if (unlocked.containsKey(item.id()) || progress.of(item).best() < item.threshold()) continue;
            if (AvatarRepository.unlock(userId, item.id())) fresh.add(item);
            unlocked.put(item.id(), Dates.nowIso());
        }
        return fresh;
    }

    /** Schlüssel aller Objekte, die der Nutzer anlegen darf. */
    private static Set<String> unlockedIds(User user) {
        Set<String> ids = new HashSet<>();
        if (user.isAdmin()) {
            for (Item item : AvatarCatalog.ITEMS) ids.add(item.id());
            return ids;
        }
        Map<String, String> unlocked = AvatarRepository.unlocks(user.id());
        unlockEarned(user.id(), progress(user.id()), unlocked);
        ids.addAll(unlocked.keySet());
        return ids;
    }

    /**
     * Alles für die Profilbild-Ansicht: Einstellungen, Serien und alle Objekte mit ihrem Stand.
     * Prüft dabei, ob neue Objekte verdient sind ("newlyUnlocked" nennt sie genau einmal).
     */
    public static ObjectNode overview(User user) {
        Progress progress = progress(user.id());
        Map<String, String> unlocked = AvatarRepository.unlocks(user.id());
        List<Item> fresh = unlockEarned(user.id(), progress, unlocked);

        ArrayNode items = Json.arr();
        for (Item item : AvatarCatalog.ITEMS) {
            boolean earned = unlocked.containsKey(item.id());
            items.add(Json.obj(
                    "id", item.id(),
                    "slot", item.slot(),
                    "label", item.label(),
                    "track", item.track(),
                    "threshold", item.threshold(),
                    "unlocked", earned || user.isAdmin(),
                    "earned", earned,
                    "unlockedAt", unlocked.get(item.id()),
                    "progress", Math.min(progress.of(item).current(), item.threshold())));
        }
        ArrayNode newly = Json.arr();
        // Admins haben ohnehin alles – für sie ist nichts „neu“
        if (!user.isAdmin()) for (Item item : fresh) newly.add(Json.obj("id", item.id(), "label", item.label()));

        return Json.obj(
                "avatar", config(user),
                "streaks", Json.obj(
                        "nutrition", Json.obj(
                                "current", progress.nutrition().current(),
                                "best", progress.nutrition().best(),
                                "doneToday", progress.loggedToday()),
                        "training", Json.obj(
                                "current", progress.training().current(),
                                "best", progress.training().best(),
                                "daysThisWeek", progress.trainingDaysThisWeek(),
                                "daysPerWeek", AvatarCatalog.TRAINING_DAYS_PER_WEEK)),
                "items", items,
                "allUnlocked", user.isAdmin(),
                "newlyUnlocked", newly);
    }

    /**
     * Setzt die verdienten Objekte zurück (gehört zu „Alle Daten zurücksetzen“): Ohne Tagebuch und Trainings
     * gibt es auch keine Serien mehr. Angelegte Objekte werden abgenommen – außer bei Admins, die immer alle haben.
     */
    public static void resetUnlocks(long userId) {
        AvatarRepository.clearUnlocks(userId);
        User user = UserRepository.findById(userId);
        if (user == null || user.isAdmin() || !user.profile().has("avatar")) return;
        ObjectNode config = config(user);
        ObjectNode items = (ObjectNode) config.get("items");
        for (String slot : AvatarCatalog.SLOTS) items.putNull(slot);
        // Eine freigeschaltete Hintergrundfarbe fällt ebenfalls weg
        if (AvatarCatalog.backgroundItem(config.get("background").asText()) != null) config.put("background", "sand");
        store(user, config);
    }

    /** Für den Datenexport (DSGVO Art. 15/20): Einstellungen, verdiente Objekte und das Foto selbst. */
    public static ObjectNode exportData(User user) {
        ArrayNode unlocks = Json.arr();
        AvatarRepository.unlocks(user.id()).forEach((id, at) -> {
            Item item = AvatarCatalog.item(id);
            unlocks.add(Json.obj("item", id, "label", item == null ? null : item.label(), "unlockedAt", at));
        });
        AvatarRepository.Photo photo = AvatarRepository.findPhoto(user.id());
        return Json.obj(
                "settings", config(user),
                "unlockedItems", unlocks,
                "photo", photo == null ? null : Json.obj(
                        "type", photo.type(),
                        "updatedAt", photo.updatedAt(),
                        "dataBase64", Base64.getEncoder().encodeToString(photo.bytes())));
    }
}
