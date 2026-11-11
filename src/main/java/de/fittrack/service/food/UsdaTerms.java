package de.fittrack.service.food;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Übersetzt deutsche Suchbegriffe ins Englische, weil USDA FoodData Central nur englische Namen
 * kennt („Haferflocken“ → „oats“). Englische Begriffe bleiben unverändert (Port von usdaTerms.js).
 *
 * Das Wörterbuch (food/usda-terms.json) ist unverändert aus dem Original übernommen.
 * Schlüssel sind normalisiert wie in normalizeText(); ein leerer Wert bedeutet: Wort weglassen.
 */
public final class UsdaTerms {

    private static final Map<String, String> TERMS = load();
    /** Häufige deutsche Endungen, falls die Grundform im Wörterbuch steht („Bananen“ → „banane“). */
    private static final List<String> SUFFIXES = List.of("n", "en", "e", "s", "er");
    private static final Pattern SPLIT = Pattern.compile("[\\s\\u000B\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF,]+");

    private UsdaTerms() {
    }

    private static Map<String, String> load() {
        try (InputStream in = UsdaTerms.class.getResourceAsStream("/food/usda-terms.json")) {
            if (in == null) throw new IllegalStateException("usda-terms.json fehlt");
            JsonNode node = Json.MAPPER.readTree(in);
            Map<String, String> map = new HashMap<>();
            node.properties().forEach(e -> map.put(e.getKey(), e.getValue().asText()));
            return map;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String translateWord(String word) {
        if (TERMS.containsKey(word)) return TERMS.get(word);
        for (String suffix : SUFFIXES) {
            String stem = word.length() >= suffix.length() ? word.substring(0, word.length() - suffix.length()) : "";
            if (word.endsWith(suffix) && stem.length() >= 3 && TERMS.containsKey(stem)) return TERMS.get(stem);
        }
        return word;
    }

    /** Englischer Suchbegriff für USDA. */
    public record Query(String query, boolean translated) {
    }

    public static Query toUsdaQuery(String input) {
        List<String> words = new ArrayList<>();
        for (String w : SPLIT.split(LocalFoodProvider.normalizeText(input))) if (!w.isEmpty()) words.add(w);
        String original = String.join(" ", words);
        List<String> parts = new ArrayList<>();
        for (String w : words) {
            String t = translateWord(w);
            if (!t.isEmpty()) parts.add(t);
        }
        String query = Js.trim(String.join(" ", parts));
        if (query.isEmpty()) query = original;
        return new Query(query, !query.equals(original));
    }
}
