package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.function.Consumer;

/**
 * Ein Plan-Generator: Claude (KI) oder der Vorlagen-Generator (ohne KI).
 * Beide liefern dasselbe JSON-Format ({@link Schemas}) und durchlaufen dieselbe Prüfung ({@link Validators}).
 */
public interface PlanProvider {

    String id();

    String label();

    /** Modell-ID oder null (ohne KI). */
    String model();

    ObjectNode generateTrainingPlan(TrainingInput input, Options options) throws Exception;

    ObjectNode generateMealPlan(MealInput input, Options options) throws Exception;

    /**
     * Vorgaben für einen Trainingsplan (vom Server geprüft und berechnet).
     *
     * @param eventDate null ohne Wettkampf
     * @param planStart Montag, an dem Woche 1 beginnt
     */
    record TrainingInput(String goal, String level, String startDate, String eventDate, int weeks, List<Integer> days, String planStart, Mix mix) {
        public TrainingInput(String goal, String level, String startDate, String eventDate, int weeks, List<Integer> days, String planStart) {
            this(goal, level, startDate, eventDate, weeks, days, planStart, null);
        }
    }

    /**
     * Individueller Plan (Ziel „mix“): gewählte Sportarten in fester Reihenfolge, optional eine andere Sportart mit Namen
     * (z. B. „Klettern“) und ein freier Wunsch für die KI.
     */
    record Mix(List<String> sports, String other, String wish) {
        /** Reihenfolge, in der die Sportarten auf die Woche verteilt werden. */
        public static final List<String> ORDER = List.of("strength", "run", "bike", "swim", "walk", "mobility");

        /** Erlaubte Sportarten im Plan (Mobilität ist immer erlaubt, „other“ nur mit Namen). */
        public java.util.Set<String> allowed() {
            java.util.Set<String> out = new java.util.LinkedHashSet<>(sports);
            out.add("mobility");
            if (other != null) out.add("other");
            return out;
        }

        public com.fasterxml.jackson.databind.node.ObjectNode json() {
            return de.fittrack.lib.Json.obj("sports", de.fittrack.lib.Json.arr(sports), "other", other, "wish", wish);
        }

        public static Mix fromJson(com.fasterxml.jackson.databind.JsonNode n) {
            if (n == null || !n.isObject()) return null;
            List<String> sports = new java.util.ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode s : de.fittrack.lib.Json.arrOrEmpty(n, "sports")) sports.add(s.asText());
            return new Mix(sports, de.fittrack.lib.Json.str(n, "other"), de.fittrack.lib.Json.str(n, "wish"));
        }
    }

    /** Vorgaben für einen Essensplan: Ziele je Tag [{ date, kcal, protein }]. */
    record MealInput(List<ObjectNode> days, String diet, int mealsPerDay, List<String> exclude) {
    }

    /** Verbrauch einer API-Antwort laut usage-Feld. */
    record TokenUsage(long inputTokens, long cacheCreationInputTokens, long cacheReadInputTokens, long outputTokens) {
    }

    @FunctionalInterface
    interface UsageListener {
        void onUsage(TokenUsage usage, String model);
    }

    /** Optionen eines Aufrufs (wie das options-Objekt im Original). */
    final class Options {
        public Consumer<ObjectNode> onProgress = p -> { };
        public UsageListener onUsage = (u, m) -> { };
        public StreamSignal signal = new StreamSignal();
        public List<String> feedback = List.of();
        /** Bisheriger Verlauf beim Neuplanen (Replan), als kurze Stichpunkte für den Prompt. */
        public List<String> context = List.of();
        /** Trainingsort und Erfahrungswerte zum Wetter (Stichpunkte für den Prompt). */
        public List<String> environment = List.of();
        public long maxTokens;
        /** Nur Essenspläne mit KI: erlaubte Lebensmittel und Aufteilung der Mahlzeiten. */
        public List<ObjectNode> foods = List.of();
        public List<MealGenerator.Share> split = List.of();
        /** Nur Essenspläne mit KI: Lieblingsgerichte, -lebensmittel und Gerichte der Vorwoche als Zeilen für den Prompt. */
        public List<String> favoriteLines = List.of();
        /** Anderes Modell bzw. andere Gründlichkeit als in der Konfiguration (z. B. Haiku für Essen aus Telegram). */
        public String model;
        public String effort;

        public Options copy() {
            Options o = new Options();
            o.onProgress = onProgress;
            o.onUsage = onUsage;
            o.signal = signal;
            o.feedback = feedback;
            o.context = context;
            o.environment = environment;
            o.maxTokens = maxTokens;
            o.foods = foods;
            o.split = split;
            o.favoriteLines = favoriteLines;
            o.model = model;
            o.effort = effort;
            return o;
        }
    }
}
