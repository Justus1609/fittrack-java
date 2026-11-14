package de.fittrack.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Fachliche Konstanten (Bezeichnungen, erlaubte Werte, Grenzwerte).
 *
 * Die Werte stammen unverändert aus shared/constants.js des Originals (exportiert nach constants.json),
 * damit Backend und Frontend dieselben Daten verwenden.
 *
 * Wichtig (Verbesserung 30): Die Felder sind gemeinsame Jackson-Objekte für alle Anfragen und nur zum Lesen da.
 * Wer sie in eine Antwort oder ein anderes Objekt einbaut, nimmt {@link #copyOf}; ein versehentliches put()
 * würde sonst die Daten aller Nutzer ändern. ConstantsTest prüft, dass Anfragen sie nicht verändern.
 */
public final class Constants {

    private static final ObjectNode ALL = load();

    public static final ObjectNode SEXES = (ObjectNode) ALL.get("SEXES");
    public static final ObjectNode CALC_BASES = (ObjectNode) ALL.get("CALC_BASES");
    public static final ObjectNode ACTIVITY_LEVELS = (ObjectNode) ALL.get("ACTIVITY_LEVELS");
    public static final ObjectNode NUTRITION_GOALS = (ObjectNode) ALL.get("NUTRITION_GOALS");
    public static final ObjectNode METRIC_TYPES = (ObjectNode) ALL.get("METRIC_TYPES");
    public static final ObjectNode SPORTS = (ObjectNode) ALL.get("SPORTS");
    public static final ObjectNode INTENSITIES = (ObjectNode) ALL.get("INTENSITIES");
    public static final ObjectNode SESSION_STATUS = (ObjectNode) ALL.get("SESSION_STATUS");
    public static final ObjectNode TRAINING_PLACES = (ObjectNode) ALL.get("TRAINING_PLACES");
    public static final ObjectNode TRAINING_GOALS = (ObjectNode) ALL.get("TRAINING_GOALS");
    public static final ObjectNode LEVELS = (ObjectNode) ALL.get("LEVELS");
    public static final ObjectNode MEALS = (ObjectNode) ALL.get("MEALS");
    public static final ObjectNode DIETS = (ObjectNode) ALL.get("DIETS");
    public static final ObjectNode ALLERGENS = (ObjectNode) ALL.get("ALLERGENS");
    public static final ObjectNode WIDGETS = (ObjectNode) ALL.get("WIDGETS");
    public static final ArrayNode DEFAULT_DASHBOARD = (ArrayNode) ALL.get("DEFAULT_DASHBOARD");
    public static final ArrayNode WEEKDAYS = (ArrayNode) ALL.get("WEEKDAYS");
    public static final ArrayNode WEEKDAYS_LONG = (ArrayNode) ALL.get("WEEKDAYS_LONG");

    private Constants() {
    }

    private static ObjectNode load() {
        try (InputStream in = Constants.class.getResourceAsStream("/constants.json")) {
            if (in == null) throw new IllegalStateException("constants.json fehlt im Klassenpfad");
            return (ObjectNode) Json.MAPPER.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Eigene Kopie einer Konstante, z. B. für JSON-Antworten (die Originale bleiben unverändert). */
    public static <T extends JsonNode> T copyOf(T constant) {
        return constant.deepCopy();
    }

    /** Fingerabdruck aller Konstanten (für Tests: bleiben sie über Anfragen hinweg unverändert?). */
    public static String fingerprint() {
        return Json.stringify(ALL);
    }

    /** Schlüssel eines Objekts in der ursprünglichen Reihenfolge (wie Object.keys). */
    public static List<String> keys(JsonNode map) {
        List<String> keys = new ArrayList<>();
        map.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    public static boolean has(JsonNode map, String key) {
        return key != null && map.has(key);
    }

    /** Textwert (z. B. SPORTS.run → "Laufen") oder null. */
    public static String text(JsonNode map, String key) {
        JsonNode v = key == null ? null : map.get(key);
        return v == null || v.isNull() ? null : v.asText();
    }

    /** Feld "label" eines Eintrags (z. B. INTENSITIES.locker.label) oder null. */
    public static String label(JsonNode map, String key) {
        JsonNode v = key == null ? null : map.get(key);
        return v == null ? null : Json.str(v, "label");
    }

    public static String weekdayLong(int index) {
        return WEEKDAYS_LONG.get(index).asText();
    }

    /** Belastungsfaktor einer Intensität oder null, wenn unbekannt. */
    public static Double loadFactor(String intensity) {
        JsonNode v = intensity == null ? null : INTENSITIES.get(intensity);
        return v == null ? null : v.get("loadFactor").asDouble();
    }
}
