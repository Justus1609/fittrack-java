package de.fittrack.lib;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Liest Termine aus einer iCalendar-Datei (RFC 5545), wie sie Google, Apple/iCloud und Outlook als Abo-Link anbieten.
 *
 * Unterstützt: gefaltete Zeilen, Zeitzonen (TZID, UTC „Z“, ohne Angabe = Zeitzone des Servers), ganztägige Termine,
 * DTEND oder DURATION, Wiederholungen (RRULE mit FREQ DAILY/WEEKLY/MONTHLY/YEARLY, INTERVAL, COUNT, UNTIL, BYDAY bei
 * wöchentlich), Ausnahmen (EXDATE), geänderte Einzeltermine (RECURRENCE-ID), abgesagte (STATUS:CANCELLED) und als „frei“
 * markierte Termine (TRANSP:TRANSPARENT). Alles andere wird ignoriert – lieber ein Termin zu wenig als ein Absturz.
 */
public final class IcsImport {

    /** Höchstens so viele Wiederholungen pro Serie (Schutz vor endlosen Regeln). */
    static final int MAX_INSTANCES = 2000;
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
    private static final DateTimeFormatter D = DateTimeFormatter.BASIC_ISO_DATE;

    private IcsImport() {
    }

    /** Ein Termin (bei Serien: ein einzelnes Vorkommen) in der Zeitzone des Servers. */
    public record Occurrence(String uid, String summary, LocalDateTime start, LocalDateTime end, boolean allDay, boolean free) {
        public long minutes() {
            return ChronoUnit.MINUTES.between(start, end);
        }
    }

    private record Prop(String name, Map<String, String> params, String value) {
    }

    private static final class Event {
        final Map<String, Prop> props = new HashMap<>();
        final List<Prop> exdates = new ArrayList<>();
    }

    /** Termine, die den Zeitraum [from, to) berühren, nach Beginn sortiert. */
    public static List<Occurrence> parse(String ics, LocalDateTime from, LocalDateTime to, ZoneId zone) {
        List<Event> events = new ArrayList<>();
        Event current = null;
        for (String line : unfold(ics)) {
            if (line.equalsIgnoreCase("BEGIN:VEVENT")) {
                current = new Event();
                continue;
            }
            if (line.equalsIgnoreCase("END:VEVENT")) {
                if (current != null) events.add(current);
                current = null;
                continue;
            }
            if (current == null) continue;
            Prop p = prop(line);
            if (p == null) continue;
            if (p.name().equals("EXDATE")) current.exdates.add(p);
            else current.props.putIfAbsent(p.name(), p);
        }

        // Geänderte Einzeltermine ersetzen das Vorkommen ihrer Serie
        Map<String, Set<LocalDateTime>> overridden = new HashMap<>();
        for (Event e : events) {
            Prop rid = e.props.get("RECURRENCE-ID");
            Prop uid = e.props.get("UID");
            if (rid == null || uid == null) continue;
            LocalDateTime t = time(rid, zone);
            if (t != null) overridden.computeIfAbsent(uid.value(), k -> new HashSet<>()).add(t);
        }

        List<Occurrence> out = new ArrayList<>();
        for (Event e : events) {
            try {
                expand(e, from, to, zone, overridden, out);
            } catch (RuntimeException ignored) {
                // Ein kaputter Termin soll die übrigen nicht verhindern
            }
        }
        out.sort((a, b) -> a.start().compareTo(b.start()));
        return out;
    }

    private static void expand(Event e, LocalDateTime from, LocalDateTime to, ZoneId zone, Map<String, Set<LocalDateTime>> overridden,
                               List<Occurrence> out) {
        Prop status = e.props.get("STATUS");
        if (status != null && status.value().equalsIgnoreCase("CANCELLED")) return;
        Prop dtstart = e.props.get("DTSTART");
        if (dtstart == null) return;
        boolean allDay = "DATE".equalsIgnoreCase(dtstart.params().get("VALUE")) || dtstart.value().length() == 8;
        LocalDateTime start = time(dtstart, zone);
        if (start == null) return;
        LocalDateTime end = null;
        Prop dtend = e.props.get("DTEND");
        if (dtend != null) end = time(dtend, zone);
        Prop duration = e.props.get("DURATION");
        if (end == null && duration != null) end = start.plus(duration(duration.value()));
        if (end == null || !end.isAfter(start)) end = allDay ? start.plusDays(1) : start.plusHours(1);
        long lengthMin = ChronoUnit.MINUTES.between(start, end);
        String summary = text(e.props.get("SUMMARY"));
        String uid = e.props.containsKey("UID") ? e.props.get("UID").value() : summary + start;
        Prop transp = e.props.get("TRANSP");
        boolean free = transp != null && transp.value().equalsIgnoreCase("TRANSPARENT");

        Set<LocalDateTime> skip = new HashSet<>(overridden.getOrDefault(e.props.containsKey("RECURRENCE-ID") ? "" : uid, Set.of()));
        for (Prop ex : e.exdates) {
            for (String v : ex.value().split(",")) {
                LocalDateTime t = time(new Prop("EXDATE", ex.params(), v.trim()), zone);
                if (t != null) skip.add(t);
            }
        }

        Prop rrule = e.props.get("RRULE");
        if (rrule == null || e.props.containsKey("RECURRENCE-ID")) {
            add(out, uid, summary, start, start.plusMinutes(lengthMin), allDay, free, from, to);
            return;
        }
        Map<String, String> rule = new HashMap<>();
        for (String part : rrule.value().split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) rule.put(part.substring(0, eq).toUpperCase(Locale.ROOT), part.substring(eq + 1));
        }
        String freq = rule.getOrDefault("FREQ", "");
        int interval = Math.max(1, parseInt(rule.get("INTERVAL"), 1));
        int count = parseInt(rule.get("COUNT"), Integer.MAX_VALUE);
        LocalDateTime until = rule.containsKey("UNTIL") ? time(new Prop("UNTIL", Map.of(), rule.get("UNTIL")), zone) : null;
        List<DayOfWeek> byDay = new ArrayList<>();
        if (rule.containsKey("BYDAY") && freq.equals("WEEKLY")) {
            for (String d : rule.get("BYDAY").split(",")) {
                DayOfWeek dow = dayOf(d.replaceAll("[^A-Z]", ""));
                if (dow != null) byDay.add(dow);
            }
        }
        if (byDay.isEmpty()) byDay.add(start.getDayOfWeek());
        byDay.sort(null);

        int produced = 0;
        int steps = 0;
        LocalDateTime cursor = start;
        while (produced < count && steps < MAX_INSTANCES && !cursor.isAfter(to)) {
            List<LocalDateTime> candidates = new ArrayList<>();
            switch (freq) {
                case "DAILY" -> candidates.add(cursor);
                case "WEEKLY" -> {
                    LocalDate monday = cursor.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                    for (DayOfWeek d : byDay) candidates.add(LocalDateTime.of(monday.with(TemporalAdjusters.nextOrSame(d)), start.toLocalTime()));
                }
                case "MONTHLY", "YEARLY" -> candidates.add(cursor);
                default -> {
                    add(out, uid, summary, start, start.plusMinutes(lengthMin), allDay, free, from, to);
                    return;
                }
            }
            for (LocalDateTime c : candidates) {
                if (c.isBefore(start)) continue;
                if (until != null && c.isAfter(until)) return;
                if (produced >= count) return;
                produced++;
                if (skip.contains(c)) continue;
                add(out, uid, summary, c, c.plusMinutes(lengthMin), allDay, free, from, to);
            }
            steps++;
            cursor = switch (freq) {
                case "DAILY" -> cursor.plusDays(interval);
                case "WEEKLY" -> cursor.plusWeeks(interval);
                case "MONTHLY" -> cursor.plusMonths(interval);
                default -> cursor.plusYears(interval);
            };
        }
    }

    private static void add(List<Occurrence> out, String uid, String summary, LocalDateTime start, LocalDateTime end, boolean allDay, boolean free,
                            LocalDateTime from, LocalDateTime to) {
        if (end.isAfter(from) && start.isBefore(to)) out.add(new Occurrence(uid, summary, start, end, allDay, free));
    }

    /** ISO-Dauer wie PT1H30M, P1D, P1DT2H oder P1W. */
    static java.time.Duration duration(String v) {
        String s = v.trim().toUpperCase(Locale.ROOT).replaceFirst("^[+]", "");
        java.util.regex.Matcher weeks = java.util.regex.Pattern.compile("^P(\\d+)W$").matcher(s);
        if (weeks.matches()) return java.time.Duration.ofDays(7L * Integer.parseInt(weeks.group(1)));
        return java.time.Duration.parse(s);
    }

    private static int parseInt(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static DayOfWeek dayOf(String code) {
        return switch (code) {
            case "MO" -> DayOfWeek.MONDAY;
            case "TU" -> DayOfWeek.TUESDAY;
            case "WE" -> DayOfWeek.WEDNESDAY;
            case "TH" -> DayOfWeek.THURSDAY;
            case "FR" -> DayOfWeek.FRIDAY;
            case "SA" -> DayOfWeek.SATURDAY;
            case "SU" -> DayOfWeek.SUNDAY;
            default -> null;
        };
    }

    /** Zeitpunkt in der Zeitzone des Servers (ganztägig: Mitternacht). */
    static LocalDateTime time(Prop p, ZoneId zone) {
        String v = p.value().trim();
        try {
            if (v.length() == 8) return LocalDate.parse(v, D).atStartOfDay();
            if (v.endsWith("Z")) {
                return LocalDateTime.parse(v.substring(0, v.length() - 1), DT).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime();
            }
            LocalDateTime local = LocalDateTime.parse(v.length() > 15 ? v.substring(0, 15) : v, DT);
            String tzid = p.params().get("TZID");
            if (tzid == null) return local;
            ZoneId src;
            try {
                src = ZoneId.of(tzid.replace("\"", ""));
            } catch (RuntimeException e) {
                return local;
            }
            return local.atZone(src).withZoneSameInstant(zone).toLocalDateTime();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(Prop p) {
        if (p == null) return "Termin";
        String v = p.value().replace("\\n", " ").replace("\\N", " ").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\").trim();
        return v.isEmpty() ? "Termin" : v;
    }

    /** NAME;PARAM=WERT;…:WERT */
    private static Prop prop(String line) {
        int colon = -1;
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') quoted = !quoted;
            if (c == ':' && !quoted) {
                colon = i;
                break;
            }
        }
        if (colon <= 0) return null;
        String[] head = line.substring(0, colon).split(";");
        Map<String, String> params = new HashMap<>();
        for (int i = 1; i < head.length; i++) {
            int eq = head[i].indexOf('=');
            if (eq > 0) params.put(head[i].substring(0, eq).toUpperCase(Locale.ROOT), head[i].substring(eq + 1));
        }
        return new Prop(head[0].toUpperCase(Locale.ROOT), params, line.substring(colon + 1));
    }

    /** Gefaltete Zeilen (Fortsetzung beginnt mit Leerzeichen oder Tab) zusammensetzen. */
    static List<String> unfold(String ics) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = null;
        for (String raw : ics.split("\r?\n")) {
            if (!raw.isEmpty() && (raw.charAt(0) == ' ' || raw.charAt(0) == '\t')) {
                if (cur != null) cur.append(raw, 1, raw.length());
                continue;
            }
            if (cur != null) out.add(cur.toString());
            cur = new StringBuilder(raw);
        }
        if (cur != null) out.add(cur.toString());
        return out;
    }

    /** Uhrzeit „HH:MM“ */
    public static String hhmm(LocalTime t) {
        return String.format(Locale.ROOT, "%02d:%02d", t.getHour(), t.getMinute());
    }
}
