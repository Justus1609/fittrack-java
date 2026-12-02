package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.config.BuildInfo;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.IcsImport;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.CalendarSourceRepository;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Kalender-Import (Feature 4): FitTrack liest den eigenen Kalender – über den geheimen iCal-Link von Google,
 * Apple/iCloud oder Outlook oder eine hochgeladene .ics-Datei – und erkennt daraus
 * <ul>
 *   <li><b>feste Sporttermine</b> (z. B. „Fußballtraining“, „Yoga“, „Lauftreff“) – sie zählen als Training,</li>
 *   <li><b>belegte Zeiten</b> (alle anderen Termine) und damit die <b>freien Zeitfenster</b> innerhalb der
 *       Trainingszeiten des Nutzers (Standard 06:00–21:30).</li>
 * </ul>
 * Genutzt wird das beim Erstellen von Trainingsplänen (Prompt und Anpassung danach, {@link CalendarFitService}),
 * beim Abgleich bestehender Pläne und bei Terminvorschlägen für gemeinsame Trainings (Connect).
 *
 * Datenschutz und Sicherheit: Link bzw. Datei liegen verschlüsselt in der Datenbank, die Termine nur 30 Minuten im
 * Arbeitsspeicher. Abgerufen wird nur über http(s) und nie ins lokale Netz (Schutz vor SSRF), höchstens 2 MB.
 */
public final class CalendarImportService {

    private static final Logger LOG = Logger.getLogger(CalendarImportService.class.getName());
    static final int MAX_SOURCES = 5;
    static final int MAX_BYTES = 2 * 1024 * 1024;
    static final Duration TTL = Duration.ofMinutes(30);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    /** Pause zwischen zwei Terminen, damit das Training nicht direkt am Termin klebt. */
    static final int BUFFER_MIN = 15;
    private static final Pattern TIME = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");

    private record Cached(String ics, Instant at) {
    }

    private static final Map<Long, Cached> CACHE = new ConcurrentHashMap<>();
    private static volatile HttpClient http;

    private CalendarImportService() {
    }

    /** Ein Termin an einem Tag (mehrtägige Termine sind auf die Tage aufgeteilt). sport ≠ null = Sporttermin. */
    public record Busy(String date, LocalTime start, LocalTime end, boolean allDay, boolean blocksDay, String title, String sport,
                       String intensity) {
        public ObjectNode json() {
            return Json.obj("date", date, "start", allDay ? null : IcsImport.hhmm(start), "end", allDay ? null : end.equals(LocalTime.MAX) ? "24:00" : IcsImport.hhmm(end),
                    "allDay", allDay, "title", title, "sport", sport, "intensity", intensity);
        }
    }

    /** Freies Zeitfenster an einem Tag. */
    public record Slot(LocalTime start, LocalTime end) {
        public long minutes() {
            return Duration.between(start, end).toMinutes();
        }
    }

    // ------------------------------------------------------------------ Sporttermine erkennen

    private record Rule(Pattern pattern, String sport, String intensity) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule(Pattern.compile("(spiel|match|turnier|wettkampf|rennen|marathon|triathlon|punktspiel|liga)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), null, "hart"),
            new Rule(Pattern.compile("(lauf|laufen|jogg|run\\b|running|lauftreff|parkrun)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), "run", "mittel"),
            new Rule(Pattern.compile("(rad\\b|radfahren|rennrad|mtb|bike|cycling|spinning|indoor.?cycling)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), "bike", "mittel"),
            new Rule(Pattern.compile("(schwimm|swim|aquafit)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), "swim", "mittel"),
            new Rule(Pattern.compile("(yoga|pilates|mobility|dehnen|stretching)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), "mobility", "locker"),
            new Rule(Pattern.compile("(gym|fitnessstudio|krafttraining|kraft\\b|crossfit|hyrox|workout|bootcamp)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), "strength", "mittel"),
            new Rule(Pattern.compile("(fußball|fussball|handball|basketball|volleyball|hockey|tennis|badminton|squash|tischtennis|rugby|"
                    + "klettern|bouldern|tanzen|tanzkurs|boxen|kampfsport|judo|karate|rudern|kanu|ski|reiten|sport|training|verein)",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), "other", "mittel"));

    /** Ganztägige Termine, an denen kein Training passt (Reisen, Krankheit …). Geburtstage, Feiertage usw. blockieren nicht. */
    private static final Pattern BLOCKS_DAY = Pattern.compile("(dienstreise|geschäftsreise|reise|flug|krank|messe|konferenz|seminar|umzug|hochzeit|klausur|prüfung)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** [sport, intensity] eines Termins oder null, wenn er kein Sporttermin ist. */
    static String[] classify(String title) {
        String t = title == null ? "" : title;
        String hard = null;
        for (Rule r : RULES) {
            if (!r.pattern().matcher(t).find()) continue;
            if (r.sport() == null) {
                hard = r.intensity();
                continue;
            }
            return new String[] {r.sport(), hard != null ? hard : r.intensity()};
        }
        return null;
    }

    // ------------------------------------------------------------------ Quellen verwalten

    /** webcal:// → https://, nur http(s), keine Zugangsdaten in der Adresse. */
    static URI validUrl(String raw) {
        String s = raw.trim();
        if (s.toLowerCase(Locale.ROOT).startsWith("webcal://")) s = "https://" + s.substring(9);
        URI uri;
        try {
            uri = URI.create(s);
        } catch (IllegalArgumentException e) {
            throw HttpError.badRequest("Das ist keine gültige Adresse.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) throw HttpError.badRequest("Der Link muss mit https://, http:// oder webcal:// beginnen.");
        if (uri.getHost() == null || uri.getHost().isBlank()) throw HttpError.badRequest("Das ist keine gültige Adresse.");
        if (uri.getUserInfo() != null) throw HttpError.badRequest("Bitte keinen Benutzernamen oder kein Passwort in die Adresse schreiben.");
        return uri;
    }

    /** Schutz vor SSRF: keine Adressen auf dem eigenen Rechner oder im lokalen Netz. */
    static void checkHost(URI uri) {
        if (AppConfig.get().calendarAllowPrivate) return;
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(uri.getHost());
        } catch (UnknownHostException e) {
            throw HttpError.badRequest("Die Adresse " + uri.getHost() + " ist nicht erreichbar.");
        }
        for (InetAddress a : addresses) {
            boolean uniqueLocal = a instanceof Inet6Address && (a.getAddress()[0] & 0xfe) == 0xfc;
            if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress() || uniqueLocal) {
                throw HttpError.badRequest("Kalender im lokalen Netz oder auf diesem Rechner kann FitTrack nicht abrufen.");
            }
        }
    }

    private static HttpClient client() {
        HttpClient c = http;
        if (c == null) {
            synchronized (CalendarImportService.class) {
                if (http == null) http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
                c = http;
            }
        }
        return c;
    }

    /** Lädt einen Kalender; Weiterleitungen werden einzeln geprüft (höchstens drei). */
    static String fetch(String url) {
        URI uri = validUrl(url);
        for (int hop = 0; hop < 4; hop++) {
            checkHost(uri);
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(TIMEOUT)
                    .header("Accept", "text/calendar, text/plain;q=0.8, */*;q=0.5")
                    .header("User-Agent", "FitTrack/" + BuildInfo.VERSION).GET().build();
            HttpResponse<InputStream> res;
            try {
                res = client().send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                throw new HttpError(502, "Der Kalender ist gerade nicht erreichbar.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new HttpError(502, "Der Kalender ist gerade nicht erreichbar.");
            }
            int status = res.statusCode();
            if (status >= 300 && status < 400) {
                String location = res.headers().firstValue("Location").orElse(null);
                close(res);
                if (location == null) break;
                uri = validUrl(uri.resolve(location).toString());
                continue;
            }
            try (InputStream in = res.body()) {
                if (status == 401 || status == 403 || status == 404) throw HttpError.badRequest("Der Kalender-Link funktioniert nicht (mehr). Ist es der geheime iCal-Link?");
                if (status < 200 || status >= 300) throw new HttpError(502, "Der Kalender ist gerade nicht erreichbar (" + status + ").");
                byte[] bytes = in.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw HttpError.badRequest("Der Kalender ist zu groß (höchstens 2 MB).");
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (!text.contains("BEGIN:VCALENDAR")) throw HttpError.badRequest("Unter dem Link liegt kein Kalender im iCal-Format.");
                return text;
            } catch (IOException e) {
                throw new HttpError(502, "Der Kalender ist gerade nicht erreichbar.");
            }
        }
        throw new HttpError(502, "Der Kalender leitet zu oft weiter.");
    }

    private static void close(HttpResponse<InputStream> res) {
        try {
            res.body().close();
        } catch (IOException ignored) {
            // egal
        }
    }

    /** Kalender verbinden: { url, name? } (Abo-Link) oder { ics, name? } (Inhalt einer .ics-Datei). */
    public static ObjectNode add(long userId, JsonNode body) {
        if (CalendarSourceRepository.count(userId) >= MAX_SOURCES) throw HttpError.badRequest("Höchstens " + MAX_SOURCES + " Kalender.");
        String name = Validate.textOpt(body.get("name"), "Name", 60);
        if (body.hasNonNull("ics")) {
            String ics = Validate.text(body.get("ics"), "Kalenderdatei", MAX_BYTES);
            if (!ics.contains("BEGIN:VCALENDAR")) throw HttpError.badRequest("Die Datei ist kein Kalender im iCal-Format (.ics).");
            CalendarSourceRepository.add(userId, "file", Json.obj("name", name != null ? name : "Hochgeladener Kalender", "ics", ics));
            return overview(userId);
        }
        String url = Validate.text(body.get("url"), "Kalender-Link", 2000);
        String text = fetch(url);
        long id = CalendarSourceRepository.add(userId, "url", Json.obj("name", name != null ? name : hostName(url), "url", validUrl(url).toString()));
        CACHE.put(id, new Cached(text, Instant.now()));
        CalendarSourceRepository.setSync(id, null);
        return overview(userId);
    }

    private static String hostName(String url) {
        String host = validUrl(url).getHost().toLowerCase(Locale.ROOT);
        if (host.contains("google")) return "Google Kalender";
        if (host.contains("icloud")) return "iCloud-Kalender";
        if (host.contains("outlook") || host.contains("office365") || host.contains("live.com")) return "Outlook-Kalender";
        return host;
    }

    public static void delete(long userId, long id) {
        if (!CalendarSourceRepository.delete(userId, id)) throw HttpError.notFound("Kalender nicht gefunden.");
        CACHE.remove(id);
    }

    public static ObjectNode setWindow(long userId, JsonNode body) {
        String start = Validate.text(body.get("start"), "Frühestens", 5);
        String end = Validate.text(body.get("end"), "Spätestens", 5);
        if (!TIME.matcher(start).matches() || !TIME.matcher(end).matches()) throw HttpError.badRequest("Uhrzeiten bitte als HH:MM angeben.");
        if (Duration.between(LocalTime.parse(start), LocalTime.parse(end)).toMinutes() < 120) throw HttpError.badRequest("Das Zeitfenster sollte mindestens zwei Stunden lang sein.");
        CalendarSourceRepository.setWindow(userId, start, end);
        return overview(userId);
    }

    public static boolean connected(long userId) {
        return CalendarSourceRepository.count(userId) > 0;
    }

    /** Beim Herunterfahren: HTTP-Client und zwischengespeicherte Kalender freigeben. */
    public static synchronized void shutdown() {
        de.fittrack.lib.HttpClients.close(http);
        http = null;
        CACHE.clear();
    }

    /** Nur für Tests: zwischengespeicherte Kalender vergessen. */
    public static void clearCache() {
        CACHE.clear();
    }

    // ------------------------------------------------------------------ Termine lesen

    private static String icsOf(ObjectNode source, boolean force) {
        long id = source.get("id").asLong();
        if ("file".equals(Json.str(source, "kind"))) return Json.str(source, "ics");
        Cached c = CACHE.get(id);
        if (!force && c != null && c.at().plus(TTL).isAfter(Instant.now())) return c.ics();
        try {
            String text = fetch(source.get("url").asText());
            CACHE.put(id, new Cached(text, Instant.now()));
            CalendarSourceRepository.setSync(id, null);
            return text;
        } catch (HttpError e) {
            CalendarSourceRepository.setSync(id, e.getMessage());
            LOG.fine("[Kalender] Abruf fehlgeschlagen: " + e.getMessage());
            return c != null ? c.ics() : null; // lieber alte Termine als keine
        }
    }

    /** Termine im Zeitraum [from, to] (Datumsangaben), nach Tag aufgeteilt. Als „frei“ markierte Termine fehlen. */
    public static List<Busy> events(long userId, String from, String to) {
        return events(userId, from, to, false);
    }

    static List<Busy> events(long userId, String from, String to, boolean force) {
        List<Busy> out = new ArrayList<>();
        ZoneId zone = ZoneId.systemDefault();
        LocalDateTime start = LocalDate.parse(from).atStartOfDay();
        LocalDateTime end = LocalDate.parse(to).plusDays(1).atStartOfDay();
        for (ObjectNode source : CalendarSourceRepository.list(userId)) {
            String ics = icsOf(source, force);
            if (ics == null) continue;
            for (IcsImport.Occurrence o : IcsImport.parse(ics, start, end, zone)) {
                if (o.free()) continue;
                String[] sport = o.allDay() ? null : classify(o.summary());
                boolean blocks = o.allDay() && BLOCKS_DAY.matcher(o.summary()).find();
                LocalDate first = o.start().toLocalDate();
                boolean endsAtMidnight = o.end().toLocalTime().equals(LocalTime.MIDNIGHT);
                LocalDate last = o.allDay() || endsAtMidnight ? o.end().toLocalDate().minusDays(1) : o.end().toLocalDate();
                if (last.isBefore(first)) last = first;
                for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(1)) {
                    if (d.isBefore(start.toLocalDate()) || !d.isBefore(end.toLocalDate())) continue;
                    LocalTime s = o.allDay() || d.isAfter(first) ? LocalTime.MIN : o.start().toLocalTime();
                    LocalTime e = o.allDay() || d.isBefore(last) || endsAtMidnight ? LocalTime.MAX : o.end().toLocalTime();
                    if (!o.allDay() && !e.isAfter(s)) continue;
                    out.add(new Busy(d.toString(), s, e, o.allDay(), blocks, o.summary(), sport == null ? null : sport[0], sport == null ? null : sport[1]));
                }
            }
        }
        out.sort((a, b) -> a.date().equals(b.date()) ? a.start().compareTo(b.start()) : a.date().compareTo(b.date()));
        return out;
    }

    public static Map<String, List<Busy>> byDate(long userId, String from, String to) {
        Map<String, List<Busy>> out = new HashMap<>();
        for (Busy b : events(userId, from, to)) out.computeIfAbsent(b.date(), k -> new ArrayList<>()).add(b);
        return out;
    }

    /** Freie Zeitfenster eines Tages innerhalb der Trainingszeiten, mit Puffer um Termine; null-Liste = Tag blockiert. */
    public static List<Slot> freeSlots(String[] window, List<Busy> day) {
        LocalTime from = LocalTime.parse(window[0]);
        LocalTime to = LocalTime.parse(window[1]);
        List<Slot> free = new ArrayList<>();
        if (day != null && day.stream().anyMatch(Busy::blocksDay)) return free;
        List<LocalTime[]> busy = new ArrayList<>();
        if (day != null) {
            for (Busy b : day) {
                if (b.allDay()) continue;
                LocalTime s = b.start().minusMinutes(BUFFER_MIN).isAfter(b.start()) ? LocalTime.MIN : b.start().minusMinutes(BUFFER_MIN);
                LocalTime e = b.end().equals(LocalTime.MAX) || b.end().plusMinutes(BUFFER_MIN).isBefore(b.end()) ? LocalTime.MAX : b.end().plusMinutes(BUFFER_MIN);
                busy.add(new LocalTime[] {s, e});
            }
        }
        busy.sort((a, b) -> a[0].compareTo(b[0]));
        LocalTime cursor = from;
        for (LocalTime[] b : busy) {
            if (!b[1].isAfter(cursor)) continue;
            if (b[0].isAfter(cursor)) free.add(new Slot(cursor, b[0].isBefore(to) ? b[0] : to));
            if (!b[1].isBefore(to)) {
                cursor = to;
                break;
            }
            cursor = b[1];
        }
        if (cursor.isBefore(to)) free.add(new Slot(cursor, to));
        free.removeIf(s -> s.minutes() <= 0);
        return free;
    }

    /**
     * Beste Startzeit für eine Einheit dieser Länge: werktags bevorzugt ab 17 Uhr (nach der Arbeit), am Wochenende
     * ab 9 Uhr; sonst das erste passende Fenster. null = kein Fenster lang genug.
     */
    public static LocalTime bestStart(String date, List<Slot> slots, int minutes) {
        boolean weekend = Dates.weekdayIndex(date) >= 5;
        LocalTime preferred = weekend ? LocalTime.of(9, 0) : LocalTime.of(17, 0);
        LocalTime fallback = null;
        for (Slot s : slots) {
            LocalTime start = roundUp(s.start());
            if (Duration.between(start, s.end()).toMinutes() < minutes) continue;
            if (fallback == null) fallback = start;
            LocalTime candidate = start.isBefore(preferred) ? preferred : start;
            if (!candidate.isBefore(start) && Duration.between(candidate, s.end()).toMinutes() >= minutes) return candidate;
        }
        return fallback;
    }

    private static LocalTime roundUp(LocalTime t) {
        int m = t.getMinute() % 15;
        LocalTime r = m == 0 ? t.withSecond(0).withNano(0) : t.plusMinutes(15 - m).withSecond(0).withNano(0);
        return r.isBefore(t) ? t : r;
    }

    // ------------------------------------------------------------------ Übersicht und Prompt

    private static final String[] WEEKDAYS = {"Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"};

    /** Regelmäßige Sporttermine: gleicher Titel, Wochentag und Uhrzeit mindestens zweimal in den nächsten Wochen. */
    static List<ObjectNode> recurringSport(List<Busy> events) {
        Map<String, List<Busy>> groups = new LinkedHashMap<>();
        for (Busy b : events) {
            if (b.sport() == null) continue;
            String key = Dates.weekdayIndex(b.date()) + "|" + IcsImport.hhmm(b.start()) + "|" + b.title().toLowerCase(Locale.ROOT);
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(b);
        }
        List<ObjectNode> out = new ArrayList<>();
        for (List<Busy> g : groups.values()) {
            Busy b = g.get(0);
            out.add(Json.obj("weekday", Dates.weekdayIndex(b.date()), "weekdayLabel", Constants.weekdayLong(Dates.weekdayIndex(b.date())),
                    "start", IcsImport.hhmm(b.start()), "end", b.end().equals(LocalTime.MAX) ? "24:00" : IcsImport.hhmm(b.end()),
                    "title", b.title(), "sport", b.sport(), "intensity", b.intensity(), "count", g.size(), "recurring", g.size() >= 2));
        }
        out.sort((a, b) -> a.get("weekday").asInt() != b.get("weekday").asInt() ? a.get("weekday").asInt() - b.get("weekday").asInt()
                : a.get("start").asText().compareTo(b.get("start").asText()));
        return out;
    }

    /** Alles für die Karte im Profil. */
    public static ObjectNode overview(long userId) {
        String today = Dates.todayIso();
        ArrayNode sources = Json.arr();
        for (ObjectNode s : CalendarSourceRepository.list(userId)) {
            sources.add(Json.obj("id", s.get("id"), "kind", s.get("kind"), "name", s.get("name"), "lastSyncAt", s.get("lastSyncAt"),
                    "lastError", s.get("lastError")));
        }
        String[] window = CalendarSourceRepository.window(userId);
        ObjectNode out = Json.obj("sources", sources, "window", Json.obj("start", window[0], "end", window[1]), "maxSources", MAX_SOURCES);
        if (sources.isEmpty()) return out;
        List<Busy> events = events(userId, today, Dates.addDays(today, 27));
        ArrayNode upcoming = Json.arr();
        for (Busy b : events) if (upcoming.size() < 12 && b.date().compareTo(Dates.addDays(today, 6)) <= 0) upcoming.add(b.json());
        ArrayNode sport = Json.arr();
        for (ObjectNode o : recurringSport(events)) sport.add(o);
        // Wie viel Zeit ist in der kommenden Woche frei?
        int freeDays = 0;
        Map<String, List<Busy>> byDate = new HashMap<>();
        for (Busy b : events) byDate.computeIfAbsent(b.date(), k -> new ArrayList<>()).add(b);
        for (String d : Dates.dateRange(today, Dates.addDays(today, 6))) {
            if (freeSlots(window, byDate.get(d)).stream().anyMatch(s -> s.minutes() >= 60)) freeDays++;
        }
        out.set("upcoming", upcoming);
        out.set("sport", sport);
        out.put("eventsNext4Weeks", events.size());
        out.put("freeDaysThisWeek", freeDays);
        return out;
    }

    /** Zeilen für den Prompt beim Erstellen eines Trainingsplans (leer ohne Kalender). */
    public static List<String> promptLines(long userId, String from, String to) {
        if (!connected(userId)) return List.of();
        List<Busy> events = events(userId, from, to);
        List<String> lines = new ArrayList<>();
        List<ObjectNode> sport = recurringSport(events);
        List<String> fixed = new ArrayList<>();
        for (ObjectNode s : sport) {
            if (!s.get("recurring").asBoolean()) continue;
            fixed.add(s.get("weekdayLabel").asText() + " " + s.get("start").asText() + "–" + s.get("end").asText() + " „" + s.get("title").asText()
                    + "“ (" + Constants.text(Constants.SPORTS, s.get("sport").asText()) + ", " + s.get("intensity").asText() + ")");
        }
        if (!fixed.isEmpty()) {
            lines.add("Feste Sporttermine aus dem Kalender des Nutzers (zählen als Training, plane an diesen Tagen keine weitere harte Einheit "
                    + "und am Tag danach eher locker): " + String.join("; ", fixed) + ".");
        }
        Map<Integer, Integer> busyDays = new HashMap<>();
        Map<String, List<Busy>> byDate = new HashMap<>();
        for (Busy b : events) byDate.computeIfAbsent(b.date(), k -> new ArrayList<>()).add(b);
        String[] window = CalendarSourceRepository.window(userId);
        for (String d : Dates.dateRange(from, to)) {
            if (freeSlots(window, byDate.get(d)).stream().noneMatch(s -> s.minutes() >= 60)) busyDays.merge(Dates.weekdayIndex(d), 1, Integer::sum);
        }
        List<String> full = new ArrayList<>();
        int weeks = Math.max(1, (Dates.diffDays(from, to) + 1) / 7);
        for (Map.Entry<Integer, Integer> e : busyDays.entrySet()) {
            if (e.getValue() * 2 >= weeks) full.add(Constants.weekdayLong(e.getKey()));
        }
        if (!full.isEmpty()) lines.add("An diesen Wochentagen ist der Kalender meist voll (kein Fenster von 60 Minuten): " + String.join(", ", full)
                + ". Lege Einheiten möglichst auf andere Tage.");
        lines.add("Trainingszeiten des Nutzers: zwischen " + window[0] + " und " + window[1] + " Uhr. FitTrack legt danach die genaue Uhrzeit jeder Einheit in ein freies Fenster.");
        return lines;
    }

    /** Wochentage (0 = Mo), an denen in den nächsten vier Wochen meist ein freies Fenster von 60 Minuten ist (für den Plan-Generator). */
    public static ObjectNode weekdayHints(long userId) {
        String today = Dates.todayIso();
        String to = Dates.addDays(today, 27);
        Map<String, List<Busy>> byDate = byDate(userId, today, to);
        String[] window = CalendarSourceRepository.window(userId);
        int[] free = new int[7];
        int[] total = new int[7];
        for (String d : Dates.dateRange(today, to)) {
            int w = Dates.weekdayIndex(d);
            total[w]++;
            if (freeSlots(window, byDate.get(d)).stream().anyMatch(s -> s.minutes() >= 60)) free[w]++;
        }
        ArrayNode days = Json.arr();
        for (int w = 0; w < 7; w++) days.add(Json.obj("weekday", w, "label", WEEKDAYS[w], "freeShare", total[w] == 0 ? 0 : Math.round(free[w] * 100.0 / total[w])));
        ArrayNode sport = Json.arr();
        for (ObjectNode o : recurringSport(events(userId, today, to))) if (o.get("recurring").asBoolean()) sport.add(o);
        return Json.obj("connected", connected(userId), "days", days, "sport", sport);
    }

    /** Für den Datenexport (ohne die Inhalte der Kalender). */
    public static ObjectNode exportData(long userId) {
        ArrayNode sources = Json.arr();
        for (ObjectNode s : CalendarSourceRepository.list(userId)) sources.add(Json.obj("name", s.get("name"), "kind", s.get("kind"), "url", s.get("url")));
        String[] w = CalendarSourceRepository.window(userId);
        return Json.obj("sources", sources, "window", Json.obj("start", w[0], "end", w[1]));
    }
}
