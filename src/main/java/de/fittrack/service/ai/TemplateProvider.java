package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.lib.Json;
import de.fittrack.service.food.LocalFoodProvider;

/**
 * Vorlagen-Generator: regelbasiert, ohne KI, ohne Kosten. Für alle Nutzer ohne Freigabe
 * und als Ersatz, falls die KI-API ausfällt oder einen ungültigen Plan liefert.
 */
public final class TemplateProvider implements PlanProvider {

    public static final TemplateProvider INSTANCE = new TemplateProvider();

    private TemplateProvider() {
    }

    @Override
    public String id() {
        return "template";
    }

    @Override
    public String label() {
        return "Vorlagen-Generator (ohne KI)";
    }

    @Override
    public String model() {
        return null;
    }

    private static void waitAWhile(StreamSignal signal) {
        int delay = AppConfig.get().mockAiDelayMs;
        if (delay <= 0) return;
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StreamSignal.AbortedException();
        }
        signal.throwIfAborted();
    }

    @Override
    public ObjectNode generateTrainingPlan(TrainingInput input, Options options) {
        options.onProgress.accept(Json.obj("message", "Plan wird aus Trainingsvorlagen zusammengestellt …", "progress", 0.5));
        waitAWhile(options.signal);
        return TrainingGenerator.generateTrainingPlan(input.goal(), input.level(), input.startDate(), input.eventDate(), input.weeks(), input.days(),
                input.mix());
    }

    @Override
    public ObjectNode generateMealPlan(MealInput input, Options options) {
        options.onProgress.accept(Json.obj("message", "Rezepte werden ausgewählt und skaliert …", "progress", 0.5));
        waitAWhile(options.signal);
        return MealGenerator.generateMealPlan(input.days(), input.diet(), input.mealsPerDay(), input.exclude(),
                LocalFoodProvider.catalog(), Math::random);
    }
}
