package de.fittrack.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.Json;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Port von server/tests/calculations.test.js. */
class CalculationsTest {

    @Test
    void grundumsatzNachMifflinStJeor() {
        // 10 × 80 + 6,25 × 180 − 5 × 30 + 5 = 1780
        assertEquals(1780, Calculations.basalMetabolicRate(80, 180, 30, "male", null));
        // 10 × 60 + 6,25 × 165 − 5 × 25 − 161 = 1345,25
        assertEquals(1345.25, Calculations.basalMetabolicRate(60, 165, 25, "female", null));
        // Divers mit Mittelwert liegt genau dazwischen
        double m = Calculations.basalMetabolicRate(70, 175, 30, "male", null);
        double f = Calculations.basalMetabolicRate(70, 175, 30, "female", null);
        assertEquals((m + f) / 2, Calculations.basalMetabolicRate(70, 175, 30, "diverse", "average"));
    }

    @Test
    void kalorienzielNieUnterGrundumsatzBzw1200Kcal() {
        ObjectNode t = Calculations.nutritionTargets(45, 150, 60, "female", null, "sedentary", "lose", 0);
        assertTrue(t.get("kcal").asInt() >= 1200);
        assertTrue(t.get("breakdown").get("floorApplied").asBoolean());
    }

    @Test
    void kalorienzielTrainingUndZielWerdenAddiertMakrosErgebenDieKalorien() {
        ObjectNode base = Calculations.nutritionTargets(80, 180, 30, "male", null, "sedentary", "maintain", 0);
        ObjectNode withTraining = Calculations.nutritionTargets(80, 180, 30, "male", null, "sedentary", "maintain", 500);
        assertEquals(Math.round(1780 * 1.2), base.get("kcal").asLong());
        assertEquals(500, withTraining.get("kcal").asInt() - base.get("kcal").asInt());
        int macroKcal = base.get("protein").asInt() * 4 + base.get("carbs").asInt() * 4 + base.get("fat").asInt() * 9;
        assertTrue(Math.abs(macroKcal - base.get("kcal").asInt()) < 15);
    }

    @Test
    void trainingskalorienNettoMetMinus1Bei70Kg() {
        assertEquals(Math.round(7.3 * 70), Calculations.estimateWorkoutKcal("run", "locker", 60, 70));
    }

    @Test
    void fitnessalterMedianwertErgibtDasEigeneAlterHoehereVo2maxEinJuengeres() {
        assertEquals(35, Calculations.fitnessAge(42.4, "male", null));
        assertEquals(35, Calculations.fitnessAge(30.2, "female", null));
        assertTrue(Calculations.fitnessAge(55, "male", null) < 25);
        assertTrue(Calculations.fitnessAge(25, "male", null) > 70);
        assertTrue(Calculations.fitnessAge(90, "male", null) >= 18);
    }

    @Test
    void vo2maxSchaetzungAusRuhepulsUthFormel() {
        // HFmax = 208 − 0,7 × 30 = 187 → 15,3 × 187 / 60 = 47,7
        assertEquals(47.7, Calculations.estimateVo2maxFromRestingHr(30, 60));
    }

    @Test
    void energielevelBleibtZwischen0Und100UndReagiertAufSchlafUndBelastung() {
        ObjectNode rested = Calculations.energyLevel(8.5, 70.0, 60.0, 50.0, 53.0, 0, 0);
        ObjectNode tired = Calculations.energyLevel(4.0, 40.0, 60.0, 62.0, 53.0, 200, 150);
        assertEquals(100, rested.get("current").asInt());
        assertTrue(tired.get("current").asInt() < 25);
        assertTrue(tired.get("current").asInt() >= 0);
        assertEquals("Erschöpft", tired.get("label").asText());
    }

    @Test
    void kcalBatteryRestwertUndUeberschuss() {
        assertEquals(Json.obj("target", 2000, "intake", 1500, "remaining", 500, "deviation", -500, "percent", 25, "status", "ok"),
                NutritionService.battery(2000, 1500));
        assertEquals("over", NutritionService.battery(2000, 2300).get("status").asText());
        assertEquals("open", NutritionService.battery(2000, 400).get("status").asText());
    }

    @Test
    void trainingsempfehlungIntensitaetUndMinutenRichtenSichNachDemEnergielevel() {
        ObjectNode full = Calculations.trainingRecommendation(100, 0);
        assertEquals("hart", full.get("maxIntensity").asText());
        assertEquals(180, full.get("budget").asInt());
        assertEquals(90, full.get("minutes").get("hart").asInt());
        assertEquals(180, full.get("minutes").get("locker").asInt());

        ObjectNode medium = Calculations.trainingRecommendation(55, 0);
        assertEquals("mittel", medium.get("maxIntensity").asText());
        assertEquals(0, medium.get("minutes").get("hart").asInt());
        assertTrue(medium.get("minutes").get("mittel").asInt() > 0);

        ObjectNode low = Calculations.trainingRecommendation(30, 0);
        assertEquals("locker", low.get("maxIntensity").asText());
        assertEquals(0, low.get("minutes").get("mittel").asInt());
        assertEquals(0, low.get("minutes").get("hart").asInt());

        ObjectNode empty = Calculations.trainingRecommendation(10, 0);
        assertTrue(empty.get("maxIntensity").isNull());
        assertEquals("rest", empty.get("level").asText());
    }

    @Test
    void trainingsempfehlungBereitsAbsolviertesTrainingVerbrauchtDasTagesbudget() {
        ObjectNode before = Calculations.trainingRecommendation(80, 0);
        ObjectNode after = Calculations.trainingRecommendation(80, 100);
        assertEquals(before.get("remaining").asInt() - 100, after.get("remaining").asInt());
        assertTrue(after.get("minutes").get("locker").asInt() < before.get("minutes").get("locker").asInt());
    }

    @Test
    void abgleichMitDemPlanZuHarteEinheitBeiNiedrigemEnergielevelWirdErkannt() {
        List<ObjectNode> intervals = List.of(Json.obj("intensity", "hart", "durationMin", 50));
        assertEquals("ok", Calculations.checkPlannedAgainstRecommendation(intervals, Calculations.trainingRecommendation(90, 0)).get("status").asText());
        assertEquals("reduce", Calculations.checkPlannedAgainstRecommendation(intervals, Calculations.trainingRecommendation(40, 0)).get("status").asText());
        assertEquals("none", Calculations.checkPlannedAgainstRecommendation(List.of(), Calculations.trainingRecommendation(40, 0)).get("status").asText());
    }
}
