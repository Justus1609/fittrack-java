package de.fittrack.lib;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Kalenderdateien im iCalendar-Format (RFC 5545), z. B. für Apple-, Google- oder Outlook-Kalender
 * (Port von server/lib/ics.js).
 *
 * Ohne Uhrzeit werden ganztägige Termine erzeugt (keine Zeitzonenprobleme).
 * Mit Uhrzeit wird „floating time“ verwendet: Der Termin gilt in der Zeitzone des Kalenders.
 */
public final class Ics {

    private static final String CRLF = "\r\n";
    private static final DateTimeFormatter COMPACT = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss");

    private Ics() {
    }

    /** Ein Termin. time ("HH:MM") und durationMin dürfen null sein. */
    public record Event(String uid, String date, String time, Integer durationMin, String summary, String description, String category) {
    }

    private static String escapeText(String value) {
        return (value == null ? "" : value)
                .replace("\\", "\\\\")
                .replace(";", "\\;")
                .replace(",", "\\,")
                .replaceAll("\r?\n", "\\\\n");
    }

    /** Zeilen dürfen höchstens 75 Byte lang sein; längere werden umgebrochen (Folgezeile beginnt mit Leerzeichen). */
    static String foldLine(String line) {
        if (line.getBytes(StandardCharsets.UTF_8).length <= 75) return line;
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int currentBytes = 0;
        int i = 0;
        while (i < line.length()) {
            int cp = line.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int charBytes = ch.getBytes(StandardCharsets.UTF_8).length;
            int limit = parts.isEmpty() ? 75 : 74; // Folgezeilen: 1 Byte für das Leerzeichen
            if (currentBytes + charBytes > limit) {
                parts.add(current.toString());
                current.setLength(0);
                currentBytes = 0;
            }
            current.append(ch);
            currentBytes += charBytes;
            i += Character.charCount(cp);
        }
        parts.add(current.toString());
        return String.join(CRLF + " ", parts);
    }

    private static String compactDate(String iso) {
        return iso.replace("-", "");
    }

    private static String nextDay(String iso) {
        return LocalDate.parse(iso).plusDays(1).toString();
    }

    private static String localDateTime(String isoDate, String time, int addMinutes) {
        String[] hm = time.split(":");
        int minutes = Integer.parseInt(hm[0]) * 60 + Integer.parseInt(hm[1]) + addMinutes;
        LocalDateTime dt = LocalDate.parse(isoDate).atStartOfDay().plusMinutes(minutes);
        return COMPACT.format(dt);
    }

    public static String buildCalendar(String name, List<Event> events) {
        String stamp = COMPACT.format(LocalDateTime.ofInstant(Instant.now(), ZoneOffset.UTC)) + "Z";
        List<String> lines = new ArrayList<>(List.of(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//FitTrack//Trainingsplan//DE",
                "CALSCALE:GREGORIAN",
                "METHOD:PUBLISH",
                "X-WR-CALNAME:" + escapeText(name)));
        for (Event e : events) {
            lines.add("BEGIN:VEVENT");
            lines.add("UID:" + e.uid());
            lines.add("DTSTAMP:" + stamp);
            if (e.time() != null && !e.time().isEmpty()) {
                int duration = e.durationMin() == null || e.durationMin() == 0 ? 60 : e.durationMin();
                lines.add("DTSTART:" + localDateTime(e.date(), e.time(), 0));
                lines.add("DTEND:" + localDateTime(e.date(), e.time(), Math.max(15, duration)));
            } else {
                lines.add("DTSTART;VALUE=DATE:" + compactDate(e.date()));
                lines.add("DTEND;VALUE=DATE:" + compactDate(nextDay(e.date())));
            }
            lines.add("SUMMARY:" + escapeText(e.summary()));
            if (e.description() != null && !e.description().isEmpty()) lines.add("DESCRIPTION:" + escapeText(e.description()));
            if (e.category() != null && !e.category().isEmpty()) lines.add("CATEGORIES:" + escapeText(e.category()));
            lines.add("TRANSP:OPAQUE");
            lines.add("END:VEVENT");
        }
        lines.add("END:VCALENDAR");
        List<String> folded = new ArrayList<>();
        for (String l : lines) folded.add(foldLine(l));
        return String.join(CRLF, folded) + CRLF;
    }
}
