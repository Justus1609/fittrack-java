package de.fittrack.service;

import de.fittrack.domain.Dates;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Serien (Streaks) aus Kalendertagen berechnen – reine Funktionen ohne Datenbank.
 *
 * Eine Serie reißt nicht schon am laufenden Tag bzw. in der laufenden Woche: Wer gestern eingetragen hat,
 * hat heute noch Zeit; wer letzte Woche oft genug trainiert hat, hat diese Woche noch Zeit.
 */
public final class Streaks {

    private Streaks() {
    }

    /**
     * @param current aktuelle Serie (0, wenn sie gerissen ist)
     * @param best    längste Serie überhaupt
     */
    public record Streak(int current, int best) {
    }

    /**
     * Tage in Folge.
     *
     * @param days  Kalendertage, aufsteigend sortiert (doppelte und künftige Tage werden übersprungen)
     * @param today heutiger Tag
     */
    public static Streak daily(List<String> days, String today) {
        int best = 0;
        int run = 0;
        String prev = null;
        for (String day : days) {
            if (day.compareTo(today) > 0 || day.equals(prev)) continue;
            run = prev != null && Dates.diffDays(prev, day) == 1 ? run + 1 : 1;
            best = Math.max(best, run);
            prev = day;
        }
        boolean alive = prev != null && Dates.diffDays(prev, today) <= 1;
        return new Streak(alive ? run : 0, best);
    }

    /**
     * Wochen in Folge (Montag bis Sonntag), in denen an mindestens minDaysPerWeek Tagen etwas stattfand.
     *
     * @param days Kalendertage, aufsteigend sortiert (doppelte und künftige Tage werden übersprungen)
     */
    public static Streak weekly(List<String> days, String today, int minDaysPerWeek) {
        TreeMap<String, Integer> daysPerWeek = new TreeMap<>();
        String prev = null;
        for (String day : days) {
            if (day.compareTo(today) > 0 || day.equals(prev)) continue;
            daysPerWeek.merge(Dates.startOfWeek(day), 1, Integer::sum);
            prev = day;
        }
        List<String> goodWeeks = new ArrayList<>();
        daysPerWeek.forEach((week, count) -> {
            if (count >= minDaysPerWeek) goodWeeks.add(week);
        });
        int best = 0;
        int run = 0;
        String prevWeek = null;
        for (String week : goodWeeks) {
            run = prevWeek != null && Dates.diffDays(prevWeek, week) == 7 ? run + 1 : 1;
            best = Math.max(best, run);
            prevWeek = week;
        }
        // Die laufende Woche darf noch offen sein: Die Serie lebt, wenn die letzte gute Woche diese oder die vorige ist
        boolean alive = prevWeek != null && Dates.diffDays(prevWeek, Dates.startOfWeek(today)) <= 7;
        return new Streak(alive ? run : 0, best);
    }

    /** Anzahl verschiedener Tage in der Woche von today (bis einschließlich today). */
    public static int daysInWeekOf(List<String> days, String today) {
        String monday = Dates.startOfWeek(today);
        return (int) days.stream().filter(d -> d.compareTo(monday) >= 0 && d.compareTo(today) <= 0).distinct().count();
    }
}
