package de.fittrack.lib;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Kleine Hilfen, die sich genau wie die entsprechenden JavaScript-Funktionen verhalten
 * (String.prototype.trim, Number(), String(n), Math.round, Intl.NumberFormat('de-DE')).
 * Damit liefern Validierung und Texte dieselben Ergebnisse wie das Node-Original.
 */
public final class Js {

    private Js() {
    }

    /** Leerraum laut ECMAScript (WhiteSpace + LineTerminator), z. B. auch geschütztes Leerzeichen. */
    public static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\f'
                || c == ' ' || c == ' ' || (c >= ' ' && c <= ' ')
                || c == ' ' || c == ' ' || c == ' ' || c == ' ' || c == '　' || c == '﻿';
    }

    /** Wie String.prototype.trim(). */
    public static String trim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isWhitespace(s.charAt(start))) start++;
        while (end > start && isWhitespace(s.charAt(end - 1))) end--;
        return s.substring(start, end);
    }

    private static final Pattern DECIMAL = Pattern.compile("[+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?");
    private static final Pattern HEX = Pattern.compile("0[xX][0-9a-fA-F]+");
    private static final Pattern OCT = Pattern.compile("0[oO][0-7]+");
    private static final Pattern BIN = Pattern.compile("0[bB][01]+");

    /** Wie Number(text): ungültig → NaN, leer → 0. */
    public static double toNumber(String text) {
        String s = trim(text);
        if (s.isEmpty()) return 0;
        if (DECIMAL.matcher(s).matches()) return Double.parseDouble(s);
        if (s.equals("Infinity") || s.equals("+Infinity")) return Double.POSITIVE_INFINITY;
        if (s.equals("-Infinity")) return Double.NEGATIVE_INFINITY;
        try {
            if (HEX.matcher(s).matches()) return new BigDecimal(new java.math.BigInteger(s.substring(2), 16)).doubleValue();
            if (OCT.matcher(s).matches()) return new BigDecimal(new java.math.BigInteger(s.substring(2), 8)).doubleValue();
            if (BIN.matcher(s).matches()) return new BigDecimal(new java.math.BigInteger(s.substring(2), 2)).doubleValue();
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
        return Double.NaN;
    }

    /** Wie String(n) für Zahlen: 30 → "30", 1.5 → "1.5", −Infinity → "-Infinity". */
    public static String numberToString(double n) {
        if (Double.isNaN(n)) return "NaN";
        if (Double.isInfinite(n)) return n > 0 ? "Infinity" : "-Infinity";
        if (n == Math.rint(n) && Math.abs(n) < 1e21) return Long.toString((long) n);
        return new BigDecimal(Double.toString(n)).stripTrailingZeros().toPlainString();
    }

    /** Wie Math.round (x.5 wird aufgerundet, auch bei negativen Zahlen: −2.5 → −2). */
    public static long round(double v) {
        return Math.round(v);
    }

    /** Math.round(v * 10) / 10 */
    public static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    public static double clamp(double v, double min, double max) {
        return Math.min(max, Math.max(min, v));
    }

    /**
     * Wie new Intl.NumberFormat('de-DE', { minimumFractionDigits: d, maximumFractionDigits: d }).format(v):
     * Tausenderpunkt, Dezimalkomma, kaufmännisch gerundet.
     */
    public static String formatDe(double v, int decimals) {
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.GERMANY);
        DecimalFormat format = new DecimalFormat(decimals > 0 ? "#,##0." + "0".repeat(decimals) : "#,##0", symbols);
        format.setRoundingMode(RoundingMode.HALF_UP);
        // Intl rundet den exakten Binärwert (1.005 ist intern 1.00499… → "1,00"), Gleichstand nach oben
        String result = format.format(new BigDecimal(v));
        // Intl schreibt "-0" nicht
        return result.matches("-0(,0*)?") ? result.substring(1) : result;
    }

    /** Wie text.normalize('NFD').replace(/[̀-ͯ]/g, ''): Akzente entfernen. */
    public static String stripAccents(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("[\\u0300-\\u036f]", "");
    }

    // ------------------------------------------------------------------ JSON-Werte wie in JavaScript

    /**
     * Ein JSON-Wert so, wie JavaScript ihn in ein Template-Literal ({@code `${x}`}) bzw. String(x) einsetzt:
     * fehlend → "undefined", null → "null", Zahlen ohne ".0", Listen kommagetrennt.
     */
    public static String text(JsonNode v) {
        if (v == null || v.isMissingNode()) return "undefined";
        if (v.isNull()) return "null";
        if (v.isNumber()) return numberToString(v.doubleValue());
        if (v.isTextual()) return v.textValue();
        if (v.isBoolean()) return String.valueOf(v.booleanValue());
        if (v.isArray()) {
            List<String> parts = new ArrayList<>();
            v.forEach(x -> parts.add(x.isNull() ? "" : text(x)));
            return String.join(",", parts);
        }
        return "[object Object]";
    }

    /** Number(x) für einen JSON-Wert: fehlend → NaN, null → 0, true → 1, Text wird geparst, Objekte → NaN. */
    public static double number(JsonNode v) {
        if (v == null || v.isMissingNode()) return Double.NaN;
        if (v.isNull()) return 0;
        if (v.isNumber()) return v.doubleValue();
        if (v.isBoolean()) return v.booleanValue() ? 1 : 0;
        if (v.isTextual()) return toNumber(v.textValue());
        return Double.NaN;
    }
}
