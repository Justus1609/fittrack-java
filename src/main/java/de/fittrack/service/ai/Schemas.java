package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.lib.Json;

import java.util.List;

/**
 * JSON-Schemas für die Antworten der KI (Port von server/services/ai/schemas.js).
 *
 * Claude bekommt diese Schemas als „Structured Output“ (output_config.format) und liefert garantiert
 * gültiges JSON in genau diesem Format. Der Vorlagen-Generator erzeugt dieselbe Struktur.
 * Die inhaltliche Prüfung ({@link Validators}) läuft trotzdem immer zusätzlich.
 *
 * Erlaubte Schema-Bausteine laut API: type, properties, required, enum, anyOf, items,
 * additionalProperties: false. Nicht erlaubt: minimum/maximum, minLength usw.
 */
public final class Schemas {

    private Schemas() {
    }

    private static ObjectNode type(String type) {
        return Json.obj("type", type);
    }

    private static ObjectNode described(String type, String description) {
        return Json.obj("type", type, "description", description);
    }

    private static ObjectNode object(List<String> required, ObjectNode properties) {
        return Json.obj("type", "object", "additionalProperties", false, "required", Json.arr(required), "properties", properties);
    }

    private static ObjectNode step() {
        return object(List.of("label", "durationMin", "intensity"), Json.obj(
                "label", described("string", "Abschnitt, z. B. \"6 × 3 min zügig, 2 min Trabpause\""),
                "durationMin", type("number"),
                "intensity", described("string", "Zone oder Hinweis, z. B. \"Z2\"")));
    }

    private static ObjectNode session() {
        return object(List.of("day", "sport", "type", "title", "durationMin", "distanceKm", "intensity", "key", "description", "steps"), Json.obj(
                "day", described("integer", "0 = Montag … 6 = Sonntag"),
                "sport", Json.obj("type", "string", "enum", Json.arr(Constants.keys(Constants.SPORTS))),
                "type", described("string", "easy | long | quality | strength | mobility | brick | race | technique"),
                "title", type("string"),
                "durationMin", type("integer"),
                "distanceKm", Json.obj("anyOf", Json.arrOf(type("number"), type("null")),
                        "description", "Nur bei Lauf, Rad, Schwimmen, Koppeltraining; sonst null"),
                "intensity", Json.obj("type", "string", "enum", Json.arr(Constants.keys(Constants.INTENSITIES))),
                "key", described("boolean", "Schlüsseleinheit (lang oder intensiv)"),
                "description", type("string"),
                "steps", Json.obj("type", "array", "items", step())));
    }

    public static ObjectNode trainingPlanSchema() {
        ObjectNode week = object(List.of("week", "phase", "kind", "focus", "sessions"), Json.obj(
                "week", type("integer"),
                "phase", Json.obj("type", "string", "enum", Json.arrOf("Grundlage", "Aufbau", "Spezifisch", "Tapering")),
                "kind", Json.obj("type", "string", "enum", Json.arrOf("build", "recovery", "taper", "race")),
                "focus", type("string"),
                "sessions", Json.obj("type", "array", "items", session())));
        return object(List.of("title", "summary", "weeks"), Json.obj(
                "title", type("string"),
                "summary", type("string"),
                "weeks", Json.obj("type", "array", "items", week)));
    }

    /**
     * Schema für Essenspläne, pro Anfrage erzeugt: foodId und meal sind feste Auswahllisten.
     * Nur die Lebensmittel, die zu Ernährungsform und Ausschlüssen passen, stehen zur Wahl.
     */
    public static ObjectNode mealPlanSchemaFor(List<String> foodIds, List<String> mealTypes) {
        ObjectNode item = object(List.of("foodId", "grams"), Json.obj(
                "foodId", Json.obj("type", "string", "enum", Json.arr(foodIds)),
                "grams", type("integer")));
        ObjectNode meal = object(List.of("meal", "title", "items"), Json.obj(
                "meal", Json.obj("type", "string", "enum", Json.arr(mealTypes)),
                "title", described("string", "Name des Gerichts"),
                "items", Json.obj("type", "array", "items", item)));
        ObjectNode day = object(List.of("date", "meals"), Json.obj(
                "date", Json.obj("type", "string", "format", "date"),
                "meals", Json.obj("type", "array", "items", meal)));
        return object(List.of("title", "notes", "days"), Json.obj(
                "title", type("string"),
                "notes", described("string", "Ein bis zwei Sätze mit Tipps zum Plan"),
                "days", Json.obj("type", "array", "items", day)));
    }
}
