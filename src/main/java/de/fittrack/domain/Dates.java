package de.fittrack.domain;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Datumsfunktionen (Port von shared/dates.js).
 *
 * Kalendertage werden überall als Text im Format "YYYY-MM-DD" gespeichert.
 * Zeitstempel haben immer genau drei Nachkommastellen wie Date.toISOString() in JavaScript,
 * weil die Datenbank Zeitpunkte als Text vergleicht (z. B. expires_at <= jetzt).
 */
public final class Dates {

    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final DateTimeFormatter ISO_MILLIS =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private Dates() {
    }

    /** Jetzt als ISO-Zeitstempel in UTC, z. B. "2026-11-09T10:15:00.123Z" (wie new Date().toISOString()). */
    public static String nowIso() {
        return iso(Instant.now());
    }

    public static String iso(Instant instant) {
        return ISO_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }

    /** Heutiges Datum in der lokalen Zeitzone des Servers als "YYYY-MM-DD". */
    public static String todayIso() {
        return LocalDate.now().toString();
    }

    public static boolean isIsoDate(String value) {
        if (value == null || !ISO_DATE.matcher(value).matches()) return false;
        try {
            LocalDate.parse(value);
            return true;
        } catch (DateTimeException e) {
            return false;
        }
    }

    private static LocalDate parse(String iso) {
        return LocalDate.parse(iso);
    }

    public static String addDays(String iso, long days) {
        return parse(iso).plusDays(days).toString();
    }

    /** Anzahl Tage von a nach b (b − a). */
    public static int diffDays(String a, String b) {
        return (int) ChronoUnit.DAYS.between(parse(a), parse(b));
    }

    /** Wochentag mit Montag = 0 … Sonntag = 6. */
    public static int weekdayIndex(String iso) {
        return parse(iso).getDayOfWeek().getValue() - 1;
    }

    /** Montag der Woche, in der das Datum liegt. */
    public static String startOfWeek(String iso) {
        return addDays(iso, -weekdayIndex(iso));
    }

    public static String startOfMonth(String iso) {
        return iso.substring(0, 7) + "-01";
    }

    public static int daysInMonth(String iso) {
        return parse(iso).lengthOfMonth();
    }

    public static String addMonths(String iso, int months) {
        return parse(startOfMonth(iso)).plusMonths(months).toString();
    }

    /** Alle Tage von "from" bis einschließlich "to". */
    public static List<String> dateRange(String from, String to) {
        List<String> out = new ArrayList<>();
        for (String d = from; d.compareTo(to) <= 0; d = addDays(d, 1)) out.add(d);
        return out;
    }

    /** Alter in vollen Jahren an einem bestimmten Tag. */
    public static int ageOn(String birthDate, String onDate) {
        String[] b = birthDate.split("-");
        String[] d = onDate.split("-");
        int by = Integer.parseInt(b[0]);
        int bm = Integer.parseInt(b[1]);
        int bd = Integer.parseInt(b[2]);
        int y = Integer.parseInt(d[0]);
        int m = Integer.parseInt(d[1]);
        int day = Integer.parseInt(d[2]);
        int age = y - by;
        if (m < bm || (m == bm && day < bd)) age -= 1;
        return age;
    }

    public static int ageOn(String birthDate) {
        return ageOn(birthDate, todayIso());
    }

    /** Erster Tag des aktuellen Monats in UTC als Zeitstempel (Beginn des Monatsbudgets). */
    public static String monthStartIso() {
        LocalDate now = LocalDate.now(ZoneOffset.UTC);
        return iso(now.withDayOfMonth(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    }

    /** Erster Tag des nächsten Monats (UTC) als "YYYY-MM-DD". */
    public static String nextMonthStart() {
        return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).plusMonths(1).toString();
    }
}
