package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.ImageInfo;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.User;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.ai.PlanProvider;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.logging.Logger;

/**
 * Mahlzeit per Foto: Claude erkennt Gericht, Bestandteile und Mengen, der Server rechnet die Nährwerte.
 *
 * - Wie beim Freitext gilt „KI wählt, Server rechnet“: Erlaubt sind nur Lebensmittel der Datenbank (foodId als Enum).
 * - Das Foto geht nur an die Claude API und wird nicht gespeichert, auch nicht im Protokoll.
 * - Ohne KI gibt es keine Fotoerkennung (ein Stichwort-Abgleich ist bei Bildern nicht möglich).
 * - Gespeichert wird erst, wenn der Nutzer die Vorschau bestätigt (über POST /nutrition/log).
 */
public final class FoodPhotoService {

    private static final Logger LOG = Logger.getLogger(FoodPhotoService.class.getName());

    /** Größtes Bild. Das Frontend verkleinert Fotos vorher auf höchstens 1.280 Pixel (meist 150–400 KB). */
    public static final int MAX_BYTES = 1024 * 1024;
    static final int MIN_SIDE = 200;
    static final int MAX_SIDE = 2000;
    public static final int MAX_NOTE = 200;
    /** Bild (~1.650 Tokens), Lebensmittelliste (~1.900), Schema und Antwort: meist 6.000–8.000 Tokens pro Foto. */
    static final long MIN_TOKENS = 12000;
    private static final long MAX_OUTPUT_TOKENS = 6000;
    private static final List<String> TYPES = List.of("image/jpeg", "image/png");

    private FoodPhotoService() {
    }

    /** Geprüftes Bild aus einer Data-URL. */
    public record Photo(String type, byte[] bytes, int width, int height) {
    }

    /**
     * Liest ein Bild als Data-URL ("data:image/jpeg;base64,…"). Geprüft wird der Inhalt, nicht die Angabe
     * des Browsers: Nur echte JPEG- und PNG-Dateien in sinnvoller Größe werden angenommen.
     */
    public static Photo decode(JsonNode image) {
        if (image == null || !image.isTextual() || image.textValue().isEmpty()) throw HttpError.badRequest("Foto fehlt.");
        String dataUrl = image.textValue();
        String type = null;
        for (String candidate : TYPES) {
            if (dataUrl.startsWith("data:" + candidate + ";base64,")) type = candidate;
        }
        if (type == null) throw HttpError.badRequest("Bitte ein Foto im Format JPEG oder PNG hochladen.");
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(dataUrl.substring(dataUrl.indexOf(',') + 1));
        } catch (IllegalArgumentException e) {
            throw HttpError.badRequest("Das Foto ist beschädigt. Bitte wähle es noch einmal aus.");
        }
        if (bytes.length > MAX_BYTES) throw new HttpError(413, "Das Foto ist zu groß (höchstens 1 MB).");
        ImageInfo info = ImageInfo.read(bytes);
        if (info == null || !info.type().equals(type)) throw HttpError.badRequest("Die Datei ist kein gültiges JPEG- oder PNG-Bild.");
        if (Math.min(info.width(), info.height()) < MIN_SIDE) {
            throw HttpError.badRequest("Das Foto ist zu klein (mindestens " + MIN_SIDE + " Pixel an jeder Seite).");
        }
        if (Math.max(info.width(), info.height()) > MAX_SIDE) {
            throw HttpError.badRequest("Das Foto ist zu groß (höchstens " + MAX_SIDE + " Pixel an der längsten Seite).");
        }
        return new Photo(type, bytes, info.width(), info.height());
    }

    /** Prüft ein Foto aus einer anderen Quelle (z. B. Telegram) wie decode: echtes JPEG/PNG in sinnvoller Größe. */
    public static Photo fromBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw HttpError.badRequest("Foto fehlt.");
        if (bytes.length > MAX_BYTES) throw new HttpError(413, "Das Foto ist zu groß (höchstens 1 MB).");
        ImageInfo info = ImageInfo.read(bytes);
        if (info == null || !TYPES.contains(info.type())) throw HttpError.badRequest("Die Datei ist kein gültiges JPEG- oder PNG-Bild.");
        if (Math.min(info.width(), info.height()) < MIN_SIDE) throw HttpError.badRequest("Das Foto ist zu klein.");
        if (Math.max(info.width(), info.height()) > MAX_SIDE) throw HttpError.badRequest("Das Foto ist zu groß.");
        return new Photo(info.type(), bytes, info.width(), info.height());
    }

    /** Ohne Freigabe, API-Key oder genug Tokens: verständliche Meldung statt eines KI-Aufrufs. */
    public static void assertAvailable(User user) {
        if (!AiAccess.hasAiAccess(user)) {
            throw HttpError.forbidden("Die Fotoerkennung nutzt die KI. Frag im Profil die KI-Freigabe an oder trag dein Essen über Suche oder Freitext ein.");
        }
        if (!AppConfig.get().ai.configured) {
            throw new HttpError(503, "Für die Fotoerkennung braucht der Server einen Claude-API-Key. Trag dein Essen bitte über Suche oder Freitext ein.");
        }
        if (AiAccess.remainingTokens(user) < MIN_TOKENS) {
            throw HttpError.forbidden("Dein KI-Tokenlimit für diesen Monat reicht nicht mehr für eine Fotoerkennung.");
        }
    }

    /**
     * Erkennt die Mahlzeit und liefert die Vorschau wie beim Freitext:
     * { source: "ai", dish, confidence, isFood, items: [...mit Nährwerten], unmatched, notice }.
     */
    public static ObjectNode recognize(User user, Photo photo, String note) {
        return recognize(user, photo, note, null, "food_photo");
    }

    /** @param model anderes Modell als in der Konfiguration (z. B. Haiku für Telegram), null = Standard */
    public static ObjectNode recognize(User user, Photo photo, String note, String model, String usageKind) {
        assertAvailable(user);
        PlanProvider.Options options = new PlanProvider.Options();
        options.maxTokens = Math.min(MAX_OUTPUT_TOKENS, AiAccess.remainingTokens(user));
        options.onUsage = (usage, m) -> AiAccess.recordUsage(user.id(), usageKind, usage, m);
        if (model != null) {
            options.model = model;
            options.effort = "low";
        }
        ObjectNode result;
        try {
            result = ClaudeProvider.recognizeFoodPhoto(photo.bytes(), photo.type(), note, FoodTextParser.catalogForAi(), options);
        } catch (RuntimeException e) {
            LOG.warning("[KI] Fotoerkennung fehlgeschlagen: " + e.getMessage());
            throw new HttpError(502, ClaudeProvider.describeAiError(e) + " Versuch es gleich noch einmal oder trag dein Essen über Suche oder Freitext ein.");
        }
        boolean isFood = !result.has("isFood") || result.get("isFood").asBoolean(true);
        List<FoodTextParser.Match> matches = new ArrayList<>();
        if (isFood) {
            for (JsonNode it : Json.arrOrEmpty(result, "items")) {
                double grams = Js.number(it.get("grams"));
                if (!Double.isFinite(grams) || grams <= 0) continue;
                matches.add(new FoodTextParser.Match(Json.str(it, "text"), Json.str(it, "foodId"), Math.min(3000, Math.max(1, Math.round(grams)))));
            }
        }
        List<String> unmatched = new ArrayList<>();
        for (JsonNode u : Json.arrOrEmpty(result, "unmatched")) if (u.isTextual() && !u.asText().isBlank()) unmatched.add(u.asText());
        String confidence = Json.str(result, "confidence");
        if (!List.of("hoch", "mittel", "niedrig").contains(confidence)) confidence = "mittel";
        String notice = null;
        if (!isFood) notice = "Auf dem Foto ist kein Essen zu erkennen. Versuch es mit einem Foto von oben, auf dem der ganze Teller zu sehen ist.";
        else if (confidence.equals("niedrig")) notice = "Die Mengen sind schwer zu schätzen. Prüf sie bitte, bevor du übernimmst.";
        String dish = Json.str(result, "dish");
        return Json.obj(
                "source", "ai",
                "isFood", isFood,
                "dish", isFood && dish != null && !dish.isBlank() ? (dish.length() > 80 ? dish.substring(0, 80) : dish) : null,
                "confidence", confidence,
                "items", FoodTextParser.enrich(user.id(), matches),
                "unmatched", Json.arr(unmatched),
                "notice", notice);
    }
}
