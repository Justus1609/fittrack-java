package de.fittrack.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.CheckinRepository;
import de.fittrack.repository.CheckinRepository.Answer;
import de.fittrack.repository.MetricRepository;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Beispielfragen und sechs Wochen Antworten für den Tages-Check-in, damit Insights sofort etwas zeigen.
 *
 * Zwei Fälle:
 * <ul>
 *   <li>Das Konto hat schon Schlaf-, HRV- oder Pulswerte (eigene oder Beispieldaten): Die Antworten werden passend zu
 *       diesen Werten gezogen, z. B. ist „Koffein“ vor Tagen mit schwacher Erholung wahrscheinlicher. Vorhandene
 *       Messwerte bleiben unverändert.</li>
 *   <li>Es fehlen Werte: Die Antworten werden zuerst gezogen, die fehlenden Messwerte daraus abgeleitet
 *       (Alkohol senkt die HRV, Bildschirm am Abend kürzt den Schlaf …) und als „Apple Health“ eingetragen,
 *       sodass ein echter Import sie später ersetzt.</li>
 * </ul>
 * Fragen, die es schon gibt (gleiche Vorlage), werden weiterbenutzt; vorhandene Antworten bleiben stehen.
 * Heute bleibt offen, damit der Fragebogen gleich ausprobiert werden kann.
 */
public final class InsightDemoData {

    public static final int DAYS = 42;
    static final List<String> TEMPLATES = List.of("caffeine", "alcohol", "stress", "screen", "mood", "outdoors");

    private InsightDemoData() {
    }

    private static double sigmoid(double x) {
        return 1 / (1 + Math.exp(-x));
    }

    private static double logit(double p) {
        return Math.log(p / (1 - p));
    }

    /** z-Werte eines Zielwerts über alle Tage (0, wenn er fehlt). */
    private static Map<String, Double> zScores(Map<String, Map<String, Double>> body, String key) {
        double sum = 0;
        double sq = 0;
        int n = 0;
        for (Map<String, Double> d : body.values()) {
            Double v = d.get(key);
            if (v == null) continue;
            sum += v;
            sq += v * v;
            n++;
        }
        Map<String, Double> out = new HashMap<>();
        if (n < 3) return out;
        double mean = sum / n;
        double sd = Math.sqrt(Math.max(1e-9, sq / n - mean * mean));
        for (Map.Entry<String, Map<String, Double>> e : body.entrySet()) {
            Double v = e.getValue().get(key);
            if (v != null) out.put(e.getKey(), (v - mean) / sd);
        }
        return out;
    }

    /** Legt die Beispielfragen an (oder nutzt vorhandene) und füllt 6 Wochen bis gestern. */
    public static ObjectNode seed(long userId) {
        String today = Dates.todayIso();
        String from = Dates.addDays(today, -DAYS);
        String to = Dates.addDays(today, -1);
        SplittableRandom random = new SplittableRandom(20261116L + userId);

        return Database.transaction(() -> {
            // Fragen: vorhandene mit derselben Vorlage weiterbenutzen
            Map<String, Long> ids = new HashMap<>();
            for (ObjectNode q : CheckinRepository.questions(userId)) {
                String t = Json.str(q, "template");
                if (t != null) ids.putIfAbsent(t, q.get("id").asLong());
            }
            int created = 0;
            for (String t : TEMPLATES) {
                if (ids.containsKey(t)) continue;
                ObjectNode q = CheckinService.addQuestion(userId, Json.obj("template", t));
                ids.put(t, q.get("id").asLong());
                created++;
            }
            Set<String> answered = new HashSet<>();
            for (Answer a : CheckinRepository.answers(userId, from, to)) answered.add(a.questionId() + ":" + a.date());

            Map<String, Map<String, Double>> body = InsightService.bodyValues(userId, from, today);
            int covered = 0;
            for (String d : Dates.dateRange(from, to)) if (body.getOrDefault(Dates.addDays(d, 1), Map.of()).containsKey("recovery")) covered++;
            boolean derive = covered >= DAYS * 0.6;
            Map<String, Double> zRec = zScores(body, "recovery");
            Map<String, Double> zSleep = zScores(body, "sleep");
            Map<String, Double> zHrv = zScores(body, "hrv");

            int answers = 0;
            int metrics = 0;
            for (String d : Dates.dateRange(from, to)) {
                // Ab und zu vergessen – wie im echten Leben. Eigener Zufall je Tag, damit ein zweiter Lauf dieselben Lücken lässt
                if (new SplittableRandom(userId * 31 + d.hashCode()).nextDouble() < 0.07) continue;
                int weekday = Dates.weekdayIndex(d); // 0 = Montag
                boolean weekend = weekday >= 5;
                boolean friSat = weekday == 4 || weekday == 5;
                String next = Dates.addDays(d, 1);
                double rec = derive ? zRec.getOrDefault(next, 0.0) : 0;
                double sleepZ = derive ? zSleep.getOrDefault(next, 0.0) : 0;
                double hrvZ = derive ? zHrv.getOrDefault(next, 0.0) : 0;

                boolean caffeine = random.nextDouble() < sigmoid(logit(0.55) - 1.3 * rec);
                boolean alcohol = random.nextDouble() < sigmoid(logit(friSat ? 0.45 : 0.12) - 1.1 * hrvZ);
                boolean screen = random.nextDouble() < sigmoid(logit(0.5) - 1.1 * sleepZ);
                boolean outdoors = random.nextDouble() < (weekend ? 0.8 : 0.5);
                double stress = Js.clamp(Math.round((weekend ? 3.5 : 6) - 1.3 * rec + (random.nextDouble() - 0.5) * 3.2), 1, 10);
                double mood = Js.clamp(Math.round(6 + 1.4 * (outdoors ? 1 : 0) - 0.35 * (stress - 5) + (random.nextDouble() - 0.5) * 2.4), 1, 10);

                Map<String, Double> values = Map.of("caffeine", caffeine ? 1.0 : 0.0, "alcohol", alcohol ? 1.0 : 0.0, "screen", screen ? 1.0 : 0.0,
                        "outdoors", outdoors ? 1.0 : 0.0, "stress", stress, "mood", mood);
                for (Map.Entry<String, Double> e : values.entrySet()) {
                    long qid = ids.get(e.getKey());
                    if (answered.contains(qid + ":" + d)) continue;
                    CheckinRepository.saveAnswer(userId, qid, d, e.getValue());
                    answers++;
                }

                // Fehlende Messwerte der folgenden Nacht aus den Antworten ableiten
                if (!derive) {
                    Map<String, Double> have = body.getOrDefault(next, Map.of());
                    double c = caffeine ? 1 : 0;
                    double a = alcohol ? 1 : 0;
                    double s = screen ? 1 : 0;
                    if (!have.containsKey("sleep")) {
                        double sleep = Js.round1(Js.clamp(7.5 - 0.45 * c - 0.4 * a - 0.45 * s - 0.06 * (stress - 5) + (random.nextDouble() - 0.5) * 0.9, 4.5, 9.5));
                        MetricRepository.upsertMetric(userId, next, "sleep_hours", sleep, "apple_health");
                        metrics++;
                    }
                    if (!have.containsKey("hrv")) {
                        double hrv = Math.round(52 - 7 * a - 3.5 * c - 0.9 * (stress - 5) + (random.nextDouble() - 0.5) * 8);
                        MetricRepository.upsertMetric(userId, next, "hrv", hrv, "apple_health");
                        metrics++;
                    }
                    if (!have.containsKey("restingHr")) {
                        double rhr = Math.round(56 + 3 * a + 1 * c + 0.3 * (stress - 5) + (random.nextDouble() - 0.5) * 2.4);
                        MetricRepository.upsertMetric(userId, next, "resting_hr", rhr, "apple_health");
                        metrics++;
                    }
                }
            }
            return Json.obj("questionsCreated", created, "answers", answers, "metrics", metrics, "mode", derive ? "derived" : "generated",
                    "from", from, "to", to);
        });
    }
}
