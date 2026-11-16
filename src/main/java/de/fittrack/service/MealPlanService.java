package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.ai.AiProviders;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.ai.MealGenerator;
import de.fittrack.service.ai.PlanProvider;
import de.fittrack.service.ai.StreamSignal;
import de.fittrack.service.ai.TemplateProvider;
import de.fittrack.service.ai.Validators;
import de.fittrack.service.food.FoodService;
import de.fittrack.service.food.LocalFoodProvider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Essenspläne: Ziele berechnen → KI wählt Mahlzeiten → Server rechnet Nährwerte nach → Prüfung → Speichern
 * (Port von server/services/mealPlans.js).
 */
public final class MealPlanService {

    private static final Logger LOG = Logger.getLogger(MealPlanService.class.getName());

    private MealPlanService() {
    }

    /** Ergänzt jede Zutat um Name und Nährwerte aus der Lebensmitteldatenbank. */
    static ObjectNode enrich(long userId, JsonNode raw) {
        Map<String, JsonNode> cache = new HashMap<>();
        ArrayNode days = Json.arr();
        for (JsonNode day : Json.arrOrEmpty(raw, "days")) {
            List<ObjectNode> meals = new ArrayList<>();
            for (JsonNode meal : Json.arrOrEmpty(day, "meals")) {
                List<ObjectNode> items = new ArrayList<>();
                for (JsonNode item : Json.arrOrEmpty(meal, "items")) {
                    String ref = item.has("foodId") ? item.get("foodId").asText() : "undefined";
                    JsonNode food = cache.computeIfAbsent(ref, r -> {
                        JsonNode f = FoodService.getFood(userId, r);
                        return f == null ? Json.node(null) : f;
                    });
                    if (food != null && !food.isNull()) {
                        ObjectNode it = Json.obj("foodRef", item.get("foodId"), "name", food.get("name"), "grams", item.get("grams"),
                                "per100", food.get("per100"));
                        it.setAll(FoodService.nutrientsFor(food, item.get("grams").asDouble()));
                        it.set("food", food);
                        items.add(it);
                    } else {
                        items.add(Json.obj("foodId", item.get("foodId"), "grams", item.get("grams"), "food", null));
                    }
                }
                ObjectNode m = Json.obj("meal", meal.get("meal"), "title", meal.get("title"), "items", Json.arr(items),
                        "totals", NutritionService.totalsOf(items));
                if (meal.has("favoriteId")) m.set("favoriteId", meal.get("favoriteId"));
                meals.add(m);
            }
            List<JsonNode> totals = new ArrayList<>();
            for (ObjectNode m : meals) totals.add(m.get("totals"));
            days.add(Json.obj("date", day.get("date"), "meals", Json.arr(meals), "totals", NutritionService.totalsOf(totals)));
        }
        return Json.obj("title", raw.get("title"), "notes", raw.get("notes"), "days", days);
    }

    /** Entfernt Hilfsdaten, die nur für die Prüfung nötig waren. */
    private static ArrayNode stripForStorage(JsonNode days) {
        ArrayNode out = days.deepCopy();
        for (JsonNode d : out) for (JsonNode m : d.get("meals")) for (JsonNode it : m.get("items")) ((ObjectNode) it).remove("food");
        return out;
    }

    private static double roundGrams(double g) {
        return g < 20 ? Math.max(1, Math.round(g)) : Math.max(5, Math.round(g / 5) * 5);
    }

    /**
     * Skaliert die Portionen eines Tages leicht (75–130 %) auf das Kalorienziel.
     * Die KI wählt die Gerichte, die exakte Menge rechnet der Server.
     */
    private static void rebalanceToTargets(ObjectNode plan, List<ObjectNode> dayTargets) {
        ArrayNode days = (ArrayNode) plan.get("days");
        for (int i = 0; i < days.size(); i++) {
            ObjectNode day = (ObjectNode) days.get(i);
            ObjectNode target = i < dayTargets.size() ? dayTargets.get(i) : null;
            double dayKcal = day.get("totals").get("kcal").asDouble();
            if (target == null || dayKcal == 0) continue;
            double factor = Math.min(1.3, Math.max(0.75, target.get("kcal").asDouble() / dayKcal));
            if (Math.abs(factor - 1) < 0.03) continue;
            List<JsonNode> mealTotals = new ArrayList<>();
            for (JsonNode m : day.get("meals")) {
                ObjectNode meal = (ObjectNode) m;
                ArrayNode items = Json.arr();
                for (JsonNode it : meal.get("items")) {
                    JsonNode food = it.get("food");
                    if (food != null && !food.isNull()) {
                        ObjectNode scaled = ((ObjectNode) it).deepCopy();
                        double grams = roundGrams(it.get("grams").asDouble() * factor);
                        scaled.set("grams", Json.num(grams));
                        scaled.setAll(FoodService.nutrientsFor(food, grams));
                        items.add(scaled);
                    } else {
                        items.add(it);
                    }
                }
                meal.set("items", items);
                List<JsonNode> list = new ArrayList<>();
                items.forEach(list::add);
                meal.set("totals", NutritionService.totalsOf(list));
                mealTotals.add(meal.get("totals"));
            }
            day.set("totals", NutritionService.totalsOf(mealTotals));
        }
    }

    private static ObjectNode progress(String message, double progress) {
        return Json.obj("message", message, "progress", progress);
    }

    /**
     * Essensplan: Ziele berechnen → Claude (oder Vorlagen) wählt Mahlzeiten → Server rechnet
     * Nährwerte nach und skaliert Portionen → Prüfung → Speichern.
     */
    public static ObjectNode generateMealPlanForUser(long userId, String startDate, String diet, int mealsPerDay, List<String> exclude,
                                                     Consumer<ObjectNode> onProgress, StreamSignal signal) throws Exception {
        return generateMealPlanForUser(userId, startDate, diet, mealsPerDay, exclude, onProgress, signal, false);
    }

    /** @param templateOnly nur Vorlagen, ohne Tageslimit und Verbrauchseintrag (Beispieldaten) */
    public static ObjectNode generateMealPlanForUser(long userId, String startDate, String diet, int mealsPerDay, List<String> exclude,
                                                     Consumer<ObjectNode> onProgress, StreamSignal signal, boolean templateOnly) throws Exception {
        return generateMealPlanForUser(userId, startDate, diet, mealsPerDay, exclude, onProgress, signal, templateOnly, true);
    }

    /** @param useFavorites Lieblingsgerichte und -lebensmittel einbauen (FavoriteService) */
    public static ObjectNode generateMealPlanForUser(long userId, String startDate, String diet, int mealsPerDay, List<String> exclude,
                                                     Consumer<ObjectNode> onProgress, StreamSignal signal, boolean templateOnly,
                                                     boolean useFavorites) throws Exception {
        User user = UserRepository.findById(userId);
        if (!templateOnly) AiAccess.checkDailyLimit(userId);
        UserContext ctx = UserContext.of(userId, startDate);
        List<String> dates = Dates.dateRange(startDate, Dates.addDays(startDate, 6));

        // An Tagen mit geplantem Training ist das Kalorienziel höher
        List<ObjectNode> planned = new ArrayList<>();
        for (ObjectNode s : PlanRepository.sessionsInRange(userId, dates.get(0), dates.get(dates.size() - 1))) {
            if (!"skipped".equals(Json.str(s, "status"))) planned.add(s);
        }
        List<ObjectNode> dayTargets = new ArrayList<>();
        for (String date : dates) {
            double trainingKcal = 0;
            for (ObjectNode s : planned) {
                if (!date.equals(Json.str(s, "date"))) continue;
                JsonNode estimate = s.get("kcalEstimate");
                trainingKcal = trainingKcal + (estimate != null && !estimate.isNull() ? estimate.asDouble()
                        : Calculations.estimateWorkoutKcal(s, ctx.weightKg()));
            }
            ObjectNode t = NutritionService.targetsFor(userId, date, ctx, trainingKcal);
            dayTargets.add(Json.obj("date", date, "kcal", t.get("kcal"), "protein", t.get("protein"), "carbs", t.get("carbs"),
                    "fat", t.get("fat"), "trainingKcal", trainingKcal));
        }

        List<ObjectNode> inputDays = new ArrayList<>();
        for (ObjectNode d : dayTargets) inputDays.add(Analytics.pick(d, "date", "kcal", "protein"));
        PlanProvider.MealInput input = new PlanProvider.MealInput(inputDays, diet, mealsPerDay, exclude);
        PlanProvider provider = templateOnly ? TemplateProvider.INSTANCE : AiProviders.providerFor(user);
        ObjectNode plan = null;
        ObjectNode validation = null;
        String fallbackReason = null;
        List<Long> favoritesUsed = List.of();

        PlanProvider.Options options = new PlanProvider.Options();
        options.onProgress = onProgress;
        options.signal = signal;

        // Lieblingsgerichte für diese Woche (rotierend) – sie setzt der Server ein, bei der KI und bei den Vorlagen
        List<String> mealTypes = new ArrayList<>();
        for (MealGenerator.Share sh : MealGenerator.splitFor(mealsPerDay)) if (!mealTypes.contains(sh.meal())) mealTypes.add(sh.meal());
        List<FavoriteService.Pick> picks = useFavorites ? FavoriteService.pickMeals(userId, startDate, diet, exclude, mealTypes) : List.of();

        if (provider.id().equals("claude")) {
            List<ObjectNode> foods = new ArrayList<>();
            for (JsonNode f : LocalFoodProvider.catalog().get("foods")) if (MealGenerator.foodAllowed(f, diet, exclude)) foods.add((ObjectNode) f);
            List<ObjectNode> favoriteFoods = useFavorites ? FavoriteService.allowedFoods(userId, diet, exclude) : List.of();
            java.util.Set<String> refs = new java.util.HashSet<>();
            for (ObjectNode f : foods) refs.add(f.get("ref").asText());
            Map<String, JsonNode> names = new HashMap<>();
            for (ObjectNode f : foods) names.put(f.get("ref").asText(), f);
            // Favoriten aus eigenen Lebensmitteln, USDA oder Open Food Facts kommen zusätzlich in die erlaubte Liste
            for (ObjectNode f : favoriteFoods) if (refs.add(f.get("ref").asText())) foods.add(f);
            for (FavoriteService.Pick p : picks) {
                for (JsonNode it : p.favorite().get("items")) {
                    String ref = it.get("foodRef").asText();
                    JsonNode food = FoodService.getFood(userId, ref);
                    if (food instanceof ObjectNode o) {
                        names.put(ref, o);
                        if (refs.add(ref)) foods.add(o);
                    }
                }
            }
            options.foods = foods;
            options.split = MealGenerator.splitFor(mealsPerDay);
            if (useFavorites) options.favoriteLines = FavoriteService.promptLines(picks, favoriteFoods, FavoriteService.previousTitles(userId, startDate), dates, names);
            options.onUsage = (usage, model) -> AiAccess.recordUsage(userId, "meal_plan", usage, model);
            try {
                if (AiAccess.remainingTokens(user) < 8000) {
                    fallbackReason = "Dein KI-Tokenlimit für diesen Monat reicht nicht für einen weiteren Essensplan.";
                } else {
                    onProgress.accept(progress(provider.label() + " stellt deine Mahlzeiten zusammen …", 0.02));
                    options.maxTokens = Math.min(16000, AiAccess.remainingTokens(user));
                    ObjectNode raw = provider.generateMealPlan(input, options);
                    // Angefragte Daten übernehmen, falls die KI ein Datum anders schreibt
                    JsonNode rawDays = raw.get("days");
                    if (rawDays != null && rawDays.isArray()) {
                        for (int i = 0; i < rawDays.size() && i < dates.size(); i++) ((ObjectNode) rawDays.get(i)).put("date", dates.get(i));
                    }
                    favoritesUsed = FavoriteService.applyPicks(userId, raw, picks);
                    plan = enrich(userId, raw);
                    if (plan.get("days").size() == dates.size()) rebalanceToTargets(plan, dayTargets);
                    validation = Validators.validateMealPlan(plan, dayTargets, diet, exclude);
                    if (!validation.get("valid").asBoolean()) {
                        List<String> problems = TrainingService.failedProblems(validation);
                        fallbackReason = "Der KI-Plan hat die Prüfung nicht bestanden (" + (problems.isEmpty() ? "undefined" : problems.get(0)) + ").";
                    }
                }
            } catch (Exception err) {
                if (signal.aborted()) throw err;
                LOG.warning("[KI] Essensplan fehlgeschlagen: " + err.getMessage());
                fallbackReason = ClaudeProvider.describeAiError(err);
            }
            if (fallbackReason != null) {
                onProgress.accept(progress(fallbackReason + " Der Vorlagen-Generator springt ein …", 0.6));
                provider = TemplateProvider.INSTANCE;
                plan = null;
                favoritesUsed = List.of();
            }
        }

        if (plan == null) {
            ObjectNode raw;
            try {
                raw = TemplateProvider.INSTANCE.generateMealPlan(input, options);
            } catch (MealGenerator.NoRecipesException e) {
                throw HttpError.badRequest(e.getMessage());
            }
            favoritesUsed = FavoriteService.applyPicks(userId, raw, picks);
            plan = enrich(userId, raw);
            if (!favoritesUsed.isEmpty() && plan.get("days").size() == dates.size()) rebalanceToTargets(plan, dayTargets);
            validation = Validators.validateMealPlan(plan, dayTargets, diet, exclude);
            if (!templateOnly) AiAccess.recordUsage(userId, "meal_plan", null, null);
        }
        if (!validation.get("valid").asBoolean()) {
            throw new HttpError(422, "Der generierte Essensplan hat die Prüfung nicht bestanden.", validation.get("checks"));
        }

        ObjectNode data = Json.obj(
                "title", plan.get("title"),
                "notes", plan.get("notes"),
                "params", Json.obj("diet", diet, "mealsPerDay", mealsPerDay, "exclude", Json.arr(exclude)),
                "targets", Json.arr(dayTargets),
                "days", stripForStorage(plan.get("days")),
                "validation", validation.get("checks"),
                "provider", provider.id(),
                "providerLabel", provider.label(),
                "fallbackReason", fallbackReason,
                "favoritesUsed", Json.arr(favoritesUsed));
        long id = NutritionRepository.createMealPlan(userId, dates.get(0), dates.get(dates.size() - 1), "ai", data);
        return NutritionRepository.getMealPlan(userId, id);
    }

    /** Übernimmt eine Mahlzeit aus dem Essensplan ins Ernährungstagebuch. */
    public static ObjectNode applyMealToLog(long userId, long planId, String date, int mealIndex, String targetDate) {
        ObjectNode plan = NutritionRepository.getMealPlan(userId, planId);
        if (plan == null) throw HttpError.notFound("Essensplan nicht gefunden.");
        JsonNode day = null;
        for (JsonNode d : Json.arrOrEmpty(plan, "days")) {
            if (date.equals(Json.str(d, "date"))) {
                day = d;
                break;
            }
        }
        JsonNode meal = day == null ? null : day.get("meals").get(mealIndex);
        if (meal == null) throw HttpError.notFound("Mahlzeit nicht gefunden.");
        String entryDate = targetDate != null ? targetDate : date;
        List<ObjectNode> entries = new ArrayList<>();
        for (JsonNode it : meal.get("items")) {
            ObjectNode e = Json.obj("date", entryDate, "meal", meal.get("meal"), "source", "meal_plan");
            for (String key : List.of("name", "foodRef", "grams", "per100", "kcal", "protein", "carbs", "fat")) {
                if (it.has(key)) e.set(key, it.get(key));
            }
            entries.add(e);
        }
        List<Long> ids = NutritionRepository.addLogEntries(userId, entries);
        return Json.obj("added", ids.size(), "date", entryDate);
    }

    // ------------------------------------------------------------------ Einkaufsliste (F3)

    /** Reihenfolge wie beim Einkaufen: frische Ware zuerst, Getränke und Sonstiges zuletzt. */
    private static final List<String> CATEGORY_ORDER = List.of("Obst", "Gemüse", "Brot & Backwaren", "Milchprodukte & Ei",
            "Pflanzliche Alternativen", "Fleisch", "Fisch & Meeresfrüchte", "Hülsenfrüchte & Soja", "Getreide & Beilagen",
            "Nüsse & Samen", "Öle & Fette", "Saucen & Sonstiges", "Snacks & Süßes", "Fertiggerichte", "Getränke");

    /** Auf handliche Mengen runden: unter 50 g auf 5 g, sonst auf 10 g. */
    static long roundShopping(double grams) {
        return grams < 50 ? Math.max(5, Math.round(Math.ceil(grams / 5) * 5)) : Math.round(Math.ceil(grams / 10) * 10);
    }

    /**
     * Alle Zutaten eines Essensplans zusammengerechnet und nach Kategorie gruppiert.
     * Optional nur ein Teil der Tage (from/to); Portionsangaben („≈ 3 Stück“) helfen beim Einkaufen.
     */
    public static ObjectNode shoppingList(long userId, long planId, String from, String to) {
        ObjectNode plan = NutritionRepository.getMealPlan(userId, planId);
        if (plan == null) throw HttpError.notFound("Essensplan nicht gefunden.");
        record Item(String ref, String name, double grams, int uses) {
        }
        Map<String, Item> byRef = new java.util.LinkedHashMap<>();
        int dayCount = 0;
        for (JsonNode day : Json.arrOrEmpty(plan, "days")) {
            String date = Json.str(day, "date");
            if ((from != null && date.compareTo(from) < 0) || (to != null && date.compareTo(to) > 0)) continue;
            dayCount++;
            for (JsonNode meal : day.get("meals")) {
                for (JsonNode it : meal.get("items")) {
                    String ref = Json.str(it, "foodRef");
                    if (ref == null) continue;
                    double grams = it.path("grams").asDouble();
                    Item prev = byRef.get(ref);
                    byRef.put(ref, prev == null ? new Item(ref, Json.str(it, "name"), grams, 1)
                            : new Item(ref, prev.name(), prev.grams() + grams, prev.uses() + 1));
                }
            }
        }
        Map<String, List<ObjectNode>> groups = new java.util.TreeMap<>((a, b) -> {
            int ia = CATEGORY_ORDER.indexOf(a);
            int ib = CATEGORY_ORDER.indexOf(b);
            if (ia < 0) ia = CATEGORY_ORDER.size();
            if (ib < 0) ib = CATEGORY_ORDER.size();
            return ia != ib ? Integer.compare(ia, ib) : a.compareTo(b);
        });
        for (Item item : byRef.values()) {
            JsonNode food = FoodService.getFood(userId, item.ref());
            String category = food != null && food.hasNonNull("category") ? food.get("category").asText() : "Sonstiges";
            if (category.startsWith(de.fittrack.service.food.OpenFoodFactsProvider.LABEL)) category = "Sonstiges";
            long amount = roundShopping(item.grams());
            ObjectNode out = Json.obj("ref", item.ref(), "name", food != null ? food.get("name").asText() : item.name(),
                    "grams", amount, "uses", item.uses(), "hint", null);
            // Stückangabe, wenn das Lebensmittel eine Portion „1 Stück“, „1 Ei“ o. Ä. hat
            if (food != null) {
                for (JsonNode portion : Json.arrOrEmpty(food, "portions")) {
                    String label = portion.get("label").asText();
                    double g = portion.get("grams").asDouble();
                    if (g > 0 && label.matches("^1 (Stück|Ei.*|Filet|Steak|Riegel|Wrap|Brötchen|Becher|Packung|Dose.*|Scheibe)$")) {
                        long count = Math.max(1, Math.round(item.grams() / g));
                        String unit = label.substring(2).replaceFirst(" \\(.*\\)$", "");
                        out.put("hint", "≈ " + count + " × " + unit);
                        break;
                    }
                }
            }
            groups.computeIfAbsent(category, k -> new ArrayList<>()).add(out);
        }
        ArrayNode result = Json.arr();
        int total = 0;
        for (Map.Entry<String, List<ObjectNode>> g : groups.entrySet()) {
            g.getValue().sort((a, b) -> a.get("name").asText().compareToIgnoreCase(b.get("name").asText()));
            total += g.getValue().size();
            result.add(Json.obj("category", g.getKey(), "items", Json.arr(g.getValue())));
        }
        return Json.obj("planId", planId, "title", plan.get("title"), "startDate", plan.get("startDate"), "endDate", plan.get("endDate"),
                "days", dayCount, "itemCount", total, "groups", result);
    }
}
