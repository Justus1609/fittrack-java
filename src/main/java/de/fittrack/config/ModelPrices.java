package de.fittrack.config;

import java.util.Map;

/** Preise in US-Dollar pro 1 Mio. Tokens (Eingabe / Ausgabe) für die Kostenschätzung im Admin-Bereich. */
public final class ModelPrices {

    public record Price(double input, double output) {
    }

    public static final Map<String, Price> PRICES = Map.of(
            "claude-sonnet-5", new Price(2, 10),
            "claude-sonnet-5-5", new Price(2, 10),
            "claude-haiku-5-5", new Price(0.1, 0.5),
            "claude-opus-5-5", new Price(4, 20));

    private ModelPrices() {
    }
}
