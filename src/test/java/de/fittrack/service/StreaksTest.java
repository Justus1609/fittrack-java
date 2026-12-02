package de.fittrack.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Serien aus Kalendertagen: Tage in Folge (Ernährung) und Wochen in Folge (Training). */
class StreaksTest {

    /** Ein Donnerstag; die Woche beginnt am Montag, 9. November. */
    private static final String TODAY = "2026-11-12";

    private static void assertStreak(int current, int best, Streaks.Streak streak) {
        assertEquals(current, streak.current(), "aktuelle Serie");
        assertEquals(best, streak.best(), "längste Serie");
    }

    @Test
    void ohneEintraegeGibtEsKeineSerie() {
        assertStreak(0, 0, Streaks.daily(List.of(), TODAY));
        assertStreak(0, 0, Streaks.weekly(List.of(), TODAY, 2));
    }

    @Test
    void tageInFolgeZaehlenBisHeute() {
        assertStreak(1, 1, Streaks.daily(List.of("2026-11-12"), TODAY));
        assertStreak(3, 3, Streaks.daily(List.of("2026-11-10", "2026-11-11", "2026-11-12"), TODAY));
    }

    @Test
    void werGesternEingetragenHatHatHeuteNochZeit() {
        assertStreak(2, 2, Streaks.daily(List.of("2026-11-10", "2026-11-11"), TODAY));
    }

    @Test
    void nachEinemTagPauseIstDieSerieGerissenDerRekordBleibt() {
        assertStreak(0, 3, Streaks.daily(List.of("2026-11-08", "2026-11-09", "2026-11-10"), TODAY));
        assertStreak(1, 3, Streaks.daily(List.of("2026-11-08", "2026-11-09", "2026-11-10", "2026-11-12"), TODAY));
    }

    @Test
    void serieLaeuftUeberMonatsgrenzen() {
        assertStreak(4, 4, Streaks.daily(List.of("2026-10-30", "2026-10-31", "2026-11-01", "2026-11-02"), "2026-11-02"));
    }

    @Test
    void doppelteUndKuenftigeTageZaehlenNicht() {
        assertStreak(2, 2, Streaks.daily(List.of("2026-11-11", "2026-11-11", "2026-11-12", "2026-11-13", "2026-11-14"), TODAY));
    }

    @Test
    void eineWocheZaehltAbZweiTrainingstagen() {
        // Diese Woche: Montag und Mittwoch
        assertStreak(1, 1, Streaks.weekly(List.of("2026-11-09", "2026-11-11"), TODAY, 2));
        // Nur ein Trainingstag reicht nicht
        assertStreak(0, 0, Streaks.weekly(List.of("2026-11-09"), TODAY, 2));
        // Zwei Trainings am selben Tag sind ein Trainingstag
        assertStreak(0, 0, Streaks.weekly(List.of("2026-11-09", "2026-11-09"), TODAY, 2));
    }

    @Test
    void wochenInFolge() {
        List<String> days = List.of(
                "2026-10-27", "2026-10-29",   // vorletzte Woche
                "2026-11-02", "2026-11-08",   // letzte Woche (Montag und Sonntag)
                "2026-11-09", "2026-11-12");  // diese Woche
        assertStreak(3, 3, Streaks.weekly(days, TODAY, 2));
    }

    @Test
    void dieLaufendeWocheDarfNochOffenSein() {
        // Letzte und vorletzte Woche gut, diese Woche erst ein Training: Die Serie lebt weiter
        List<String> days = List.of("2026-10-27", "2026-10-29", "2026-11-03", "2026-11-05", "2026-11-10");
        assertStreak(2, 2, Streaks.weekly(days, TODAY, 2));
    }

    @Test
    void eineAusgelasseneWocheBeendetDieSerie() {
        // Gut waren nur die Wochen ab dem 19. und ab dem 26. Oktober; die letzte Woche fehlt
        List<String> days = List.of("2026-10-20", "2026-10-22", "2026-10-27", "2026-10-29", "2026-11-10");
        assertStreak(0, 2, Streaks.weekly(days, TODAY, 2));
        // Lücke mittendrin: Der Rekord bleibt, die aktuelle Serie beginnt neu
        List<String> gap = List.of("2026-10-13", "2026-10-15", "2026-10-20", "2026-10-22", "2026-11-03", "2026-11-05");
        assertStreak(1, 2, Streaks.weekly(gap, TODAY, 2));
    }

    @Test
    void trainingstageDerLaufendenWoche() {
        assertEquals(2, Streaks.daysInWeekOf(List.of("2026-11-08", "2026-11-09", "2026-11-12", "2026-11-13"), TODAY));
        assertEquals(0, Streaks.daysInWeekOf(List.of("2026-11-08"), TODAY));
    }
}
