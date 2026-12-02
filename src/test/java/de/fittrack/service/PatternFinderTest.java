package de.fittrack.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Statistik der Insights: Effektgrößen, Permutationstest und Benjamini-Hochberg. */
class PatternFinderTest {

    private static List<Double> normal(SplittableRandom r, int n, double mean, double sd) {
        List<Double> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            // Box-Muller
            double u = 1 - r.nextDouble();
            double v = r.nextDouble();
            out.add(mean + sd * Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * v));
        }
        return out;
    }

    @Test
    void effektUndProzent() {
        PatternFinder.Comparison c = PatternFinder.compare(List.of(58.0, 60.0, 62.0), List.of(65.0, 67.0, 69.0), 1);
        assertEquals(60, c.meanA(), 1e-9);
        assertEquals(67, c.meanB(), 1e-9);
        assertEquals(-7, c.diff(), 1e-9);
        assertEquals(-7 / 67.0, c.relative(), 1e-9, "relativ zur Vergleichsgruppe");
        assertEquals(-3.5, c.cohensD(), 1e-9, "Differenz / gepoolte SD (2)");
        assertEquals(6, c.n());
    }

    @Test
    void permutationstestTrenntEchteVonZufaelligenUnterschieden() {
        SplittableRandom r = new SplittableRandom(3);
        PatternFinder.Comparison real = PatternFinder.compare(normal(r, 30, 58, 8), normal(r, 30, 67, 8), 11);
        assertTrue(real.p() < 0.01, "9 Punkte Unterschied bei SD 8 und 60 Tagen: " + real.p());

        int falseAlarms = 0;
        for (int i = 0; i < 40; i++) {
            PatternFinder.Comparison none = PatternFinder.compare(normal(r, 20, 60, 8), normal(r, 20, 60, 8), i);
            if (none.p() < 0.05) falseAlarms++;
        }
        assertTrue(falseAlarms <= 6, "ohne echten Unterschied etwa 5 % Fehlalarme: " + falseAlarms);
    }

    @Test
    void gleicheDatenGleichesErgebnis() {
        List<Double> a = List.of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0);
        List<Double> b = List.of(2.0, 3.0, 4.0, 5.0, 6.0, 7.0);
        assertEquals(PatternFinder.compare(a, b, 42).p(), PatternFinder.compare(a, b, 42).p());
        assertEquals(PatternFinder.seedOf("q1:recovery"), PatternFinder.seedOf("q1:recovery"));
    }

    @Test
    void benjaminiHochberg() {
        // Lehrbuchbeispiel: p = 0,01 0,02 0,03 0,04 0,05 bei m = 5 → alle q = 0,05
        assertArrayEquals(new double[] {0.05, 0.05, 0.05, 0.05, 0.05}, PatternFinder.benjaminiHochberg(new double[] {0.01, 0.02, 0.03, 0.04, 0.05}), 1e-12);
        // Reihenfolge der Eingabe bleibt, q ist monoton und nie größer als 1
        double[] q = PatternFinder.benjaminiHochberg(new double[] {0.8, 0.001, 0.04, 0.6});
        assertEquals(0.004, q[1], 1e-12);
        assertEquals(0.08, q[2], 1e-12);
        assertEquals(0.8, q[0], 1e-12);
        assertEquals(0.8, q[3], 1e-12);
    }

    @Test
    void median() {
        assertEquals(3, PatternFinder.median(List.of(5.0, 1.0, 3.0)), 1e-9);
        assertEquals(2.5, PatternFinder.median(List.of(4.0, 1.0, 2.0, 3.0)), 1e-9);
    }
}
