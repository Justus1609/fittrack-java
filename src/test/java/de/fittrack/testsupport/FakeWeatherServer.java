package de.fittrack.testsupport;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Nachgebautes Open-Meteo für Tests (Vorhersage, Klima-Archiv, Ortssuche). Es geht keine Anfrage nach außen.
 *
 * - Vorhersage: 16 Tage ab heute, standardmäßig gutes Wetter; einzelne Tage lassen sich setzen.
 * - Archiv: drei Jahre; im Dezember, Januar und Februar regnet es an ungeraden Tagen kräftig (≈ 50 % draußen möglich).
 * - Ortssuche: liefert immer Berlin.
 */
public final class FakeWeatherServer {

    /** Ein Tag der Vorhersage. */
    public record Weather(int code, double tMax, double tMin, double precipMm, int precipProb, double gustKmh) {
    }

    public static final Weather GOOD = new Weather(1, 16, 7, 0, 5, 18);
    public static final Weather STORM = new Weather(95, 22, 14, 18, 90, 70);
    public static final Weather RAIN = new Weather(63, 9, 5, 14, 90, 30);

    public final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Weather> days = new ConcurrentHashMap<>();
    public volatile boolean failForecast;
    private final HttpServer server;

    public FakeWeatherServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();
            calls.add(path + "?" + query);
            ObjectNode answer;
            int status = 200;
            if (path.equals("/v1/forecast")) {
                if (failForecast) {
                    status = 500;
                    answer = Json.obj("error", true, "reason", "Testfehler");
                } else if (query != null && query.contains("current=")) {
                    answer = current();
                } else {
                    answer = daily(Dates.todayIso(), 16, true);
                }
            } else if (path.equals("/v1/archive")) {
                int year = LocalDate.now().getYear();
                answer = daily((year - 3) + "-01-01", (int) (LocalDate.of(year, 1, 1).toEpochDay() - LocalDate.of(year - 3, 1, 1).toEpochDay()), false);
            } else if (path.equals("/v1/search")) {
                answer = Json.obj("results", Json.arrOf(Json.obj("name", "Berlin", "latitude", 52.52437, "longitude", 13.41053,
                        "country", "Deutschland", "admin1", "Berlin")));
            } else {
                status = 404;
                answer = Json.obj("error", true);
            }
            byte[] bytes = Json.stringify(answer).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    /** Jetzt 14 °C, teils bewölkt; stündlich bis morgen, ab 20 Uhr Nacht, um 18 Uhr Regen. */
    private static ObjectNode current() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now().withMinute(0).withSecond(0).withNano(0);
        ArrayNode time = Json.arr();
        ArrayNode temp = Json.arr();
        ArrayNode code = Json.arr();
        ArrayNode prob = Json.arr();
        ArrayNode day = Json.arr();
        for (int i = 0; i < 25; i++) {
            java.time.LocalDateTime t = now.plusHours(i);
            time.add(t.toString().substring(0, 16));
            temp.add(14 - i * 0.3);
            code.add(t.getHour() == 18 ? 63 : 2);
            prob.add(t.getHour() == 18 ? 80 : 10);
            day.add(t.getHour() >= 7 && t.getHour() < 20 ? 1 : 0);
        }
        return Json.obj(
                "current", Json.obj("time", now.plusMinutes(15).toString().substring(0, 16), "temperature_2m", 14.4, "apparent_temperature", 12.6,
                        "weather_code", 2, "is_day", now.getHour() >= 7 && now.getHour() < 20 ? 1 : 0, "wind_speed_10m", 11.2),
                "hourly", Json.obj("time", time, "temperature_2m", temp, "weather_code", code, "precipitation_probability", prob, "is_day", day));
    }

    private ObjectNode daily(String from, int count, boolean forecast) {
        ArrayNode time = Json.arr();
        ArrayNode code = Json.arr();
        ArrayNode tMax = Json.arr();
        ArrayNode tMin = Json.arr();
        ArrayNode precip = Json.arr();
        ArrayNode prob = Json.arr();
        ArrayNode wind = Json.arr();
        ArrayNode gust = Json.arr();
        for (int i = 0; i < count; i++) {
            String date = Dates.addDays(from, i);
            Weather w;
            if (forecast) {
                w = days.getOrDefault(date, GOOD);
            } else {
                int month = Integer.parseInt(date.substring(5, 7));
                boolean winter = month == 12 || month <= 2;
                w = winter && Integer.parseInt(date.substring(8)) % 2 == 1 ? RAIN : new Weather(2, winter ? 4 : 18, 0, 0, 0, 25);
            }
            time.add(date);
            code.add(w.code());
            tMax.add(w.tMax());
            tMin.add(w.tMin());
            precip.add(w.precipMm());
            prob.add(w.precipProb());
            wind.add(w.gustKmh() * 0.6);
            gust.add(w.gustKmh());
        }
        ObjectNode d = Json.obj("time", time, "weather_code", code, "temperature_2m_max", tMax, "temperature_2m_min", tMin,
                "precipitation_sum", precip, "wind_speed_10m_max", wind, "wind_gusts_10m_max", gust);
        if (forecast) d.set("precipitation_probability_max", prob);
        return Json.obj("daily", d);
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Wetter an einem Tag der Vorhersage setzen. */
    public void set(String date, Weather weather) {
        days.put(date, weather);
    }

    public void reset() {
        days.clear();
        calls.clear();
        failForecast = false;
    }

    public long count(String path) {
        return calls.stream().filter(c -> c.startsWith(path)).count();
    }

    public void stop() {
        server.stop(0);
    }
}
