package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.TelegramRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.WeatherService.Assessment;
import de.fittrack.service.WeatherService.ClimateWeek;
import de.fittrack.service.WeatherService.Day;
import de.fittrack.service.WeatherService.Place;
import de.fittrack.service.telegram.TelegramClient;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Trainingsplan und Wetter: Wo trainiert wird (drinnen, draußen, beides) und was das Wetter daraus macht.
 *
 * Der Zeithorizont ist das Problem: Eine Vorhersage gibt es nur für 16 Tage, ein Ziel kann ein halbes Jahr
 * entfernt sein. Deshalb drei Stufen:
 *  1. Nächste 7 Tage: FitTrack passt den Plan an. „Drinnen & draußen“ → bei schlechtem Wetter drinnen
 *     (Laufband, Rolle); „nur draußen“ → Einheit auf einen besseren freien Tag derselben Woche verschieben.
 *  2. Tag 8–16: nur Anzeige als Tendenz. So weit voraus ist die Vorhersage zu unsicher, um umzuplanen;
 *     die Tage rücken mit jeder Prüfung in Stufe 1.
 *  3. Danach: Erfahrungswerte (Klima der letzten drei Jahre je Kalenderwoche), z. B. „im Januar an rund
 *     4 von 7 Tagen draußen möglich“. Die KI bekommt sie beim Erstellen des Plans, der Nutzer sieht sie je Woche.
 *
 * Geprüft wird beim Erstellen und Neuplanen, auf Knopfdruck und automatisch alle paar Stunden
 * (siehe AppLifecycleListener). Erledigte, ausgelassene und von Hand verschobene Einheiten bleiben, wie sie sind;
 * Wettkämpfe werden nie verschoben.
 */
public final class PlanWeatherService {

    private static final Logger LOG = Logger.getLogger(PlanWeatherService.class.getName());

    /** Sportarten, die draußen stattfinden können (Schwimmen gilt als Hallenbad, Kraft und Mobilität drinnen). */
    public static final List<String> OUTDOOR_SPORTS = List.of("run", "bike", "walk", "brick");
    /** So viele Tage ab heute passt FitTrack automatisch an; danach nur Tendenz. */
    public static final int ADJUST_DAYS = 7;
    private static final int MAX_LOG = 12;

    private PlanWeatherService() {
    }

    /** Was drinnen statt draußen gemacht wird. */
    public static String indoorLabel(String sport) {
        return switch (sport) {
            case "run" -> "Laufband";
            case "bike" -> "Rolle oder Spinning";
            case "walk" -> "Laufband mit Steigung";
            case "brick" -> "Rolle und Laufband";
            default -> "drinnen";
        };
    }

    // ------------------------------------------------------------------ Ort des Nutzers

    /** Gespeicherter Ort (verschlüsselt im Profil, Schlüssel "location") oder null. */
    public static Place location(User user) {
        JsonNode l = user.profile().get("location");
        if (l == null || !l.path("lat").isNumber() || !l.path("lon").isNumber()) return null;
        return new Place(Json.str(l, "name"), l.get("lat").asDouble(), l.get("lon").asDouble());
    }

    /** Prüft einen Ort { name, lat, lon }. Koordinaten werden auf 2 Nachkommastellen (rund 1 km) gerundet. */
    public static Place parsePlace(JsonNode body) {
        if (body == null || !body.isObject()) throw HttpError.badRequest("Ort fehlt.");
        String name = Validate.text(body.get("name"), "Ort").length(1, 80).get();
        double lat = Validate.num(body.get("lat"), "Breitengrad").between(-90, 90).get();
        double lon = Validate.num(body.get("lon"), "Längengrad").between(-180, 180).get();
        return new Place(name, Math.round(lat * 100) / 100.0, Math.round(lon * 100) / 100.0);
    }

    public static Place saveLocation(long userId, Place place) {
        User user = UserRepository.findById(userId);
        ObjectNode profile = user.profile().deepCopy();
        profile.set("location", place.json());
        UserRepository.updateProfile(userId, profile);
        return place;
    }

    public static void clearLocation(long userId) {
        User user = UserRepository.findById(userId);
        ObjectNode profile = user.profile().deepCopy();
        profile.remove("location");
        UserRepository.updateProfile(userId, profile);
    }

    // ------------------------------------------------------------------ Beim Erstellen

    /** Ort für neue Einheiten: drinnen nur bei „nur drinnen“, sonst zunächst draußen. */
    public static String initialPlace(String environment, String sport) {
        if (environment == null || !OUTDOOR_SPORTS.contains(sport)) return null;
        return environment.equals("indoor") ? "indoor" : "outdoor";
    }

    /** Erfahrungswerte für die Wochen eines Plans: [{ week, from, outdoorShare, tMaxAvg, rainShare }] oder null. */
    public static ArrayNode climateWeeks(Place place, String planStart, int weeks) {
        if (place == null || !WeatherService.enabled()) return null;
        Map<Integer, ClimateWeek> climate;
        try {
            climate = WeatherService.climate(place.lat(), place.lon());
        } catch (RuntimeException e) {
            LOG.info("[Wetter] Klimawerte nicht verfügbar: " + e.getMessage());
            return null;
        }
        if (climate.isEmpty()) return null;
        ArrayNode out = Json.arr();
        for (int w = 0; w < weeks; w++) {
            String from = Dates.addDays(planStart, w * 7L);
            ClimateWeek c = WeatherService.climateFor(climate, from);
            if (c == null) continue;
            out.add(Json.obj("week", w + 1, "from", from, "outdoorShare", Math.round(c.outdoorShare() * 100) / 100.0,
                    "goodShare", Math.round(c.goodShare() * 100) / 100.0,
                    "tMaxAvg", Math.round(c.tMaxAvg()), "rainShare", Math.round(c.rainShare() * 100) / 100.0));
        }
        return out;
    }

    /** Hinweis für „nur draußen“, wenn viele Wochen erfahrungsgemäß oft schlechtes Wetter haben. */
    public static String climateHint(String environment, ArrayNode climate) {
        if (climate == null || climate.isEmpty() || !"outdoor".equals(environment)) return null;
        int poor = 0;
        for (JsonNode c : climate) if (c.get("outdoorShare").asDouble() < 0.6) poor++;
        if (poor == 0) return null;
        return "In " + poor + " von " + climate.size() + " Wochen ist draußen erfahrungsgemäß an weniger als 4 von 7 Tagen gutes Trainingswetter. "
                + "FitTrack verschiebt Einheiten dann innerhalb der Woche. Mit „Drinnen & draußen“ hast du mehr Spielraum (Laufband, Rolle).";
    }

    /** Zeilen für den KI-Prompt: Trainingsort und Erfahrungswerte je Monat. */
    public static List<String> promptLines(String environment, ArrayNode climate) {
        List<String> lines = new ArrayList<>();
        if (environment == null) return lines;
        switch (environment) {
            case "indoor" -> lines.add("Trainingsort: nur drinnen (Laufband, Rad-Rolle, Hallenbad). Plane Einheiten, die dort gut machbar sind; "
                    + "lange Ausdauereinheiten lieber abwechslungsreich (Steigungen, Tempowechsel) statt sehr lang und gleichförmig.");
            case "outdoor" -> lines.add("Trainingsort: nur draußen. Bei schlechtem Wetter verschiebt FitTrack Lauf- und Radeinheiten auf einen "
                    + "freien Tag derselben Woche; vermeide deshalb, harte Einheiten direkt neben Ruhetage zu legen, die als Ausweichtag gebraucht werden.");
            default -> lines.add("Trainingsort: drinnen und draußen. Bei schlechtem Wetter wechselt FitTrack Lauf- und Radeinheiten nach drinnen "
                    + "(Laufband, Rolle); plane die Einheiten so, dass sie auch dort funktionieren.");
        }
        if (climate != null && !climate.isEmpty() && !environment.equals("indoor")) {
            Map<String, double[]> months = new java.util.LinkedHashMap<>();
            for (JsonNode c : climate) {
                String month = MONTHS[Integer.parseInt(c.get("from").asText().substring(5, 7)) - 1];
                double[] a = months.computeIfAbsent(month, m -> new double[3]);
                a[0] += c.get("outdoorShare").asDouble();
                a[1] += c.get("tMaxAvg").asDouble();
                a[2]++;
            }
            List<String> parts = new ArrayList<>();
            months.forEach((m, a) -> parts.add(m + " " + Math.round(a[0] / a[2] * 100) + " % (Ø " + Math.round(a[1] / a[2]) + " °C)"));
            lines.add("Erfahrungswerte am Wohnort, Anteil der Tage mit Wetter für draußen: " + String.join(", ", parts) + ".");
        }
        return lines;
    }

    private static final String[] MONTHS = {"Jan", "Feb", "Mär", "Apr", "Mai", "Jun", "Jul", "Aug", "Sep", "Okt", "Nov", "Dez"};

    // ------------------------------------------------------------------ Prüfen und anpassen

    /** Eine Änderung durch das Wetter (für Anzeige, Verlauf und Telegram). */
    public record Change(long sessionId, String title, String type, String from, String to, String reason) {
        ObjectNode json(String at) {
            return Json.obj("sessionId", sessionId, "title", title, "type", type, "from", from, "to", to, "reason", reason, "at", at);
        }

        public String text() {
            return switch (type) {
                case "moved" -> title + ": wegen " + reason + " von " + weekdayDate(from) + " auf " + weekdayDate(to) + " verschoben";
                case "indoor" -> title + " am " + weekdayDate(from) + ": wegen " + reason + " drinnen (" + to + ")";
                default -> title + " am " + weekdayDate(from) + ": wieder draußen";
            };
        }
    }

    static String weekdayDate(String date) {
        return Constants.WEEKDAYS.get(Dates.weekdayIndex(date)).asText() + " " + Integer.parseInt(date.substring(8)) + "." + Integer.parseInt(date.substring(5, 7)) + ".";
    }

    private static boolean hardOrKey(JsonNode s) {
        return Json.truthy(s.get("key")) || "hart".equals(Json.str(s, "intensity"));
    }

    private static boolean isRace(JsonNode s) {
        return "race".equals(Json.str(s, "type")) || "wettkampf".equals(Json.str(s, "intensity"));
    }

    /**
     * Bester freier Tag derselben Woche (Montag–Sonntag) mit besserem Wetter, oder null.
     * Frei = keine andere (nicht ausgelassene) Einheit; harte oder lange Einheiten nicht neben eine andere harte;
     * nicht am Wettkampftag und am Tag davor; innerhalb des Plans und der Vorhersage.
     */
    static String betterDay(ObjectNode session, Assessment current, List<ObjectNode> sessions, Map<String, Day> forecast, JsonNode plan,
                            String today) {
        String date = Json.str(session, "date");
        String sport = Json.str(session, "sport");
        String weekStart = Dates.addDays(date, -Dates.weekdayIndex(date));
        String event = Json.str(plan, "eventDate");
        long id = session.get("id").asLong();
        Map<String, List<ObjectNode>> byDate = new HashMap<>();
        for (ObjectNode s : sessions) {
            if (s.get("id").asLong() == id || "skipped".equals(Json.str(s, "status"))) continue;
            byDate.computeIfAbsent(Json.str(s, "date"), d -> new ArrayList<>()).add(s);
        }
        record Candidate(String date, int rank, int distance) {
        }
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            String d = Dates.addDays(weekStart, i);
            if (d.equals(date) || d.compareTo(today) < 0 || d.compareTo(Json.str(plan, "startDate")) < 0 || d.compareTo(Json.str(plan, "endDate")) > 0) continue;
            if (event != null && (d.equals(event) || d.equals(Dates.addDays(event, -1)))) continue;
            if (byDate.containsKey(d)) continue;
            if (hardOrKey(session)) {
                boolean neighbourHard = false;
                for (String n : List.of(Dates.addDays(d, -1), Dates.addDays(d, 1))) {
                    for (ObjectNode o : byDate.getOrDefault(n, List.of())) neighbourHard |= hardOrKey(o);
                }
                if (neighbourHard) continue;
            }
            Day day = forecast.get(d);
            if (day == null) continue;
            Assessment a = WeatherService.assess(day, sport);
            if (a.rank() >= current.rank()) continue;
            candidates.add(new Candidate(d, a.rank(), Math.abs(Dates.diffDays(date, d))));
        }
        // Bestes Wetter, dann möglichst nah; bei Gleichstand lieber später als früher
        candidates.sort(Comparator.comparingInt(Candidate::rank).thenComparingInt(Candidate::distance)
                .thenComparing(Candidate::date, Comparator.reverseOrder()));
        return candidates.isEmpty() ? null : candidates.get(0).date();
    }

    /** Ergebnis einer Prüfung. */
    public record Result(ObjectNode weather, List<Change> changes) {
    }

    /**
     * Prüft einen Plan gegen die Vorhersage und passt die nächsten 7 Tage an. Speichert die Vorhersage
     * (16 Tage) und die Erfahrungswerte im Plan. Ohne Ort, ohne Wetter-Einstellung oder bei „nur drinnen“
     * passiert nichts (Ergebnis null).
     */
    public static Result refresh(long userId, long planId, String today) {
        ObjectNode plan = PlanRepository.getPlan(userId, planId);
        if (plan == null) throw HttpError.notFound("Plan nicht gefunden.");
        String environment = Json.str(plan.path("params"), "environment");
        if (environment == null || environment.equals("indoor")) return null;
        User user = UserRepository.findById(userId);
        Place place = location(user);
        String now = Dates.nowIso();
        ObjectNode weather = plan.has("weather") && plan.get("weather").isObject() ? ((ObjectNode) plan.get("weather")).deepCopy() : Json.obj();
        weather.put("checkedAt", now);
        weather.put("environment", environment);
        if (place == null) {
            weather.put("status", "no-location");
            weather.put("message", "Kein Ort hinterlegt: Ohne Ort kann FitTrack das Wetter nicht prüfen.");
            PlanRepository.updatePlan(userId, planId, null, Json.obj("weather", weather));
            return new Result(weather, List.of());
        }
        weather.put("location", place.name());
        if (!WeatherService.enabled()) {
            weather.put("status", "disabled");
            weather.put("message", "Die Wetterabfrage ist auf diesem Server ausgeschaltet.");
            PlanRepository.updatePlan(userId, planId, null, Json.obj("weather", weather));
            return new Result(weather, List.of());
        }
        List<Day> days;
        try {
            days = WeatherService.forecast(place.lat(), place.lon());
        } catch (HttpError e) {
            weather.put("status", "error");
            weather.put("message", e.getMessage());
            PlanRepository.updatePlan(userId, planId, null, Json.obj("weather", weather));
            return new Result(weather, List.of());
        }
        if (!weather.has("climate") || weather.get("climate").isNull()) {
            int weeks = Math.floorDiv(Dates.diffDays(Json.str(plan, "startDate"), Json.str(plan, "endDate")), 7) + 1;
            ArrayNode climate = climateWeeks(place, Dates.addDays(Json.str(plan, "startDate"), -Dates.weekdayIndex(Json.str(plan, "startDate"))), weeks);
            weather.set("climate", climate);
            weather.put("climateHint", climateHint(environment, climate));
        }

        Map<String, Day> forecast = new HashMap<>();
        for (Day d : days) forecast.put(d.date(), d);
        String adjustUntil = Dates.addDays(today, ADJUST_DAYS - 1);
        List<ObjectNode> sessions = new ArrayList<>();
        for (JsonNode s : plan.get("sessions")) sessions.add(((ObjectNode) s).deepCopy());
        sessions.sort(Comparator.comparing(s -> Json.str(s, "date")));
        List<Change> changes = new ArrayList<>();

        for (ObjectNode s : sessions) {
            String sport = Json.str(s, "sport");
            String date = Json.str(s, "date");
            if (!OUTDOOR_SPORTS.contains(sport) || date.compareTo(today) < 0) continue;
            Day day = forecast.get(date);
            if (day == null) continue;
            Assessment a = WeatherService.assess(day, sport);
            ObjectNode patch = Json.obj("weather", WeatherService.dayJson(day, a));
            boolean adjustable = "planned".equals(Json.str(s, "status")) && !isRace(s) && date.compareTo(adjustUntil) <= 0
                    && !Json.truthy(s.get("weatherLocked"));
            String place0 = Json.str(s, "place");
            String reason = a.reasons().isEmpty() ? null : a.reasons().get(0);
            if (adjustable && environment.equals("both")) {
                if (a.bad() && !"indoor".equals(place0)) {
                    patch.put("place", "indoor");
                    patch.put("placeAuto", true);
                    patch.put("weatherNote", "Wegen " + reason + " drinnen: " + indoorLabel(sport));
                    changes.add(new Change(s.get("id").asLong(), Json.str(s, "title"), "indoor", date, indoorLabel(sport), reason));
                } else if (!a.bad() && "indoor".equals(place0) && Json.truthy(s.get("placeAuto"))) {
                    patch.put("place", "outdoor");
                    patch.put("placeAuto", false);
                    patch.putNull("weatherNote");
                    changes.add(new Change(s.get("id").asLong(), Json.str(s, "title"), "outdoor", date, null, null));
                }
            } else if (adjustable && environment.equals("outdoor")) {
                if (a.bad()) {
                    String target = betterDay(s, a, sessions, forecast, plan, today);
                    if (target != null) {
                        Assessment better = WeatherService.assess(forecast.get(target), sport);
                        patch.put("date", target);
                        patch.set("weather", WeatherService.dayJson(forecast.get(target), better));
                        patch.set("weatherMove", Json.obj("from", date, "reason", reason, "at", now));
                        patch.put("weatherNote", "Wegen " + reason + " von " + weekdayDate(date) + " verschoben");
                        changes.add(new Change(s.get("id").asLong(), Json.str(s, "title"), "moved", date, target, reason));
                        s.put("date", target); // folgende Einheiten sehen den Tag als belegt
                    } else {
                        patch.put("weatherNote", "Schlechtes Wetter (" + reason + ") und kein besserer freier Tag in dieser Woche. "
                                + "Bei Bedarf kürzen oder drinnen ausweichen.");
                    }
                } else if (Json.truthy(s.get("weatherNote")) && !Json.truthy(s.get("weatherMove"))) {
                    patch.putNull("weatherNote");
                }
            }
            PlanRepository.updateSession(userId, s.get("id").asLong(), patch);
        }

        ArrayNode dayList = Json.arr();
        String mainSport = mainSport(plan);
        for (Day d : days) dayList.add(WeatherService.dayJson(d, WeatherService.assess(d, mainSport)));
        weather.put("status", "ok");
        weather.remove("message");
        weather.set("days", dayList);
        weather.put("sport", mainSport);
        weather.put("adjustUntil", adjustUntil);
        ArrayNode log = Json.arr();
        for (Change c : changes) log.add(c.json(now));
        for (JsonNode old : Json.arrOrEmpty(weather, "log")) if (log.size() < MAX_LOG) log.add(old);
        weather.set("log", log);
        PlanRepository.updatePlan(userId, planId, null, Json.obj("weather", weather));
        return new Result(weather, changes);
    }

    /** Sportart, nach der die Tagesübersicht bewertet wird (häufigste Outdoor-Sportart des Plans). */
    static String mainSport(JsonNode plan) {
        Map<String, Integer> count = new HashMap<>();
        for (JsonNode s : Json.arrOrEmpty(plan, "sessions")) {
            String sport = Json.str(s, "sport");
            if (OUTDOOR_SPORTS.contains(sport)) count.merge(sport, 1, Integer::sum);
        }
        return count.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("run");
    }

    /** Wie refresh, aber Fehler werden nur protokolliert (für Erstellen, Neuplanen und den Hintergrundlauf). */
    public static Result refreshQuietly(long userId, long planId, String today) {
        try {
            return refresh(userId, planId, today);
        } catch (RuntimeException e) {
            LOG.warning("[Wetter] Plan " + planId + " konnte nicht geprüft werden: " + e.getMessage());
            return null;
        }
    }

    /**
     * Hintergrundlauf: alle aktiven Pläne mit „draußen“ oder „beides“ prüfen. Gibt es Änderungen,
     * bekommt der Nutzer eine Telegram-Nachricht (wenn verbunden und eingeschaltet).
     */
    public static void refreshAll() {
        if (!WeatherService.enabled()) return;
        String today = Dates.todayIso();
        for (User user : UserRepository.listUsers()) {
            if (location(user) == null) continue;
            for (ObjectNode p : PlanRepository.listPlans(user.id())) {
                if (!"active".equals(Json.str(p, "status")) || Json.str(p, "endDate").compareTo(today) < 0) continue;
                String env = Json.str(p.path("params"), "environment");
                if (env == null || env.equals("indoor")) continue;
                Result r = refreshQuietly(user.id(), p.get("id").asLong(), today);
                if (r != null && !r.changes().isEmpty()) notify(user.id(), Json.str(p, "title"), r.changes());
            }
        }
    }

    private static void notify(long userId, String planTitle, List<Change> changes) {
        if (!AppConfig.get().telegram.configured) return;
        TelegramRepository.Settings settings = TelegramRepository.find(userId);
        if (settings == null || !settings.connected() || !settings.enabled()) return;
        StringBuilder sb = new StringBuilder("🌦 <b>Wetter-Anpassung</b> in „").append(escape(planTitle)).append("“\n");
        for (Change c : changes) sb.append("• ").append(escape(c.text())).append('\n');
        try {
            TelegramClient.sendMessage(settings.chatId(), sb.toString().trim());
        } catch (RuntimeException e) {
            LOG.info("[Wetter] Telegram-Hinweis nicht gesendet: " + e.getMessage());
        }
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
