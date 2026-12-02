package de.fittrack.service.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.AiAccess;
import de.fittrack.service.FavoriteService;
import de.fittrack.service.FoodPhotoService;
import de.fittrack.service.FoodTextParser;
import de.fittrack.service.NutritionService;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.ai.PlanProvider;
import de.fittrack.service.telegram.TelegramClient.TelegramException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Essen per Telegram: Ein Foto oder ein Text („2 Brötchen mit Käse und ein Kaffee“) landet direkt im
 * Ernährungstagebuch. Erkannt wird mit dem günstigen Modell aus AI_FOOD_MODEL (Standard: Claude Haiku 5.5);
 * die Nährwerte rechnet wie immer der Server. Die Antwort nennt, was eingetragen wurde und wie viele kcal heute
 * noch offen sind, dazu Knöpfe: Rückgängig, andere Mahlzeit, als Favorit merken.
 *
 * Welche Nachricht ist Essen? Fragen und Grüße gehen ohne Umweg an den Coach. Prüfen lässt FitTrack nur Texte mit
 * Anzeichen für Essen (bekanntes Lebensmittel, Mengenangabe, „gegessen“ …); Haiku entscheidet dann endgültig.
 * Mit /essen lässt sich das Eintragen erzwingen. Fotos sind immer Essen.
 *
 * Fotos werden nur an die Claude API gegeben und nicht gespeichert. Ohne KI-Freigabe gibt es keine Fotoerkennung;
 * Text wird dann mit dem Stichwort-Abgleich eingetragen.
 */
public final class TelegramFood {

    private static final Logger LOG = Logger.getLogger(TelegramFood.class.getName());
    static final String PREFIX = "fl:";
    static final int MAX_TEXT = FoodTextParser.MAX_TEXT;
    private static final long MIN_TOKENS = 4000;
    private static final DateTimeFormatter COMPACT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN);
    private static final List<String> MEALS = List.of("breakfast", "lunch", "dinner", "snack");
    private static final java.util.Map<String, String> SHORT = java.util.Map.of(
            "breakfast", "Frühstück", "lunch", "Mittag", "dinner", "Abend", "snack", "Snack");

    private static final Pattern QUESTION_START = Pattern.compile(
            "^(wie|was|wann|warum|wieso|weshalb|welche[rsmn]?|wo|wer|soll|sollte|kann|könnte|darf|ist|sind|habe ich|hab ich|bin ich|gib|zeig|erkläre|hilf|hallo|hi|hey|moin|servus|danke|guten (morgen|tag|abend)|ok|okay)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern FOOD_HINT = Pattern.compile(
            "(gegessen|getrunken|gefrühstückt|esse|trinke|hatte|zum (frühstück|mittag|abend)|frühstück|mittagessen|abendessen|snack|\\d+\\s*(g|gramm|ml|l|stück|scheiben?|portion(en)?|tassen?|gläser|glas|becher|löffel|el|tl)\\b)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private TelegramFood() {
    }

    // ------------------------------------------------------------------ Einordnen

    /** Frage oder Gruß? Dann antwortet der Coach, ohne vorher Haiku zu fragen. */
    static boolean looksLikeQuestion(String text) {
        String t = text.strip();
        return t.contains("?") || QUESTION_START.matcher(t).find();
    }

    /** Spricht etwas dafür, dass der Text Essen beschreibt? */
    static boolean looksLikeFood(String text) {
        if (FOOD_HINT.matcher(text).find()) return true;
        return !FoodTextParser.parseWithoutAi(text, new ArrayList<>()).isEmpty();
    }

    /** Mahlzeit aus dem Text („zum Frühstück“), sonst nach Uhrzeit. */
    static String mealFor(String text, LocalTime time) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (t.contains("frühstück") || t.contains("fruehstueck")) return "breakfast";
        if (t.contains("mittag")) return "lunch";
        if (t.contains("abendessen") || t.contains("zum abend")) return "dinner";
        if (t.contains("snack") || t.contains("zwischendurch")) return "snack";
        if (time.isBefore(LocalTime.of(4, 0))) return "snack";
        if (time.isBefore(LocalTime.of(10, 30))) return "breakfast";
        if (time.isBefore(LocalTime.of(14, 30))) return "lunch";
        if (time.isBefore(LocalTime.of(17, 0))) return "snack";
        if (time.isBefore(LocalTime.of(21, 30))) return "dinner";
        return "snack";
    }

    private static boolean aiAvailable(User user) {
        return AiAccess.hasAiAccess(user) && AppConfig.get().ai.configured && AiAccess.remainingTokens(user) >= MIN_TOKENS;
    }

    private static PlanProvider.Options haiku(User user) {
        PlanProvider.Options options = new PlanProvider.Options();
        options.model = AppConfig.get().ai.foodModel;
        options.effort = "low";
        options.maxTokens = Math.min(3000, AiAccess.remainingTokens(user));
        options.onUsage = (usage, model) -> AiAccess.recordUsage(user.id(), "telegram_food", usage, model);
        return options;
    }

    // ------------------------------------------------------------------ Text

    /**
     * Text eines verbundenen Nutzers: Essen eintragen oder an den Coach geben.
     *
     * @param force true bei /essen: immer als Essen behandeln
     */
    public static void handleText(long userId, long chatId, String text, boolean force) {
        String t = text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;
        if (!force && (looksLikeQuestion(t) || !looksLikeFood(t))) {
            TelegramCoach.ask(userId, chatId, t);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        TelegramCoach.submit(userId, chatId, () -> processText(userId, chatId, t, force, now));
    }

    static void processText(long userId, long chatId, String text, boolean force, LocalDateTime now) {
        User user = UserRepository.findById(userId);
        if (user == null) return;
        List<FoodTextParser.Match> matches = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();
        String meal = null;
        String dish = null;
        boolean parsed = false;
        if (aiAvailable(user)) {
            ScheduledFuture<?> typing = TelegramCoach.typing(chatId);
            try {
                ObjectNode r = ClaudeProvider.parseTelegramFood(text, FoodTextParser.catalogForAi(), haiku(user));
                if (!force && "other".equals(Json.str(r, "intent"))) {
                    typing.cancel(false);
                    TelegramCoach.ask(userId, chatId, text, false);
                    return;
                }
                for (JsonNode it : Json.arrOrEmpty(r, "items")) {
                    double grams = Js.number(it.get("grams"));
                    if (!Double.isFinite(grams) || grams <= 0) continue;
                    matches.add(new FoodTextParser.Match(Json.str(it, "text"), Json.str(it, "foodId"), Math.min(3000, Math.max(1, Math.round(grams)))));
                }
                for (JsonNode u : Json.arrOrEmpty(r, "unmatched")) if (u.isTextual() && !u.asText().isBlank()) unmatched.add(u.asText());
                String m = Json.str(r, "meal");
                if (MEALS.contains(m)) meal = m;
                dish = Json.str(r, "dish");
                parsed = true;
            } catch (RuntimeException e) {
                LOG.warning("[Telegram] Essen nicht erkannt: " + e.getMessage());
            } finally {
                typing.cancel(false);
            }
        }
        if (!parsed) {
            unmatched.clear();
            matches = FoodTextParser.parseWithoutAi(text, unmatched);
            if (matches.isEmpty() && !force) {
                TelegramCoach.ask(userId, chatId, text, false);
                return;
            }
        }
        if (meal == null) meal = mealFor(text, now.toLocalTime());
        log(userId, chatId, TelegramCheckin.checkinDate(now), meal, dish, FoodTextParser.enrich(userId, matches), unmatched);
    }

    // ------------------------------------------------------------------ Foto

    /** Foto (mit optionaler Bildunterschrift) eines verbundenen Nutzers. */
    public static void handlePhoto(long userId, long chatId, JsonNode sizes, String caption) {
        LocalDateTime now = LocalDateTime.now();
        TelegramCoach.submit(userId, chatId, () -> processPhoto(userId, chatId, sizes, caption, now));
    }

    /** Größte Fassung, die FitTrack annimmt (Telegram schickt mehrere Größen, die größte meist 1.280 Pixel). */
    static JsonNode bestSize(JsonNode sizes) {
        JsonNode best = null;
        for (JsonNode s : sizes) {
            if (Math.max(s.path("width").asInt(), s.path("height").asInt()) > 2000) continue;
            if (s.path("file_size").asLong(0) > FoodPhotoService.MAX_BYTES) continue;
            if (best == null || s.path("width").asInt() > best.path("width").asInt()) best = s;
        }
        return best;
    }

    static void processPhoto(long userId, long chatId, JsonNode sizes, String caption, LocalDateTime now) {
        User user = UserRepository.findById(userId);
        if (user == null) return;
        try {
            FoodPhotoService.assertAvailable(user);
        } catch (HttpError e) {
            TelegramClient.sendMessage(chatId, "🔒 " + TelegramMessages.esc(e.getMessage()));
            return;
        }
        JsonNode size = bestSize(sizes);
        if (size == null) {
            TelegramClient.sendMessage(chatId, "📷 Das Foto ist zu groß. Schick es bitte noch einmal als normales Foto (nicht als Datei).");
            return;
        }
        ScheduledFuture<?> typing = TelegramCoach.typing(chatId);
        ObjectNode result;
        try {
            byte[] bytes = TelegramClient.download(TelegramClient.filePath(size.get("file_id").asText()), FoodPhotoService.MAX_BYTES);
            FoodPhotoService.Photo photo = FoodPhotoService.fromBytes(bytes);
            String note = caption == null ? null : caption.length() > FoodPhotoService.MAX_NOTE ? caption.substring(0, FoodPhotoService.MAX_NOTE) : caption;
            result = FoodPhotoService.recognize(user, photo, note, AppConfig.get().ai.foodModel, "telegram_food");
        } catch (HttpError e) {
            TelegramClient.sendMessage(chatId, "⚠️ " + TelegramMessages.esc(e.getMessage()));
            return;
        } catch (TelegramException e) {
            TelegramClient.sendMessage(chatId, "⚠️ Das Foto ließ sich nicht von Telegram laden. Versuch es bitte noch einmal.");
            return;
        } finally {
            typing.cancel(false);
        }
        if (!result.path("isFood").asBoolean(true)) {
            TelegramClient.sendMessage(chatId, "🤔 " + TelegramMessages.esc(Json.str(result, "notice")));
            return;
        }
        List<String> unmatched = new ArrayList<>();
        for (JsonNode u : Json.arrOrEmpty(result, "unmatched")) unmatched.add(u.asText());
        log(userId, chatId, TelegramCheckin.checkinDate(now), mealFor(caption, now.toLocalTime()), Json.str(result, "dish"),
                (ArrayNode) result.get("items"), unmatched);
    }

    // ------------------------------------------------------------------ Eintragen und antworten

    /** Trägt die erkannten Lebensmittel ein und antwortet mit Übersicht, offenen kcal und Knöpfen. */
    static void log(long userId, long chatId, String date, String meal, String dish, ArrayNode items, List<String> unmatched) {
        if (items.isEmpty()) {
            TelegramClient.sendMessage(chatId, TelegramMessages.foodNotRecognized(unmatched));
            return;
        }
        String batch = Crypto.randomToken(6);
        List<ObjectNode> entries = new ArrayList<>();
        for (JsonNode it : items) {
            ObjectNode e = Json.obj("date", date, "meal", meal, "source", "telegram", "foodRef", it.get("foodRef"), "name", it.get("name"),
                    "grams", it.get("grams"), "per100", it.get("per100"), "batch", batch);
            for (String k : List.of("kcal", "protein", "carbs", "fat")) if (it.has(k)) e.set(k, it.get(k));
            if (entries.isEmpty()) {
                if (dish != null && !dish.isBlank()) e.put("dish", dish.length() > 60 ? dish.substring(0, 60) : dish);
                if (!unmatched.isEmpty()) e.set("unmatched", Json.arr(unmatched));
            }
            entries.add(e);
        }
        NutritionRepository.addLogEntries(userId, entries);
        View v = render(userId, date, batch);
        TelegramClient.sendMessage(chatId, v.html(), v.markup());
    }

    record View(String html, ObjectNode markup) {
    }

    private static List<ObjectNode> batchEntries(long userId, String date, String batch) {
        List<ObjectNode> out = new ArrayList<>();
        for (ObjectNode e : NutritionRepository.listLogEntries(userId, date)) if (batch.equals(Json.str(e, "batch"))) out.add(e);
        return out;
    }

    private static String data(String action, String date, String batch, String extra) {
        return PREFIX + action + ":" + LocalDate.parse(date).format(COMPACT) + ":" + batch + (extra == null ? "" : ":" + extra);
    }

    /** Nachricht zu einem Eintrag (auch nach Änderungen über die Knöpfe). */
    static View render(long userId, String date, String batch) {
        List<ObjectNode> entries = batchEntries(userId, date, batch);
        ObjectNode day = NutritionService.dayOverview(userId, date);
        if (entries.isEmpty()) return new View(TelegramMessages.foodUndone(day.get("battery"), dayLabel(date)), null);
        String meal = entries.get(0).get("meal").asText();
        String dish = Json.str(entries.get(0), "dish");
        List<String> unmatched = new ArrayList<>();
        for (JsonNode u : Json.arrOrEmpty(entries.get(0), "unmatched")) unmatched.add(u.asText());
        boolean favorite = entries.get(0).path("favoriteSaved").asBoolean(false);
        String html = TelegramMessages.foodLogged(Constants.MEALS.get(meal).asText(), dish, entries, unmatched, day.get("battery"), dayLabel(date));

        ArrayNode rows = Json.arr();
        rows.add(Json.arrOf(
                Json.obj("text", "↩️ Rückgängig", "callback_data", data("u", date, batch, null)),
                Json.obj("text", favorite ? "⭐ Gemerkt" : "⭐ Als Favorit", "callback_data", data(favorite ? "n" : "f", date, batch, null))));
        ArrayNode meals = Json.arr();
        for (String m : MEALS) meals.add(Json.obj("text", (m.equals(meal) ? "✓ " : "") + SHORT.get(m), "callback_data", data("m", date, batch, m)));
        rows.add(meals);
        return new View(html, Json.obj("inline_keyboard", rows));
    }

    /** null für heute, sonst z. B. „Sonntag, 15. November“. */
    private static String dayLabel(String date) {
        return date.equals(Dates.todayIso()) ? null : LocalDate.parse(date).format(DAY);
    }

    /**
     * Knöpfe unter einem Eintrag: u = rückgängig, m = andere Mahlzeit, f = als Favorit merken, n = nichts.
     *
     * @return Text für die kurze Einblendung (oder null)
     */
    public static String handleCallback(long userId, long chatId, long messageId, String callbackData) {
        String[] p = callbackData.substring(PREFIX.length()).split(":");
        if (p.length < 3) return "Unbekannter Knopf.";
        String action = p[0];
        String date;
        try {
            date = LocalDate.parse(p[1], COMPACT).toString();
        } catch (RuntimeException e) {
            return "Unbekannter Knopf.";
        }
        String batch = p[2];
        if (action.equals("n")) return "Schon gemerkt.";
        List<ObjectNode> entries = batchEntries(userId, date, batch);
        if (entries.isEmpty()) {
            View v = render(userId, date, batch);
            TelegramClient.editMessage(chatId, messageId, v.html(), v.markup());
            return "Dieser Eintrag ist nicht mehr im Tagebuch.";
        }
        String toast;
        switch (action) {
            case "u" -> {
                for (ObjectNode e : entries) NutritionRepository.deleteLogEntry(userId, e.get("id").asLong());
                toast = "Entfernt";
            }
            case "m" -> {
                String meal = p.length > 3 ? p[3] : null;
                if (!MEALS.contains(meal)) return "Unbekannte Mahlzeit.";
                for (ObjectNode e : entries) NutritionRepository.updateLogEntry(userId, e.get("id").asLong(), meal, Json.obj());
                toast = "Verschoben: " + Constants.MEALS.get(meal).asText();
            }
            case "f" -> {
                toast = saveFavorite(userId, entries);
                if (toast.startsWith("Als Lieblings")) {
                    for (ObjectNode e : entries) NutritionRepository.updateLogEntry(userId, e.get("id").asLong(), null, Json.obj("favoriteSaved", true));
                }
            }
            default -> {
                return "Unbekannter Knopf.";
            }
        }
        View v = render(userId, date, batch);
        TelegramClient.editMessage(chatId, messageId, v.html(), v.markup());
        return toast;
    }

    /** Ein Lebensmittel wird Lieblingslebensmittel, mehrere werden ein Lieblingsgericht. */
    private static String saveFavorite(long userId, List<ObjectNode> entries) {
        try {
            if (entries.size() == 1) {
                ObjectNode e = entries.get(0);
                FavoriteService.addFood(userId, Json.obj("foodRef", e.get("foodRef"), "grams", e.get("grams")));
                return "Als Lieblingslebensmittel gemerkt";
            }
            String dish = Json.str(entries.get(0), "dish");
            String meal = entries.get(0).get("meal").asText();
            String title = dish != null && dish.length() >= 2 ? dish : Constants.MEALS.get(meal).asText() + " vom " + LocalDate.parse(entries.get(0).get("date").asText())
                    .format(DateTimeFormatter.ofPattern("d.M.", Locale.GERMAN));
            ArrayNode items = Json.arr();
            for (ObjectNode e : entries) items.add(Json.obj("foodRef", e.get("foodRef"), "grams", e.get("grams")));
            FavoriteService.addMeal(userId, Json.obj("title", title, "meal", meal, "items", items));
            return "Als Lieblingsgericht gemerkt";
        } catch (HttpError e) {
            return e.getMessage();
        }
    }
}
