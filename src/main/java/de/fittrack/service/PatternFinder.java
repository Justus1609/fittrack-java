package de.fittrack.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Statistik hinter den Insights: Unterscheidet sich ein Wert (z. B. die Erholung am nächsten Morgen) zwischen
 * zwei Gruppen von Tagen (mit/ohne Koffein, viel/wenig Stress) mehr, als der Zufall erklären würde?
 *
 * Bewusst einfache, nachvollziehbare Verfahren ohne Bibliothek:
 * <ul>
 *   <li><b>Effekt</b>: Differenz der Mittelwerte, relativ zur Vergleichsgruppe in Prozent, und Cohens d
 *       (Differenz geteilt durch die gepoolte Standardabweichung). d ab 0,2 gilt als kleiner, ab 0,5 als mittlerer Effekt.</li>
 *   <li><b>Permutationstest</b> (zweiseitig): Die Gruppenzugehörigkeit wird 2.000-mal zufällig gemischt. Der p-Wert ist der
 *       Anteil der Mischungen, deren Differenz mindestens so groß ist wie die echte. Setzt keine Normalverteilung voraus und
 *       funktioniert auch mit wenigen Tagen. Der Zufall hat einen festen Startwert, gleiche Daten geben dasselbe Ergebnis.</li>
 *   <li><b>Benjamini-Hochberg</b>: Bei vielen Fragen × Zielwerten fallen sonst zufällig einige Tests „auffällig“ aus.
 *       Die Korrektur begrenzt den erwarteten Anteil falscher Funde (False Discovery Rate) über alle Tests.</li>
 * </ul>
 * Ein Fund ist ein Zusammenhang, kein Beweis für Ursache und Wirkung.
 */
public final class PatternFinder {

    static final int PERMUTATIONS = 2000;

    private PatternFinder() {
    }

    /** Ergebnis eines Gruppenvergleichs: a = Gruppe „Ja“/„hoch“, b = Vergleichsgruppe. */
    public record Comparison(int nA, int nB, double meanA, double meanB, double diff, double relative, double cohensD, double p) {
        public int n() {
            return nA + nB;
        }
    }

    public static double mean(List<Double> values) {
        double s = 0;
        for (double v : values) s += v;
        return values.isEmpty() ? Double.NaN : s / values.size();
    }

    static double variance(List<Double> values, double mean) {
        if (values.size() < 2) return 0;
        double s = 0;
        for (double v : values) s += (v - mean) * (v - mean);
        return s / (values.size() - 1);
    }

    /** Median (bei gerader Anzahl der Mittelwert der beiden mittleren Werte). */
    public static double median(List<Double> values) {
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int n = sorted.size();
        if (n == 0) return Double.NaN;
        return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2;
    }

    /** Vergleicht zwei Gruppen; seed macht den Permutationstest reproduzierbar. */
    public static Comparison compare(List<Double> a, List<Double> b, long seed) {
        double meanA = mean(a);
        double meanB = mean(b);
        double diff = meanA - meanB;
        double pooled = Math.sqrt(((a.size() - 1) * variance(a, meanA) + (b.size() - 1) * variance(b, meanB)) / Math.max(1, a.size() + b.size() - 2));
        double d = pooled > 0 ? diff / pooled : 0;
        double relative = meanB != 0 ? diff / Math.abs(meanB) : 0;
        return new Comparison(a.size(), b.size(), meanA, meanB, diff, relative, d, permutationP(a, b, seed));
    }

    /** Zweiseitiger Permutationstest auf die Differenz der Mittelwerte; (Treffer + 1) / (Mischungen + 1). */
    static double permutationP(List<Double> a, List<Double> b, long seed) {
        int nA = a.size();
        int n = nA + b.size();
        if (nA == 0 || b.isEmpty()) return 1;
        double[] pool = new double[n];
        double total = 0;
        for (int i = 0; i < nA; i++) pool[i] = a.get(i);
        for (int i = 0; i < b.size(); i++) pool[nA + i] = b.get(i);
        for (double v : pool) total += v;
        double observed = Math.abs(mean(a) - mean(b));
        double tolerance = 1e-9 * Math.max(1, observed);
        SplittableRandom random = new SplittableRandom(seed);
        int hits = 0;
        for (int round = 0; round < PERMUTATIONS; round++) {
            // Teil-Fisher-Yates: nur die ersten nA Plätze zufällig füllen reicht für die Summe der Gruppe a
            double sumA = 0;
            for (int i = 0; i < nA; i++) {
                int j = i + random.nextInt(n - i);
                double t = pool[i];
                pool[i] = pool[j];
                pool[j] = t;
                sumA += pool[i];
            }
            double diff = Math.abs(sumA / nA - (total - sumA) / (n - nA));
            if (diff >= observed - tolerance) hits++;
        }
        return (hits + 1.0) / (PERMUTATIONS + 1.0);
    }

    /**
     * Benjamini-Hochberg: aus p-Werten werden q-Werte. Ein Test mit q ≤ 0,1 gehört zu einer Menge von Funden,
     * von denen im Erwartungswert höchstens 10 % zufällig sind.
     */
    public static double[] benjaminiHochberg(double[] p) {
        int m = p.length;
        Integer[] order = new Integer[m];
        for (int i = 0; i < m; i++) order[i] = i;
        Arrays.sort(order, (x, y) -> Double.compare(p[x], p[y]));
        double[] q = new double[m];
        double running = 1;
        for (int rank = m; rank >= 1; rank--) {
            int i = order[rank - 1];
            running = Math.min(running, p[i] * m / rank);
            q[i] = Math.min(1, running);
        }
        return q;
    }

    /** Fester Startwert aus einem Text (z. B. "q12:recovery"), damit jeder Test seinen eigenen, gleichbleibenden Zufall hat. */
    public static long seedOf(String key) {
        long h = 1125899906842597L;
        for (int i = 0; i < key.length(); i++) h = 31 * h + key.charAt(i);
        return h;
    }
}
