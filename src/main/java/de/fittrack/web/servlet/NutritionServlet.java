package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.AiAccess;
import de.fittrack.service.MealPlanService;
import de.fittrack.service.NutritionService;
import de.fittrack.service.ai.AiProviders;
import de.fittrack.service.food.FoodService;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;
import de.fittrack.web.support.NdjsonStream;

import javax.servlet.annotation.WebServlet;
import java.util.ArrayList;
import java.util.List;

/** Lebensmittel, Ernährungstagebuch, Wochenbilanz und Essenspläne (Port von server/routes/nutrition.js). */
@WebServlet(name = "NutritionServlet", urlPatterns = "/api/nutrition/*")
public class NutritionServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/nutrition/meta", r -> Json.obj(
                "meals", Constants.MEALS, "diets", Constants.DIETS, "allergens", Constants.ALLERGENS,
                "foodSources", FoodService.foodSources(),
                "ai", AiProviders.aiInfo(UserRepository.findById(r.userId()))));

        // ---------------------------------------------------------- Lebensmittel
        get("/nutrition/foods/search", r -> FoodService.searchFoods(r.userId(), Validate.text(r.q("q"), "Suchbegriff", 2, 60, false)));
        get("/nutrition/foods/custom", r -> Json.obj("foods", Json.arr(NutritionRepository.listCustomFoods(r.userId()))));
        post("/nutrition/foods/custom", this::createCustomFood);
        delete("/nutrition/foods/custom/:id", r -> {
            if (!NutritionRepository.deleteCustomFood(r.userId(), r.idParam("id"))) throw HttpError.notFound("Lebensmittel nicht gefunden.");
            return Json.obj("ok", true);
        });
        get("/nutrition/foods/:ref", r -> {
            JsonNode food = FoodService.getFood(r.userId(), Validate.text(Validate.of(r.param("ref")), "Lebensmittel", 100));
            if (food == null) throw HttpError.notFound("Lebensmittel nicht gefunden.");
            return Json.obj("food", food);
        });

        // ---------------------------------------------------------- Tagebuch
        get("/nutrition/day", r -> NutritionService.dayOverview(r.userId(), BodyServlet.dateParam(r)));
        get("/nutrition/week", r -> NutritionService.weekOverview(r.userId(),
                Dates.startOfWeek(BodyServlet.dateParam(r, "start", "Wochenstart"))));
        post("/nutrition/log", this::addLog);
        patch("/nutrition/log/:id", this::updateLog);
        delete("/nutrition/log/:id", r -> {
            if (!NutritionRepository.deleteLogEntry(r.userId(), r.idParam("id"))) throw HttpError.notFound("Eintrag nicht gefunden.");
            return Json.obj("ok", true);
        });
        post("/nutrition/log/copy", this::copyLog);

        // ---------------------------------------------------------- Essenspläne
        get("/nutrition/meal-plans", r -> {
            List<ObjectNode> plans = new ArrayList<>();
            for (ObjectNode p : NutritionRepository.listMealPlans(r.userId())) {
                p.remove("days");
                plans.add(p);
            }
            return Json.obj("plans", Json.arr(plans));
        });
        get("/nutrition/meal-plans/:id", r -> {
            ObjectNode plan = NutritionRepository.getMealPlan(r.userId(), r.idParam("id"));
            if (plan == null) throw HttpError.notFound("Essensplan nicht gefunden.");
            return Json.obj("plan", plan);
        });
        post("/nutrition/meal-plans/generate", this::generateMealPlan);
        post("/nutrition/meal-plans/:id/apply", r -> {
            ObjectNode body = r.bodyObject();
            long id = r.idParam("id");
            String date = Validate.isoDate(body.get("date"), "Tag im Plan");
            int mealIndex = Validate.integer(body.get("mealIndex"), "Mahlzeit", 0, 10);
            String targetDate = Validate.isoDateOpt(body.get("targetDate"), "Zieltag");
            r.status(201);
            return MealPlanService.applyMealToLog(r.userId(), id, date, mealIndex, targetDate);
        });
        delete("/nutrition/meal-plans/:id", r -> {
            if (!NutritionRepository.deleteMealPlan(r.userId(), r.idParam("id"))) throw HttpError.notFound("Essensplan nicht gefunden.");
            return Json.obj("ok", true);
        });
    }

    /** body.x ?? 0 */
    private static JsonNode orZero(JsonNode v) {
        return v == null || v.isNull() ? IntNode.valueOf(0) : v;
    }

    private JsonNode createCustomFood(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        ObjectNode per100 = Validate.object(body.get("per100"), "Nährwerte");
        ObjectNode food = Json.obj(
                "name", Validate.text(body.get("name"), "Name", 80),
                "per100", Json.obj(
                        "kcal", Validate.number(per100.get("kcal"), "Kalorien", 0, 900),
                        "protein", Validate.number(orZero(per100.get("protein")), "Eiweiß", 0, 100),
                        "carbs", Validate.number(orZero(per100.get("carbs")), "Kohlenhydrate", 0, 100),
                        "fat", Validate.number(orZero(per100.get("fat")), "Fett", 0, 100),
                        "fiber", 0),
                "portionGrams", Validate.numberOpt(body.get("portionGrams"), "Portionsgröße", 1, 2000));
        r.status(201);
        return Json.obj("id", NutritionRepository.createCustomFood(r.userId(), food));
    }

    /**
     * Eintrag hinzufügen: entweder ein Lebensmittel mit Menge (Nährwerte rechnet der Server)
     * oder ein Schnelleintrag nur mit Kalorien.
     */
    private JsonNode addLog(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String date = Validate.isoDate(body.get("date"), "Datum");
        String meal = Validate.oneOf(body.get("meal"), "Mahlzeit", Constants.MEALS);

        if (Json.truthy(body.get("quick"))) {
            ObjectNode quick = Validate.object(body.get("quick"), "Schnelleintrag");
            ObjectNode entry = Json.obj(
                    "date", date, "meal", meal, "source", "quick",
                    "name", Validate.text(quick.get("name"), "Bezeichnung", 80),
                    "grams", null,
                    "kcal", Math.round(Validate.number(quick.get("kcal"), "Kalorien", 0, 5000)),
                    "protein", Validate.number(orZero(quick.get("protein")), "Eiweiß", 0, 500),
                    "carbs", Validate.number(orZero(quick.get("carbs")), "Kohlenhydrate", 0, 1000),
                    "fat", Validate.number(orZero(quick.get("fat")), "Fett", 0, 500));
            r.status(201);
            return Json.obj("id", NutritionRepository.addLogEntry(r.userId(), entry));
        }

        String foodRef = Validate.text(body.get("foodRef"), "Lebensmittel", 100);
        double grams = Validate.number(body.get("grams"), "Menge", 1, 3000);
        JsonNode food = FoodService.getFood(r.userId(), foodRef);
        if (food == null) throw HttpError.notFound("Lebensmittel nicht gefunden.");
        ObjectNode entry = Json.obj("date", date, "meal", meal, "source", "food", "foodRef", foodRef, "name", food.get("name"),
                "grams", grams, "per100", food.get("per100"));
        entry.setAll(FoodService.nutrientsFor(food, grams));
        r.status(201);
        return Json.obj("id", NutritionRepository.addLogEntry(r.userId(), entry));
    }

    private JsonNode updateLog(ApiRequest r) {
        long id = r.idParam("id");
        ObjectNode body = r.bodyObject();
        ObjectNode entry = NutritionRepository.getLogEntry(r.userId(), id);
        if (entry == null) throw HttpError.notFound("Eintrag nicht gefunden.");
        String meal = Validate.oneOf(body.get("meal"), "Mahlzeit", Constants.MEALS, true);
        Double grams = Validate.numberOpt(body.get("grams"), "Menge", 1, 3000);
        ObjectNode patch = Json.obj();
        if (grams != null) {
            JsonNode per100 = entry.get("per100");
            if (!Json.truthy(per100)) throw HttpError.badRequest("Bei Schnelleinträgen lässt sich die Menge nicht ändern.");
            patch.set("grams", Json.num(grams));
            patch.setAll(FoodService.nutrientsFor(Json.obj("per100", per100), grams));
        }
        NutritionRepository.updateLogEntry(r.userId(), id, meal, patch);
        return Json.obj("entry", NutritionRepository.getLogEntry(r.userId(), id));
    }

    /** Mahlzeit(en) eines anderen Tages kopieren, z. B. „wie gestern“. */
    private JsonNode copyLog(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String fromDate = Validate.isoDate(body.get("fromDate"), "Quelltag");
        String toDate = Validate.isoDate(body.get("toDate"), "Zieltag");
        String meal = Validate.oneOf(body.get("meal"), "Mahlzeit", Constants.MEALS, true);
        List<ObjectNode> copies = new ArrayList<>();
        for (ObjectNode e : NutritionRepository.listLogEntries(r.userId(), fromDate)) {
            if (meal != null && !meal.equals(Json.str(e, "meal"))) continue;
            ObjectNode copy = e.deepCopy();
            copy.remove(List.of("id", "date"));
            copy.put("date", toDate);
            copies.add(copy);
        }
        if (copies.isEmpty()) throw HttpError.badRequest("An diesem Tag gibt es keine passenden Einträge.");
        List<Long> ids = NutritionRepository.addLogEntries(r.userId(), copies);
        r.status(201);
        return Json.obj("added", ids.size());
    }

    private JsonNode generateMealPlan(ApiRequest r) throws Exception {
        ObjectNode body = r.bodyObject();
        String startDate = Validate.isoDate(body.get("startDate"), "Start");
        JsonNode dietValue = body.get("diet");
        String diet = Validate.oneOf(dietValue == null || dietValue.isNull() ? Json.node("all") : dietValue, "Ernährungsform", Constants.DIETS);
        JsonNode mealsValue = body.get("mealsPerDay");
        double mealsNumber = mealsValue == null || mealsValue.isNull() ? 4 : jsNumber(mealsValue);
        if (mealsNumber != 3 && mealsNumber != 4 && mealsNumber != 5) throw HttpError.badRequest("Mahlzeiten pro Tag hat einen ungültigen Wert.");
        int mealsPerDay = (int) mealsNumber;
        List<String> exclude = new ArrayList<>();
        for (JsonNode a : Validate.array(body.get("exclude"), "Ausschlüsse", 10, true)) exclude.add(Validate.oneOf(a, "Ausschluss", Constants.ALLERGENS));
        AiAccess.checkDailyLimit(r.userId());

        try (NdjsonStream stream = NdjsonStream.open(r)) {
            try {
                ObjectNode plan = MealPlanService.generateMealPlanForUser(r.userId(), startDate, diet, mealsPerDay, exclude, p -> {
                    ObjectNode event = Json.obj("type", "progress");
                    event.setAll(p);
                    stream.send(event);
                }, stream.signal());
                stream.send(Json.obj("type", "result", "plan", plan));
            } catch (Exception e) {
                stream.fail(e);
            }
        }
        return null;
    }

    /** Number(x) wie in JavaScript. */
    private static double jsNumber(JsonNode v) {
        if (v.isNumber()) return v.doubleValue();
        if (v.isTextual()) return Js.toNumber(v.textValue());
        if (v.isBoolean()) return v.booleanValue() ? 1 : 0;
        return Double.NaN;
    }
}
