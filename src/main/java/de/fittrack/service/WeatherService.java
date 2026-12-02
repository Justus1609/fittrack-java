package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.config.BuildInfo;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Wetter von Open-Meteo (open-meteo.com): kostenlos, ohne Key, Daten unter CC BY 4.0.
 *
 * - Vorhersage: 16 Tage, Tageswerte (Wettercode, Temperatur, Niederschlag, Wind).
 * - Klima: Tageswerte der letzten drei Jahre (ERA5-Reanalyse), zusammengefasst je Kalenderwoche.
 *   So lässt sich auch für Wochen weit nach der Vorhersage abschätzen, wie oft draußen trainiert werden kann.
 * - Ortssuche: Geocoding-API von Open-Meteo.
 *
 * Datenschutz: Koordinaten gehen auf 0,1° gerundet (rund 10 km) an Open-Meteo, ohne Namen oder Konto.
 * Antworten werden im Speicher gepuffert (Vorhersage 1 Stunde, Klima 7 Tage), damit wenige Anfragen entstehen.
 */
public final class WeatherService {

    private static final Logger LOG = Logger.getLogger(WeatherService.class.getName());
    public static final int FORECAST_DAYS = 16;
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final Duration FORECAST_TTL = Duration.ofHours(1);
    private static final Duration CLIMATE_TTL = Duration.ofDays(7);
    private static final int CLIMATE_YEARS = 3;
    private static final String DAILY = "weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,"
            + "precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max";
    private static final String DAILY_ARCHIVE = "weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,wind_gusts_10m_max";

    private static volatile HttpClient http;
    private static final Map<String, Cached<List<Day>>> FORECASTS = new ConcurrentHashMap<>();
    private static final Map<String, Cached<Now>> NOW = new ConcurrentHashMap<>();
    private static final Duration NOW_TTL = Duration.ofMinutes(15);
    private static final String CURRENT = "temperature_2m,apparent_temperature,weather_code,is_day,wind_speed_10m";
    private static final String HOURLY = "temperature_2m,weather_code,precipitation_probability,is_day";
    private static final Map<String, Cached<Map<Integer, ClimateWeek>>> CLIMATE = new ConcurrentHashMap<>();

    private WeatherService() {
    }

    /** Ort des Nutzers (Koordinaten auf 2 Nachkommastellen gespeichert). */
    public record Place(String name, double lat, double lon) {
        public ObjectNode json() {
            return Json.obj("name", name, "lat", lat, "lon", lon);
        }
    }

    /** Tageswerte; fehlende Werte sind null. precipProb fehlt bei Klimadaten (gemessener Niederschlag). */
    public record Day(String date, int code, Double tMax, Double tMin, Double precipMm, Integer precipProb, Double windKmh, Double gustKmh) {
    }

    /** Bewertung eines Tages für eine Sportart: good, fair (machbar, mit Hinweis) oder bad. */
    public record Assessment(String status, List<String> reasons) {
        public boolean bad() {
            return status.equals("bad");
        }

        public int rank() {
            return switch (status) {
                case "good" -> 0;
                case "fair" -> 1;
                default -> 2;
            };
        }
    }

    /**
     * Klima einer Kalenderwoche: Anteil der Tage, an denen draußen trainiert werden kann (outdoorShare), davon ohne
     * jede Einschränkung (goodShare), mittlere Höchsttemperatur und Anteil der Regentage (ab 1 mm).
     */
    public record ClimateWeek(int week, double outdoorShare, double goodShare, double tMaxAvg, double rainShare, int samples) {
    }

    /** Wetter jetzt und die nächsten Stunden (für das Wetter-Widget oben in der App). */
    public record Now(String time, Double temp, Double feelsLike, int code, boolean isDay, Double windKmh, List<Hour> hours) {
    }

    public record Hour(String time, Double temp, int code, boolean isDay, Integer precipProb) {
    }

    private record Cached<T>(T value, Instant at) {
    }

    // ------------------------------------------------------------------ Bewertung

    private static double nz(Double v) {
        return v == null ? 0 : v;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) || v >= 10 ? String.valueOf(Math.round(v)) : String.format(Locale.GERMANY, "%.1f", v);
    }

    /**
     * Ist der Tag für eine Einheit draußen geeignet? Radfahren ist strenger (Nässe, Wind, Glätte),
     * Laufen und Gehen vertragen mehr. Der schwerste Grund steht vorne.
     */
    public static Assessment assess(Day d, String sport) {
        boolean bike = "bike".equals(sport) || "brick".equals(sport);
        List<String> bad = new ArrayList<>();
        List<String> fair = new ArrayList<>();
        int c = d.code();
        if (c >= 95) bad.add("Gewitter");
        if (c == 56 || c == 57 || c == 66 || c == 67) bad.add("Eisregen und Glätte");
        boolean snow = (c >= 71 && c <= 77) || c == 85 || c == 86;
        if (snow) {
            if (bike) bad.add("Schnee");
            else if (c == 75 || c == 86) bad.add("starker Schneefall");
            else fair.add("Schnee");
        }
        double rain = nz(d.precipMm());
        int prob = d.precipProb() == null ? 100 : d.precipProb();
        if (!snow) {
            if (rain >= (bike ? 4 : 8) && prob >= 50) bad.add("Regen (" + fmt(rain) + " mm)");
            else if (rain >= (bike ? 1 : 2) && prob >= 40) fair.add("Schauer möglich (" + fmt(rain) + " mm)");
        }
        double gust = nz(d.gustKmh());
        if (gust >= (bike ? 50 : 65)) bad.add("Sturmböen bis " + Math.round(gust) + " km/h");
        else if (gust >= (bike ? 35 : 45)) fair.add("windig (Böen bis " + Math.round(gust) + " km/h)");
        if (d.tMax() != null) {
            double t = d.tMax();
            if (t >= 32) bad.add("Hitze bis " + Math.round(t) + " °C");
            else if (t >= 28) fair.add("warm (" + Math.round(t) + " °C), früh oder abends trainieren");
            if (t <= -8) bad.add("strenger Frost (" + Math.round(t) + " °C)");
            else if (bike && d.tMin() != null && d.tMin() <= -1) fair.add("Glättegefahr (bis " + Math.round(d.tMin()) + " °C)");
            else if (t <= 0) fair.add("Frost (" + Math.round(t) + " °C)");
        }
        List<String> reasons = new ArrayList<>(bad);
        reasons.addAll(fair);
        return new Assessment(!bad.isEmpty() ? "bad" : !fair.isEmpty() ? "fair" : "good", reasons);
    }

    /** Wettercode (WMO) → kurze Beschreibung. */
    public static String label(int code) {
        if (code == 0) return "Klar";
        if (code == 1) return "Überwiegend klar";
        if (code == 2) return "Teils bewölkt";
        if (code == 3) return "Bedeckt";
        if (code == 45 || code == 48) return "Nebel";
        if (code >= 51 && code <= 57) return "Nieselregen";
        if (code >= 61 && code <= 67) return code >= 66 ? "Eisregen" : "Regen";
        if (code >= 71 && code <= 77) return "Schnee";
        if (code >= 80 && code <= 82) return "Regenschauer";
        if (code == 85 || code == 86) return "Schneeschauer";
        if (code >= 95) return "Gewitter";
        return "Wechselhaft";
    }

    /** Wie icon(code), nachts mit Mond statt Sonne. */
    public static String icon(int code, boolean isDay) {
        if (!isDay && code <= 1) return "moon";
        if (!isDay && code == 2) return "cloud-moon";
        return icon(code);
    }

    /** Wettercode → Name des Symbols im Frontend. */
    public static String icon(int code) {
        if (code <= 1) return "sun";
        if (code == 2) return "cloud-sun";
        if (code == 3) return "cloud";
        if (code == 45 || code == 48) return "cloud-fog";
        if (code >= 51 && code <= 57) return "cloud-drizzle";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "cloud-snow";
        if (code >= 95) return "cloud-lightning";
        return "cloud-rain";
    }

    /** Tag mit Bewertung als JSON für Oberfläche und Plan. */
    public static ObjectNode dayJson(Day d, Assessment a) {
        return Json.obj(
                "date", d.date(),
                "status", a.status(),
                "reasons", Json.arr(a.reasons()),
                "code", d.code(),
                "label", label(d.code()),
                "icon", icon(d.code()),
                "tMax", d.tMax() == null ? null : Math.round(d.tMax()),
                "tMin", d.tMin() == null ? null : Math.round(d.tMin()),
                "precipMm", d.precipMm() == null ? null : Math.round(d.precipMm() * 10) / 10.0,
                "precipProb", d.precipProb(),
                "gustKmh", d.gustKmh() == null ? null : Math.round(d.gustKmh()));
    }

    // ------------------------------------------------------------------ Open-Meteo

    private static HttpClient client() {
        HttpClient c = http;
        if (c == null) {
            synchronized (WeatherService.class) {
                if (http == null) http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build();
                c = http;
            }
        }
        return c;
    }

    /** Beim Herunterfahren der Anwendung: Client freigeben. */
    public static synchronized void shutdown() {
        de.fittrack.lib.HttpClients.close(http);
        http = null;
    }

    /** Nur für Tests: Puffer leeren. */
    public static void clearCache() {
        NOW.clear();
        FORECASTS.clear();
        CLIMATE.clear();
    }

    public static boolean enabled() {
        return AppConfig.get().weather.enabled;
    }

    private static String url(String host, String path) {
        String base = AppConfig.get().weather.baseUrl;
        return (base != null ? base : "https://" + host) + path;
    }

    private static String coord(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String key(double lat, double lon) {
        return coord(lat) + "," + coord(lon);
    }

    private static JsonNode fetch(String url) {
        if (!enabled()) throw new HttpError(503, "Die Wetterabfrage ist auf diesem Server ausgeschaltet.");
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("User-Agent", "FitTrack/" + BuildInfo.VERSION)
                .GET().build();
        HttpResponse<String> res;
        try {
            res = client().send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new HttpError(502, "Der Wetterdienst ist gerade nicht erreichbar.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HttpError(502, "Der Wetterdienst ist gerade nicht erreichbar.");
        }
        if (res.statusCode() == 429) throw new HttpError(429, "Der Wetterdienst bremst gerade (zu viele Anfragen). Bitte später noch einmal.");
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            LOG.warning("[Wetter] " + url.replaceAll("latitude=[^&]*&longitude=[^&]*", "…") + " → HTTP " + res.statusCode());
            throw new HttpError(502, "Der Wetterdienst ist gerade nicht erreichbar.");
        }
        try {
            return Json.parse(res.body());
        } catch (IllegalArgumentException e) {
            throw new HttpError(502, "Der Wetterdienst hat eine ungültige Antwort geliefert.");
        }
    }

    private static Double dbl(JsonNode arr, int i) {
        JsonNode v = arr == null ? null : arr.get(i);
        return v == null || !v.isNumber() ? null : v.asDouble();
    }

    /** Tageswerte aus der Antwort ({ daily: { time: [...], weather_code: [...], ... } }). */
    static List<Day> parseDaily(JsonNode body) {
        JsonNode daily = body.path("daily");
        JsonNode time = daily.get("time");
        List<Day> days = new ArrayList<>();
        if (time == null || !time.isArray()) return days;
        for (int i = 0; i < time.size(); i++) {
            Double code = dbl(daily.get("weather_code"), i);
            if (code == null) continue; // ohne Wettercode keine Bewertung (z. B. noch nicht vorhandene Klimatage)
            Double prob = dbl(daily.get("precipitation_probability_max"), i);
            days.add(new Day(time.get(i).asText(), code.intValue(), dbl(daily.get("temperature_2m_max"), i), dbl(daily.get("temperature_2m_min"), i),
                    dbl(daily.get("precipitation_sum"), i), prob == null ? null : prob.intValue(), dbl(daily.get("wind_speed_10m_max"), i),
                    dbl(daily.get("wind_gusts_10m_max"), i)));
        }
        return days;
    }

    /** Aktuelles Wetter und die nächsten 24 Stunden (Zeitzone des Ortes), 15 Minuten zwischengespeichert. */
    public static Now now(double lat, double lon) {
        String key = key(lat, lon);
        Cached<Now> cached = NOW.get(key);
        if (cached != null && cached.at().plus(NOW_TTL).isAfter(Instant.now())) return cached.value();
        JsonNode body = fetch(url("api.open-meteo.com", "/v1/forecast?latitude=" + coord(lat) + "&longitude=" + coord(lon)
                + "&current=" + CURRENT + "&hourly=" + HOURLY + "&forecast_hours=25&timezone=auto"));
        Now now = parseNow(body);
        NOW.put(key, new Cached<>(now, Instant.now()));
        return now;
    }

    static Now parseNow(JsonNode body) {
        JsonNode c = body.path("current");
        if (!c.path("weather_code").isNumber()) throw new HttpError(502, "Der Wetterdienst hat keine aktuellen Werte geliefert.");
        List<Hour> hours = new ArrayList<>();
        JsonNode h = body.path("hourly");
        JsonNode time = h.get("time");
        String currentHour = c.path("time").asText("").length() >= 13 ? c.path("time").asText().substring(0, 13) : "";
        if (time != null && time.isArray()) {
            for (int i = 0; i < time.size(); i++) {
                String t = time.get(i).asText();
                // erst ab der nächsten vollen Stunde
                if (t.length() < 13 || t.substring(0, 13).compareTo(currentHour) <= 0) continue;
                Double code = dbl(h.get("weather_code"), i);
                if (code == null) continue;
                Double prob = dbl(h.get("precipitation_probability"), i);
                Double day = dbl(h.get("is_day"), i);
                hours.add(new Hour(t.substring(11, 16), dbl(h.get("temperature_2m"), i), code.intValue(), day == null || day > 0,
                        prob == null ? null : prob.intValue()));
            }
        }
        return new Now(c.path("time").asText(null), dbl(c, "temperature_2m"), dbl(c, "apparent_temperature"), c.get("weather_code").asInt(),
                c.path("is_day").asInt(1) == 1, dbl(c, "wind_speed_10m"), List.copyOf(hours));
    }

    private static Double dbl(JsonNode obj, String field) {
        JsonNode v = obj.get(field);
        return v == null || !v.isNumber() ? null : v.asDouble();
    }

    /** JSON für das Widget: jetzt, alle drei Stunden bis morgen, sieben Tage (bewertet fürs Laufen draußen). */
    public static ObjectNode nowJson(Place place, Now now, List<Day> days) {
        ArrayNode hours = Json.arr();
        for (int i = 0; i < now.hours().size() && hours.size() < 8; i += 3) {
            Hour hr = now.hours().get(i);
            hours.add(Json.obj("time", hr.time(), "temp", hr.temp() == null ? null : Math.round(hr.temp()), "icon", icon(hr.code(), hr.isDay()),
                    "label", label(hr.code()), "precipProb", hr.precipProb()));
        }
        ArrayNode week = Json.arr();
        for (Day d : days) if (week.size() < 7) week.add(dayJson(d, assess(d, "run")));
        return Json.obj(
                "location", place.json(),
                "current", Json.obj("temp", now.temp() == null ? null : Math.round(now.temp()),
                        "feelsLike", now.feelsLike() == null ? null : Math.round(now.feelsLike()),
                        "code", now.code(), "label", label(now.code()), "icon", icon(now.code(), now.isDay()),
                        "windKmh", now.windKmh() == null ? null : Math.round(now.windKmh()), "time", now.time()),
                "hours", hours,
                "days", week,
                "source", "Open-Meteo.com (CC BY 4.0)");
    }

    /** Vorhersage der nächsten 16 Tage (ab heute, Zeitzone des Ortes). */
    public static List<Day> forecast(double lat, double lon) {
        String key = key(lat, lon);
        Cached<List<Day>> cached = FORECASTS.get(key);
        if (cached != null && cached.at().plus(FORECAST_TTL).isAfter(Instant.now())) return cached.value();
        JsonNode body = fetch(url("api.open-meteo.com", "/v1/forecast?latitude=" + coord(lat) + "&longitude=" + coord(lon)
                + "&daily=" + DAILY + "&timezone=auto&forecast_days=" + FORECAST_DAYS));
        List<Day> days = List.copyOf(parseDaily(body));
        FORECASTS.put(key, new Cached<>(days, Instant.now()));
        return days;
    }

    /** ISO-Kalenderwoche (1–53) eines Datums. */
    public static int isoWeek(String date) {
        return LocalDate.parse(date).get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
    }

    /** Klima je Kalenderwoche aus den letzten drei vollen Jahren. */
    public static Map<Integer, ClimateWeek> climate(double lat, double lon) {
        String key = key(lat, lon);
        Cached<Map<Integer, ClimateWeek>> cached = CLIMATE.get(key);
        if (cached != null && cached.at().plus(CLIMATE_TTL).isAfter(Instant.now())) return cached.value();
        int lastYear = LocalDate.now().getYear() - 1;
        JsonNode body = fetch(url("archive-api.open-meteo.com", "/v1/archive?latitude=" + coord(lat) + "&longitude=" + coord(lon)
                + "&start_date=" + (lastYear - CLIMATE_YEARS + 1) + "-01-01&end_date=" + lastYear + "-12-31"
                + "&daily=" + DAILY_ARCHIVE + "&timezone=auto"));
        Map<Integer, ClimateWeek> weeks = summarize(parseDaily(body));
        CLIMATE.put(key, new Cached<>(weeks, Instant.now()));
        return weeks;
    }

    /** Fasst Tageswerte je Kalenderwoche zusammen (Bewertung wie beim Laufen). */
    static Map<Integer, ClimateWeek> summarize(List<Day> days) {
        Map<Integer, double[]> acc = new HashMap<>(); // [Tage, draußen möglich, Summe tMax, Tage mit tMax, Regentage, gut]
        for (Day d : days) {
            double[] a = acc.computeIfAbsent(isoWeek(d.date()), w -> new double[6]);
            a[0]++;
            Assessment assessment = assess(d, "run");
            if (!assessment.bad()) a[1]++;
            if (assessment.status().equals("good")) a[5]++;
            if (d.tMax() != null) {
                a[2] += d.tMax();
                a[3]++;
            }
            if (nz(d.precipMm()) >= 1) a[4]++;
        }
        Map<Integer, ClimateWeek> out = new HashMap<>();
        acc.forEach((w, a) -> out.put(w, new ClimateWeek(w, a[1] / a[0], a[5] / a[0], a[3] == 0 ? 0 : a[2] / a[3], a[4] / a[0], (int) a[0])));
        return Map.copyOf(out);
    }

    /** Klima für die Woche, die am Montag weekStart beginnt (Woche 53 fällt auf 52 zurück, wenn sie fehlt). */
    public static ClimateWeek climateFor(Map<Integer, ClimateWeek> climate, String weekStart) {
        int week = isoWeek(weekStart);
        ClimateWeek c = climate.get(week);
        return c != null ? c : climate.get(Math.min(52, week));
    }

    /** Ortssuche: bis zu 6 Treffer { name, region, country, lat, lon, label }. */
    public static ArrayNode searchPlaces(String query) {
        JsonNode body = fetch(url("geocoding-api.open-meteo.com", "/v1/search?name=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&count=6&language=de&format=json"));
        ArrayNode out = Json.arr();
        for (JsonNode r : Json.arrOrEmpty(body, "results")) {
            if (!r.path("latitude").isNumber() || !r.path("longitude").isNumber()) continue;
            String name = Json.str(r, "name");
            String region = Json.str(r, "admin1");
            String country = Json.str(r, "country");
            List<String> parts = new ArrayList<>(List.of(name));
            if (region != null && !region.equals(name)) parts.add(region);
            if (country != null) parts.add(country);
            out.add(Json.obj("name", name, "region", region, "country", country,
                    "lat", Math.round(r.get("latitude").asDouble() * 100) / 100.0,
                    "lon", Math.round(r.get("longitude").asDouble() * 100) / 100.0,
                    "label", String.join(", ", parts)));
        }
        return out;
    }
}
