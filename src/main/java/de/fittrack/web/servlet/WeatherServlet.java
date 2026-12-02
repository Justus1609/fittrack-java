package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.PlanWeatherService;
import de.fittrack.service.WeatherService;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;

/**
 * Wetter für die Trainingsplanung (Open-Meteo, ohne Key): Ortssuche, gespeicherter Ort und Vorhersage.
 * Der Ort liegt verschlüsselt im Profil; an Open-Meteo gehen nur gerundete Koordinaten.
 */
@WebServlet(name = "WeatherServlet", urlPatterns = "/api/weather/*")
public class WeatherServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/weather/places", r -> Json.obj("places",
                WeatherService.searchPlaces(Validate.text(r.q("q"), "Ort").length(2, 80).get())));
        get("/weather/location", r -> {
            WeatherService.Place place = PlanWeatherService.location(UserRepository.findById(r.userId()));
            return Json.obj("location", place == null ? null : place.json(), "enabled", WeatherService.enabled());
        });
        put("/weather/location", r -> Json.obj("location", PlanWeatherService.saveLocation(r.userId(),
                PlanWeatherService.parsePlace(r.bodyObject())).json()));
        delete("/weather/location", r -> {
            PlanWeatherService.clearLocation(r.userId());
            return Json.obj("ok", true);
        });
        // Wetter-Widget oben in der App: jetzt, die nächsten Stunden und sieben Tage
        get("/weather/now", r -> {
            if (!WeatherService.enabled()) return Json.obj("enabled", false, "location", null);
            WeatherService.Place place = PlanWeatherService.location(UserRepository.findById(r.userId()));
            if (place == null) return Json.obj("enabled", true, "location", null);
            ObjectNode out = WeatherService.nowJson(place, WeatherService.now(place.lat(), place.lon()), WeatherService.forecast(place.lat(), place.lon()));
            out.put("enabled", true);
            return out;
        });
        // Vorhersage für den eigenen Ort, bewertet für eine Sportart (Standard: Laufen)
        get("/weather/forecast", r -> {
            WeatherService.Place place = PlanWeatherService.location(UserRepository.findById(r.userId()));
            if (place == null) throw HttpError.badRequest("Bitte zuerst einen Ort angeben.");
            String sport = Validate.oneOf(r.q("sport"), "Sportart", PlanWeatherService.OUTDOOR_SPORTS, true);
            String s = sport != null ? sport : "run";
            ArrayNode days = Json.arr();
            for (WeatherService.Day d : WeatherService.forecast(place.lat(), place.lon())) {
                days.add(WeatherService.dayJson(d, WeatherService.assess(d, s)));
            }
            ObjectNode out = Json.obj("location", place.json(), "sport", s, "days", days);
            out.put("source", "Open-Meteo.com (CC BY 4.0)");
            return out;
        });
    }
}
