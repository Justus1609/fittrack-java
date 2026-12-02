package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Constants;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.ai.MealGenerator;
import de.fittrack.service.ai.PlanProvider;
import de.fittrack.service.food.LocalFoodProvider;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rezepte aus dem Kühlschrank: Aus den vorhandenen Zutaten Gerichte vorschlagen, die zu den Nährwerten passen,
 * die heute noch offen sind (Kalorien, Eiweiß, Kohlenhydrate, Fett).
 *
 * Ablauf:
 * 1. Offene Nährwerte des Tages = Tagesziel − bereits Gegessenes. Davon bekommt die gewählte Mahlzeit ihren Anteil,
 *    verteilt auf die Mahlzeiten, die heute noch fehlen (Frühstück 25 %, Mittag 35 %, Abend 30 %, Snack 10 %).
 * 2. Mit KI-Freigabe und API-Key erfindet Claude drei Rezepte aus den Zutaten (Structured Output, nur Lebensmittel
 *    der Datenbank). Sonst wählt FitTrack passende Rezepte aus der Rezeptdatenbank und baut zusätzlich eine
 *    „Resteküche“ aus den vorhandenen Zutaten.
 * 3. In beiden Fällen rechnet der Server die Nährwerte nach und skaliert die Portionen auf das Mahlzeitenziel.
 */
public final class FridgeService {

    /** Grundvorrat, der als vorhanden gilt (Gewürze, Salz und Essig sind ohnehin keine Lebensmittel der Datenbank). */
    public static final Set<String> PANTRY = Set.of("olivenoel", "rapsoel", "gemuesebruehe", "sojasauce");
    public static final int MAX_FRIDGE_ITEMS = 40;
    static final int RESULTS = 3;
    static final long AI_MIN_TOKENS = 6000;
    static final long AI_MAX_TOKENS = 8000;

    /** Anteil der Mahlzeiten am Tag (wie im Essensplan mit 4 Mahlzeiten). */
    static final Map<String, Double> MEAL_WEIGHTS = Map.of("breakfast", 0.25, "lunch", 0.35, "dinner", 0.30, "snack", 0.10);
    private static final String[] NUTRIENTS = {"kcal", "protein", "carbs", "fat"};

    private FridgeService() {
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1).strip() + "…";
    }

    /** Lebensmittel, die in den Kühlschrank passen (lokale Datenbank, nach Kategorie). */
    public static ObjectNode foods() {
        ArrayNode out = Json.arr();
        for (JsonNode f : LocalFoodProvider.catalog().get("foods")) {
            out.add(Json.obj("id", f.get("providerId"), "name", f.get("name"), "category", f.get("category"),
                    "pantry", PANTRY.contains(f.get("providerId").asText())));
        }
        return Json.obj("foods", out);
    }

    public static ObjectNode foods(User user) {
        ObjectNode out = foods();
        out.set("saved", saved(user));
        return out;
    }

    /** Gespeicherter Kühlschrank: Zutaten, Ernährungsform und Ausschlüsse (verschlüsselt im Profil, Schlüssel "fridge"). */
    public static ObjectNode saved(User user) {
        JsonNode f = user.profile().get("fridge");
        ObjectNode out = Json.obj("items", Json.arr(), "diet", "all", "exclude", Json.arr());
        if (f == null || !f.isObject()) return out;
        Map<String, ObjectNode> catalog = catalogFoods();
        ArrayNode items = Json.arr();
        for (JsonNode id : f.path("items")) if (catalog.containsKey(id.asText())) items.add(id.asText());
        out.set("items", items);
        if (Constants.has(Constants.DIETS, Json.str(f, "diet"))) out.put("diet", Json.str(f, "diet"));
        ArrayNode exclude = Json.arr();
        for (JsonNode a : f.path("exclude")) if (Constants.has(Constants.ALLERGENS, a.asText())) exclude.add(a.asText());
        out.set("exclude", exclude);
        return out;
    }

    /** Kühlschrank merken, damit er beim nächsten Mal wieder da ist. */
    public static ObjectNode save(long userId, List<String> items, String diet, List<String> exclude) {
        Map<String, ObjectNode> catalog = catalogFoods();
        Set<String> unique = new LinkedHashSet<>();
        for (String id : items) {
            if (!catalog.containsKey(id)) throw HttpError.badRequest("Unbekannte Zutat: " + id);
            unique.add(id);
        }
        User user = UserRepository.findById(userId);
        ObjectNode profile = user.profile().deepCopy();
        profile.set("fridge", Json.obj("items", Json.arr(unique), "diet", diet, "exclude", Json.arr(exclude)));
        UserRepository.updateProfile(userId, profile);
        return saved(UserRepository.findById(userId));
    }

    /** Eingabe für einen Vorschlag. */
    public record Request(String date, String meal, List<String> fridge, String diet, List<String> exclude) {
    }

    /** Offene Nährwerte des Tages und das Ziel für diese Mahlzeit. */
    record Targets(ObjectNode remaining, ObjectNode meal, double share, boolean light, List<String> openMeals) {
    }

    static Targets targets(ObjectNode day, String meal) {
        JsonNode t = day.get("targets");
        JsonNode e = day.get("totals");
        ObjectNode remaining = Json.obj();
        for (String n : NUTRIENTS) {
            double r = Math.max(0, t.get(n).asDouble() - e.get(n).asDouble());
            if (n.equals("kcal")) remaining.put(n, Math.round(r));
            else remaining.put(n, Js.round1(r));
        }
        List<String> open = new ArrayList<>();
        for (JsonNode m : day.get("meals")) {
            String key = m.get("key").asText();
            if (key.equals(meal) || m.get("items").isEmpty()) open.add(key);
        }
        double weightSum = 0;
        for (String m : open) weightSum += MEAL_WEIGHTS.getOrDefault(m, 0.1);
        double share = weightSum > 0 ? MEAL_WEIGHTS.getOrDefault(meal, 0.1) / weightSum : 1;
        double remainingKcal = remaining.get("kcal").asDouble();
        boolean light = remainingKcal < 150;
        double minKcal = meal.equals("snack") ? 150 : 250;
        double kcal = light ? 150 : Math.min(remainingKcal, Math.max(minKcal, remainingKcal * share));
        double factor = remainingKcal > 0 ? Math.min(1, kcal / remainingKcal) : 0;
        ObjectNode mealTarget = Json.obj("kcal", Math.round(kcal));
        for (String n : new String[] {"protein", "carbs", "fat"}) {
            double v = remaining.get(n).asDouble() * factor;
            // Fast am Kalorienziel: lieber eiweißreich und leicht
            if (light && n.equals("protein")) v = Math.max(v, 15);
            mealTarget.put(n, Js.round1(v));
        }
        return new Targets(remaining, mealTarget, share, light, open);
    }

    /** Lebensmittel der Datenbank nach providerId. */
    private static Map<String, ObjectNode> catalogFoods() {
        Map<String, ObjectNode> map = new LinkedHashMap<>();
        for (JsonNode f : LocalFoodProvider.catalog().get("foods")) map.put(f.get("providerId").asText(), (ObjectNode) f);
        return map;
    }

    /** Menge runden wie im Essensplan: kleine Mengen auf 1 g, sonst auf 5 g. */
    static double roundGrams(double grams) {
        return grams < 20 ? Math.max(1, Math.round(grams)) : Math.max(5, Math.round(grams / 5) * 5);
    }

    private static double kcalOf(List<double[]> items, List<ObjectNode> foods) {
        double kcal = 0;
        for (int i = 0; i < items.size(); i++) kcal += foods.get(i).get("per100").get("kcal").asDouble() * items.get(i)[0] / 100;
        return kcal;
    }

    /**
     * Baut ein Rezept fürs Ergebnis: Mengen auf das Kalorienziel skaliert (Faktor 0,5–2), Nährwerte nachgerechnet,
     * Zutaten als vorhanden, Grundvorrat oder fehlend markiert.
     */
    static ObjectNode build(String title, List<String> ids, List<Double> grams, Map<String, ObjectNode> catalog, Set<String> fridge,
                            ObjectNode mealTarget, double minFactor, double maxFactor) {
        List<ObjectNode> foods = new ArrayList<>();
        List<double[]> amounts = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            foods.add(catalog.get(ids.get(i)));
            amounts.add(new double[] {grams.get(i)});
        }
        double base = kcalOf(amounts, foods);
        double target = mealTarget.get("kcal").asDouble();
        double factor = base > 0 ? Math.min(maxFactor, Math.max(minFactor, target / base)) : 1;
        ArrayNode items = Json.arr();
        double[] totals = new double[4];
        List<String> missing = new ArrayList<>();
        List<String> used = new ArrayList<>();
        for (int i = 0; i < foods.size(); i++) {
            ObjectNode f = foods.get(i);
            String id = f.get("providerId").asText();
            double g = roundGrams(amounts.get(i)[0] * factor);
            JsonNode p = f.get("per100");
            ObjectNode n = Json.obj("ref", f.get("ref"), "name", f.get("name"), "grams", g,
                    "kcal", Math.round(p.get("kcal").asDouble() * g / 100),
                    "protein", Js.round1(p.get("protein").asDouble() * g / 100),
                    "carbs", Js.round1(p.get("carbs").asDouble() * g / 100),
                    "fat", Js.round1(p.get("fat").asDouble() * g / 100));
            boolean have = fridge.contains(id);
            boolean pantry = !have && PANTRY.contains(id);
            n.put("status", have ? "fridge" : pantry ? "pantry" : "missing");
            if (have) used.add(f.get("name").asText());
            if (!have && !pantry) missing.add(f.get("name").asText());
            for (int k = 0; k < 4; k++) totals[k] += p.get(NUTRIENTS[k]).asDouble() * g / 100;
            items.add(n);
        }
        ObjectNode t = Json.obj("kcal", Math.round(totals[0]), "protein", Js.round1(totals[1]), "carbs", Js.round1(totals[2]), "fat", Js.round1(totals[3]));
        return Json.obj("title", title, "items", items, "totals", t, "uses", Json.arr(used), "missing", Json.arr(missing),
                "fit", fit(t, mealTarget));
    }

    /** Wie gut trifft das Rezept das Mahlzeitenziel? Prozent je Nährwert (100 = genau getroffen). */
    static ObjectNode fit(JsonNode totals, JsonNode target) {
        ObjectNode out = Json.obj();
        for (String n : NUTRIENTS) {
            double t = target.get(n).asDouble();
            out.put(n, t > 0 ? Math.round(totals.get(n).asDouble() * 100 / t) : null);
        }
        return out;
    }

    /** Punkte für die Reihenfolge: viele vorhandene Zutaten, Kalorien nah am Ziel, Eiweiß erreicht, nicht über Kohlenhydrate/Fett. */
    static double score(ObjectNode recipe, double coverage, JsonNode target, JsonNode remaining) {
        JsonNode t = recipe.get("totals");
        double kcalTarget = Math.max(1, target.get("kcal").asDouble());
        double kcalFit = 1 - Math.min(1, Math.abs(t.get("kcal").asDouble() - kcalTarget) / kcalTarget);
        double proteinTarget = target.get("protein").asDouble();
        double proteinFit = proteinTarget > 0 ? Math.min(1, t.get("protein").asDouble() / proteinTarget) : 1;
        double penalty = 0;
        for (String n : new String[] {"carbs", "fat"}) {
            double open = remaining.get(n).asDouble();
            if (t.get(n).asDouble() > Math.max(open, 5) * 1.15) penalty += 0.3;
        }
        return 2.5 * coverage + kcalFit + 1.2 * proteinFit - penalty;
    }

    /** Rezepte aus der Rezeptdatenbank, die zu den Zutaten passen (mindestens die Hälfte vorhanden). */
    static List<ObjectNode> fromRecipes(Request req, Map<String, ObjectNode> catalog, Set<String> fridge, Targets targets) {
        record Hit(ObjectNode recipe, double score) {
        }
        List<Hit> hits = new ArrayList<>();
        for (JsonNode r : LocalFoodProvider.catalog().get("recipes")) {
            boolean forMeal = false;
            for (JsonNode m : r.get("meals")) forMeal |= m.asText().equals(req.meal());
            if (!forMeal) continue;
            List<String> ids = new ArrayList<>();
            List<Double> grams = new ArrayList<>();
            int needed = 0;
            int have = 0;
            boolean allowed = true;
            for (JsonNode it : r.get("items")) {
                String id = it.get("food").asText();
                ObjectNode food = catalog.get(id);
                if (food == null || !MealGenerator.foodAllowed(food, req.diet(), req.exclude())) {
                    allowed = false;
                    break;
                }
                ids.add(id);
                grams.add(it.get("grams").asDouble());
                if (PANTRY.contains(id) && !fridge.contains(id)) continue;
                needed++;
                if (fridge.contains(id)) have++;
            }
            if (!allowed || have == 0 || needed == 0 || have * 2 < needed) continue;
            ObjectNode recipe = build(r.get("title").asText(), ids, grams, catalog, fridge, targets.meal(), 0.5, 2.0);
            recipe.put("recipeId", r.get("id").asText());
            double coverage = (double) have / needed;
            hits.add(new Hit(recipe, score(recipe, coverage, targets.meal(), targets.remaining())));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        List<ObjectNode> out = new ArrayList<>();
        for (Hit h : hits) out.add(h.recipe());
        return out;
    }

    private static boolean inCategory(ObjectNode food, String... categories) {
        String c = food.get("category").asText();
        for (String x : categories) if (c.equals(x)) return true;
        return false;
    }

    private static double proteinDensity(ObjectNode f) {
        JsonNode p = f.get("per100");
        return p.get("protein").asDouble() / Math.max(1, p.get("kcal").asDouble());
    }

    /**
     * „Resteküche“: ein einfaches Gericht nur aus vorhandenen Zutaten – Eiweißquelle, Beilage, bis zu zwei Gemüse
     * (zum Frühstück und als Snack: Eiweißquelle mit Obst und Getreide). Null, wenn die Zutaten dafür nicht reichen.
     */
    static ObjectNode leftovers(Request req, Map<String, ObjectNode> catalog, Set<String> fridge, Targets targets, Set<String> skipProteins) {
        List<ObjectNode> have = new ArrayList<>();
        for (String id : fridge) {
            ObjectNode f = catalog.get(id);
            if (f != null && !PANTRY.contains(id) && MealGenerator.foodAllowed(f, req.diet(), req.exclude())) have.add(f);
        }
        boolean light = req.meal().equals("breakfast") || req.meal().equals("snack");
        ObjectNode protein = have.stream()
                .filter(f -> inCategory(f, "Fleisch", "Fisch & Meeresfrüchte", "Milchprodukte & Ei", "Hülsenfrüchte & Soja", "Pflanzliche Alternativen"))
                .filter(f -> !light || inCategory(f, "Milchprodukte & Ei", "Pflanzliche Alternativen", "Hülsenfrüchte & Soja"))
                .filter(f -> !skipProteins.contains(f.get("providerId").asText()))
                .max(Comparator.comparingDouble(FridgeService::proteinDensity)).orElse(null);
        String[] baseCategories = light ? new String[] {"Getreide & Beilagen", "Brot & Backwaren", "Obst"} : new String[] {"Getreide & Beilagen", "Brot & Backwaren"};
        List<ObjectNode> bases = have.stream().filter(f -> inCategory(f, baseCategories)).toList();
        List<ObjectNode> veg = have.stream().filter(f -> inCategory(f, light ? new String[] {"Obst", "Nüsse & Samen"} : new String[] {"Gemüse"})).toList();
        if (protein == null || (bases.isEmpty() && veg.isEmpty())) return null;

        List<String> ids = new ArrayList<>();
        List<Double> grams = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        ids.add(protein.get("providerId").asText());
        grams.add(light ? 150.0 : 125.0);
        names.add(protein.get("name").asText().split(",")[0]);
        if (!bases.isEmpty()) {
            ObjectNode b = bases.get(0);
            ids.add(b.get("providerId").asText());
            boolean bread = inCategory(b, "Brot & Backwaren");
            grams.add(bread ? 60.0 : light ? (inCategory(b, "Obst") ? 120.0 : 40.0) : 160.0);
            names.add(b.get("name").asText().split(",")[0]);
        }
        for (ObjectNode v : veg) {
            if (ids.contains(v.get("providerId").asText()) || ids.size() >= (light ? 3 : 4)) continue;
            ids.add(v.get("providerId").asText());
            grams.add(inCategory(v, "Nüsse & Samen") ? 15.0 : light ? 100.0 : 120.0);
            names.add(v.get("name").asText().split(",")[0]);
        }
        if (!light) {
            String oil = fridge.contains("rapsoel") ? "rapsoel" : "olivenoel";
            ids.add(oil);
            grams.add(8.0);
        }
        List<String> parts = new ArrayList<>(names);
        String list = parts.size() == 1 ? parts.get(0) : String.join(", ", parts.subList(0, parts.size() - 1)) + " und " + parts.get(parts.size() - 1);
        String title = (light ? "Schüssel mit " : "Resteküche: Pfanne mit ") + list;
        ObjectNode recipe = build(title, ids, grams, catalog, fridge, targets.meal(), 0.5, 2.0);
        recipe.put("recipeId", "leftovers");
        recipe.put("proteinId", protein.get("providerId").asText());
        recipe.set("steps", Json.arrOf(light
                ? new String[] {"Alles klein schneiden und in eine Schüssel geben.", "Nach Geschmack mit Zimt, Vanille oder etwas Zitrone abrunden."}
                : new String[] {"Beilage nach Packungsangabe garen.", "Eiweißquelle und Gemüse im Öl anbraten, mit Salz, Pfeffer und Kräutern würzen.",
                        "Alles zusammen anrichten."}));
        return recipe;
    }

    /** Nutzt ein Rezept der Liste schon alle Zutaten der Resteküche? */
    private static boolean duplicates(ObjectNode leftovers, List<ObjectNode> recipes) {
        List<String> uses = new ArrayList<>();
        leftovers.get("uses").forEach(n -> uses.add(n.asText()));
        for (ObjectNode r : recipes) {
            List<String> other = new ArrayList<>();
            r.get("uses").forEach(n -> other.add(n.asText()));
            if (other.containsAll(uses)) return true;
        }
        return false;
    }

    /** Vorschläge ohne KI: beste Rezepte aus der Datenbank plus Resteküche. */
    static List<ObjectNode> withoutAi(Request req, Map<String, ObjectNode> catalog, Set<String> fridge, Targets targets) {
        List<ObjectNode> list = new ArrayList<>(fromRecipes(req, catalog, fridge, targets));
        // Resteküche nur, wenn sie etwas Neues bringt; sonst mit einer anderen Eiweißquelle versuchen
        Set<String> skip = new LinkedHashSet<>();
        ObjectNode extra = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            ObjectNode candidate = leftovers(req, catalog, fridge, targets, skip);
            if (candidate == null) break;
            if (!duplicates(candidate, list.subList(0, Math.min(list.size(), RESULTS - 1)))) {
                extra = candidate;
                break;
            }
            skip.add(candidate.get("proteinId").asText());
        }
        if (extra != null) extra.remove("proteinId");
        List<ObjectNode> out = new ArrayList<>(list.subList(0, Math.min(list.size(), extra != null ? RESULTS - 1 : RESULTS)));
        if (extra != null) out.add(extra);
        return out;
    }

    /** Vorschläge von Claude: Mengen und Nährwerte rechnet der Server nach. */
    static List<ObjectNode> withAi(Request req, User user, Map<String, ObjectNode> catalog, Set<String> fridge, Targets targets) {
        List<ObjectNode> allowedFoods = new ArrayList<>();
        for (ObjectNode f : catalog.values()) if (MealGenerator.foodAllowed(f, req.diet(), req.exclude())) allowedFoods.add(f);
        List<ObjectNode> have = new ArrayList<>();
        for (ObjectNode f : allowedFoods) {
            String id = f.get("providerId").asText();
            if (fridge.contains(id) || PANTRY.contains(id)) have.add(f);
        }
        PlanProvider.Options options = new PlanProvider.Options();
        options.maxTokens = Math.min(AI_MAX_TOKENS, AiAccess.remainingTokens(user));
        options.onUsage = (usage, model) -> AiAccess.recordUsage(user.id(), "fridge", usage, model);
        ObjectNode result = ClaudeProvider.fridgeRecipes(new ClaudeProvider.FridgeInput(
                Constants.MEALS.get(req.meal()).asText(), req.diet(), req.exclude(), have, allowedFoods, targets.remaining(), targets.meal(),
                targets.light()), options);
        Map<String, ObjectNode> byRef = new HashMap<>();
        for (ObjectNode f : allowedFoods) byRef.put(f.get("ref").asText(), f);
        List<ObjectNode> out = new ArrayList<>();
        for (JsonNode r : Json.arrOrEmpty(result, "recipes")) {
            List<String> ids = new ArrayList<>();
            List<Double> grams = new ArrayList<>();
            for (JsonNode it : Json.arrOrEmpty(r, "items")) {
                ObjectNode f = byRef.get(Json.str(it, "foodId"));
                double g = Js.number(it.get("grams"));
                if (f == null || !Double.isFinite(g) || g <= 0 || ids.contains(f.get("providerId").asText())) continue;
                ids.add(f.get("providerId").asText());
                grams.add(Math.min(1000, g));
            }
            if (ids.isEmpty()) continue;
            String title = Json.str(r, "title");
            ObjectNode recipe = build(title == null || title.isBlank() ? "Rezeptidee" : cut(title.strip(), 80), ids, grams, catalog, fridge,
                    targets.meal(), 0.6, 1.6);
            recipe.put("recipeId", "ai");
            List<String> steps = new ArrayList<>();
            for (JsonNode s : Json.arrOrEmpty(r, "steps")) if (steps.size() < 6 && !s.asText().isBlank()) steps.add(cut(s.asText().strip(), 220));
            recipe.set("steps", Json.arr(steps));
            JsonNode minutes = r.get("minutes");
            if (minutes != null && minutes.isNumber()) recipe.put("minutes", Math.max(1, Math.min(240, minutes.asInt())));
            String why = Json.str(r, "why");
            if (why != null && !why.isBlank()) recipe.put("why", cut(why.strip(), 240));
            out.add(recipe);
            if (out.size() >= RESULTS) break;
        }
        if (out.isEmpty()) throw new IllegalStateException("Die KI hat keine verwertbaren Rezepte geliefert.");
        return out;
    }

    /** Vorschläge für eine Mahlzeit: mit KI, wenn verfügbar, sonst aus der Rezeptdatenbank. */
    public static ObjectNode suggest(long userId, Request req) {
        Map<String, ObjectNode> catalog = catalogFoods();
        Set<String> fridge = new LinkedHashSet<>();
        for (String id : req.fridge()) {
            if (!catalog.containsKey(id)) throw HttpError.badRequest("Unbekannte Zutat: " + id);
            fridge.add(id);
        }
        if (fridge.isEmpty()) throw HttpError.badRequest("Wähle mindestens eine Zutat aus deinem Kühlschrank.");
        save(userId, new ArrayList<>(fridge), req.diet(), req.exclude());
        ObjectNode day = NutritionService.dayOverview(userId, req.date());
        Targets targets = targets(day, req.meal());

        User user = UserRepository.findById(userId);
        String source = "templates";
        String notice = null;
        List<ObjectNode> recipes = null;
        if (AiAccess.hasAiAccess(user) && AppConfig.get().ai.configured && AiAccess.remainingTokens(user) >= AI_MIN_TOKENS) {
            try {
                recipes = withAi(req, user, catalog, fridge, targets);
                source = "ai";
            } catch (RuntimeException e) {
                notice = ClaudeProvider.describeAiError(e) + " Die Vorschläge kommen deshalb aus der Rezeptdatenbank.";
            }
        }
        if (recipes == null) recipes = withoutAi(req, catalog, fridge, targets);

        ObjectNode t = (ObjectNode) day.get("targets");
        ObjectNode eaten = (ObjectNode) day.get("totals");
        return Json.obj(
                "source", source,
                "notice", notice,
                "date", req.date(),
                "meal", req.meal(),
                "dayTarget", Json.obj("kcal", t.get("kcal"), "protein", t.get("protein"), "carbs", t.get("carbs"), "fat", t.get("fat")),
                "eaten", eaten,
                "remaining", targets.remaining(),
                "target", targets.meal(),
                "share", Math.round(targets.share() * 100),
                "openMeals", Json.arr(targets.openMeals()),
                "light", targets.light(),
                "recipes", Json.arr(recipes));
    }
}
