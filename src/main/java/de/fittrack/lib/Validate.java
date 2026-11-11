package de.fittrack.lib;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;

import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Validierung von Eingaben aus Anfragen (Port von server/lib/validate.js).
 * Jede Funktion gibt den bereinigten Wert zurück oder wirft einen 400-Fehler
 * mit einer verständlichen deutschen Meldung – Texte und Regeln wie im Original.
 */
public final class Validate {

    private Validate() {
    }

    /** Leer wie im Original: fehlt, null oder leerer Text. */
    public static boolean isEmpty(JsonNode v) {
        return v == null || v.isMissingNode() || v.isNull() || (v.isTextual() && v.textValue().isEmpty());
    }

    /** Query-Parameter als JSON-Text (null bleibt null). */
    public static JsonNode of(String value) {
        return value == null ? null : TextNode.valueOf(value);
    }

    // ------------------------------------------------------------------ Text

    public static String text(JsonNode value, String label, int min, int max, boolean optional) {
        if (isEmpty(value)) {
            if (optional) return null;
            throw HttpError.badRequest(label + " fehlt.");
        }
        if (!value.isTextual()) throw HttpError.badRequest(label + " muss ein Text sein.");
        String v = Js.trim(value.textValue());
        if (v.length() < min) {
            if (optional && v.isEmpty()) return null;
            throw HttpError.badRequest(label + " muss mindestens " + min + " Zeichen lang sein.");
        }
        if (v.length() > max) throw HttpError.badRequest(label + " darf höchstens " + max + " Zeichen lang sein.");
        return v;
    }

    /** Pflichttext mit mindestens 1 Zeichen. */
    public static String text(JsonNode value, String label, int max) {
        return text(value, label, 1, max, false);
    }

    /** Optionaler Text (null, wenn leer). */
    public static String textOpt(JsonNode value, String label, int max) {
        return text(value, label, 1, max, true);
    }

    // ------------------------------------------------------------------ Zahlen

    public static Double number(JsonNode value, String label, double min, double max, boolean integer, boolean optional) {
        if (isEmpty(value)) {
            if (optional) return null;
            throw HttpError.badRequest(label + " fehlt.");
        }
        double n;
        if (value.isTextual()) n = Js.toNumber(value.textValue().replaceFirst(",", "."));
        else if (value.isNumber()) n = value.doubleValue();
        else throw HttpError.badRequest(label + " muss eine Zahl sein.");
        if (!Double.isFinite(n)) throw HttpError.badRequest(label + " muss eine Zahl sein.");
        if (integer && n != Math.rint(n)) throw HttpError.badRequest(label + " muss eine ganze Zahl sein.");
        if (n < min || n > max) {
            throw HttpError.badRequest(label + " muss zwischen " + fmt(min) + " und " + fmt(max) + " liegen.");
        }
        return n;
    }

    private static String fmt(double x) {
        return Js.numberToString(x).replaceFirst("\\.", ",");
    }

    /** Pflichtzahl in einem Bereich. */
    public static double number(JsonNode value, String label, double min, double max) {
        return number(value, label, min, max, false, false);
    }

    /** Optionale Zahl in einem Bereich (null, wenn leer). */
    public static Double numberOpt(JsonNode value, String label, double min, double max) {
        return number(value, label, min, max, false, true);
    }

    /** Pflicht-Ganzzahl in einem Bereich. */
    public static int integer(JsonNode value, String label, int min, int max) {
        return number(value, label, min, max, true, false).intValue();
    }

    /** Optionale Ganzzahl in einem Bereich (null, wenn leer). */
    public static Integer integerOpt(JsonNode value, String label, int min, int max) {
        Double d = number(value, label, min, max, true, true);
        return d == null ? null : d.intValue();
    }

    /** Positive Ganzzahl als ID. */
    public static long id(JsonNode value, String label) {
        return number(value, label, 1, 9007199254740991.0, true, false).longValue();
    }

    public static long id(String value) {
        return id(of(value), "ID");
    }

    // ------------------------------------------------------------------ Datum

    public static String isoDate(JsonNode value, String label, boolean optional, String min, String max) {
        if (isEmpty(value)) {
            if (optional) return null;
            throw HttpError.badRequest(label + " fehlt.");
        }
        String v = value.isTextual() ? value.textValue() : null;
        if (!Dates.isIsoDate(v)) throw HttpError.badRequest(label + " ist kein gültiges Datum (JJJJ-MM-TT).");
        if (min != null && v.compareTo(min) < 0) throw HttpError.badRequest(label + " darf nicht vor dem " + min + " liegen.");
        if (max != null && v.compareTo(max) > 0) throw HttpError.badRequest(label + " darf nicht nach dem " + max + " liegen.");
        return v;
    }

    public static String isoDate(JsonNode value, String label) {
        return isoDate(value, label, false, null, null);
    }

    public static String isoDateOpt(JsonNode value, String label) {
        return isoDate(value, label, true, null, null);
    }

    // ------------------------------------------------------------------ Auswahl, Wahrheitswert, Liste, Objekt

    /** Wert muss einer der erlaubten Schlüssel sein. */
    public static String oneOf(JsonNode value, String label, Collection<String> allowed, boolean optional) {
        if (isEmpty(value)) {
            if (optional) return null;
            throw HttpError.badRequest(label + " fehlt.");
        }
        if (!value.isTextual() || !allowed.contains(value.textValue())) {
            throw HttpError.badRequest(label + " hat einen ungültigen Wert.");
        }
        return value.textValue();
    }

    /** Wert muss ein Schlüssel des Objekts sein (z. B. Constants.SPORTS). */
    public static String oneOf(JsonNode value, String label, JsonNode allowedMap, boolean optional) {
        return oneOf(value, label, Constants.keys(allowedMap), optional);
    }

    public static String oneOf(JsonNode value, String label, JsonNode allowedMap) {
        return oneOf(value, label, allowedMap, false);
    }

    public static String oneOf(JsonNode value, String label, Collection<String> allowed) {
        return oneOf(value, label, allowed, false);
    }

    public static Boolean bool(JsonNode value, String label, boolean optional) {
        if (isEmpty(value)) {
            if (optional) return null;
            throw HttpError.badRequest(label + " fehlt.");
        }
        if (!value.isBoolean()) throw HttpError.badRequest(label + " muss wahr oder falsch sein.");
        return value.booleanValue();
    }

    public static ArrayNode array(JsonNode value, String label, int max, boolean optional) {
        if (isEmpty(value)) {
            if (optional) return Json.arr();
            throw HttpError.badRequest(label + " fehlt.");
        }
        if (!value.isArray()) throw HttpError.badRequest(label + " muss eine Liste sein.");
        if (value.size() > max) throw HttpError.badRequest(label + " darf höchstens " + max + " Einträge haben.");
        return (ArrayNode) value;
    }

    public static ObjectNode object(JsonNode value, String label) {
        if (!(value instanceof ObjectNode o)) throw HttpError.badRequest(label + " fehlt oder ist ungültig.");
        return o;
    }

    // ------------------------------------------------------------------ Anmeldung

    // [^\s@]+@[^\s@]+\.[^\s@]+ mit dem Leerraum-Begriff von JavaScript
    private static final String NOT_WS_AT = "[^\\s\\u000B\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF@]";
    private static final Pattern EMAIL = Pattern.compile(NOT_WS_AT + "+@" + NOT_WS_AT + "+\\." + NOT_WS_AT + "+");

    public static String email(JsonNode value) {
        String v = text(value, "E-Mail", 254).toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(v).matches()) throw HttpError.badRequest("Bitte gib eine gültige E-Mail-Adresse ein.");
        return v;
    }

    public static String password(JsonNode value, String label) {
        if (value == null || !value.isTextual() || value.textValue().isEmpty()) throw HttpError.badRequest(label + " fehlt.");
        String v = value.textValue();
        if (v.length() < 8) throw HttpError.badRequest(label + " muss mindestens 8 Zeichen lang sein.");
        if (v.length() > 200) throw HttpError.badRequest(label + " darf höchstens 200 Zeichen lang sein.");
        return v;
    }

    public static String password(JsonNode value) {
        return password(value, "Passwort");
    }
}
