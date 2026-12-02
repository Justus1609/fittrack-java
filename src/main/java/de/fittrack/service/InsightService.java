package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.repository.CheckinRepository;
import de.fittrack.repository.CheckinRepository.Answer;
import de.fittrack.service.CheckinService.Template;
import de.fittrack.service.PatternFinder.Comparison;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Insights: findet Zusammenhänge zwischen den Antworten im Tages-Check-in und den Werten, die FitTrack ohnehin kennt.
 *
 * Vorgehen (Details zur Statistik in {@link PatternFinder}):
 * <ol>
 *   <li>Für jede Frage werden die Tage in zwei Gruppen geteilt: Ja/Nein, bei Skalen am Median (hoch/niedrig).</li>
 *   <li>Zielwerte: Erholung (Energielevel am Morgen), Schlafdauer, HRV und Ruhepuls am <b>nächsten</b> Morgen –
 *       Koffein am Dienstag wirkt auf die Nacht zu Mittwoch. Dazu jede Skalenfrage als Zielwert am selben Tag
 *       (z. B. „Draußen“ → „Stimmung“).</li>
 *   <li>Jeder Vergleich braucht mindestens {@link #MIN_DAYS} Tage und je Gruppe {@link #MIN_GROUP} Tage.</li>
 *   <li>Permutationstest je Vergleich, danach Benjamini-Hochberg über alle Vergleiche. Gezeigt wird, was q ≤ 0,1
 *       erreicht und mindestens einen kleinen Effekt hat (|Cohens d| ≥ 0,3).</li>
 * </ol>
 */
public final class InsightService {

    static final int WINDOW_DAYS = 90;
    static final int MIN_DAYS = 14;
    static final int MIN_GROUP = 5;
    static final double MAX_Q = 0.10;
    static final double MIN_EFFECT = 0.3;

    private InsightService() {
    }

    /** Ein Zielwert: Schlüssel, Name, ob höher besser ist, und ob er am nächsten Tag (lag 1) oder am selben Tag gemessen wird. */
    private record Outcome(String key, String label, Boolean higherIsGood, int lag, ObjectNode question) {
    }

    private static final List<Outcome> BODY_OUTCOMES = List.of(
            new Outcome("recovery", "Erholung", true, 1, null),
            new Outcome("sleep", "Schlaf", true, 1, null),
            new Outcome("hrv", "HRV", true, 1, null),
            new Outcome("restingHr", "Ruhepuls", false, 1, null));

    /** Zwei Gruppen von Tagen mit ihren Zielwerten und den Spannweiten der Antworten (für Skalen). */
    private record Split(List<Double> a, List<Double> b, String rangeA, String rangeB) {
    }

    private record Test(ObjectNode factor, Outcome outcome, Split split, Comparison result) {
    }

    // ------------------------------------------------------------------ Daten sammeln

    /** Zielwerte je Tag aus dem Energielevel-Verlauf (Erholung nur an Tagen mit echten Schlaf-, HRV- oder Pulswerten). */
    static Map<String, Map<String, Double>> bodyValues(long userId, String from, String to) {
        Map<String, Map<String, Double>> out = new HashMap<>();
        for (ObjectNode e : Analytics.energySeries(userId, from, to)) {
            Map<String, Double> day = new HashMap<>();
            Double sleep = Json.dbl(e, "sleepHours");
            Double hrv = Json.dbl(e, "hrv");
            Double rhr = Json.dbl(e, "restingHr");
            if (sleep != null) day.put("sleep", sleep);
            if (hrv != null) day.put("hrv", hrv);
            if (rhr != null) day.put("restingHr", rhr);
            if (!day.isEmpty()) day.put("recovery", e.get("morning").asDouble());
            out.put(e.get("date").asText(), day);
        }
        return out;
    }

    private static String range(List<Double> xs) {
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (double x : xs) {
            min = Math.min(min, x);
            max = Math.max(max, x);
        }
        return min == max ? Js.formatDe(min, 0) : Js.formatDe(min, 0) + "–" + Js.formatDe(max, 0);
    }

    /**
     * Teilt Paare (Antwort, Zielwert) in zwei Gruppen. Ja/Nein: 1 gegen 0. Skala: über gegen bis zum Median;
     * liegen viele Antworten genau auf dem Median, wird die Grenze so gewählt, dass die Gruppen ausgeglichener sind.
     */
    static Split split(boolean scale, List<double[]> pairs) {
        List<Double> a = new ArrayList<>();
        List<Double> b = new ArrayList<>();
        List<Double> xa = new ArrayList<>();
        List<Double> xb = new ArrayList<>();
        if (!scale) {
            for (double[] p : pairs) (p[0] >= 0.5 ? a : b).add(p[1]);
            return new Split(a, b, null, null);
        }
        List<Double> xs = new ArrayList<>();
        for (double[] p : pairs) xs.add(p[0]);
        double m = PatternFinder.median(xs);
        long above = xs.stream().filter(x -> x > m).count();
        long atOrAbove = xs.stream().filter(x -> x >= m).count();
        // Grenze „> Median“ oder „≥ Median“: die, deren obere Gruppe näher an der Hälfte liegt
        boolean strict = Math.abs(above - xs.size() / 2.0) <= Math.abs(atOrAbove - xs.size() / 2.0);
        for (double[] p : pairs) {
            boolean high = strict ? p[0] > m : p[0] >= m;
            (high ? a : b).add(p[1]);
            (high ? xa : xb).add(p[0]);
        }
        return new Split(a, b, xa.isEmpty() ? null : range(xa), xb.isEmpty() ? null : range(xb));
    }

    // ------------------------------------------------------------------ Texte

    private static String whenPhrase(ObjectNode q, Split s) {
        Template t = CheckinService.templateOf(q);
        String label = q.get("label").asText();
        if (!CheckinService.isScale(q)) return t != null ? t.whenPhrase() : "Wenn du „" + label + "“ mit Ja beantwortest";
        return (t != null ? t.whenPhrase() : "Wenn „" + label + "“ hoch war") + " (" + s.rangeA() + ")";
    }

    private static String elsePhrase(ObjectNode q, Split s) {
        Template t = CheckinService.templateOf(q);
        if (!CheckinService.isScale(q)) return t != null ? t.elsePhrase() : "an Tagen mit Nein";
        return (t != null ? t.elsePhrase() : "an Tagen mit niedrigerem Wert") + " (" + s.rangeB() + ")";
    }

    private static String pct(double relative) {
        return Js.formatDe(Math.abs(relative * 100), 0) + " %";
    }

    /** Satz, Kennzahl (mit Vorzeichen) und Einheit eines Fundes. */
    private static String[] describe(Test t) {
        Comparison c = t.result();
        boolean up = c.diff() > 0;
        String when = whenPhrase(t.factor(), t.split());
        String otherwise = elsePhrase(t.factor(), t.split());
        String clause;
        String detail;
        String value;
        String unit;
        switch (t.outcome().key()) {
            case "recovery" -> {
                clause = "bist du am nächsten Morgen im Schnitt " + pct(c.relative()) + (up ? " besser" : " weniger") + " erholt";
                detail = "Energielevel " + Js.formatDe(c.meanA(), 0) + " statt " + Js.formatDe(c.meanB(), 0);
                value = signed(c.relative() * 100, 0);
                unit = "%";
            }
            case "sleep" -> {
                double minutes = c.diff() * 60;
                clause = "schläfst du in der Nacht danach im Schnitt " + Js.formatDe(Math.abs(minutes), 0) + " Minuten " + (up ? "länger" : "kürzer");
                detail = Js.formatDe(c.meanA(), 1) + " statt " + Js.formatDe(c.meanB(), 1) + " h";
                value = signed(minutes, 0);
                unit = "min";
            }
            case "hrv" -> {
                clause = "ist deine HRV am nächsten Morgen im Schnitt " + pct(c.relative()) + (up ? " höher" : " niedriger");
                detail = Js.formatDe(c.meanA(), 0) + " statt " + Js.formatDe(c.meanB(), 0) + " ms";
                value = signed(c.relative() * 100, 0);
                unit = "%";
            }
            case "restingHr" -> {
                clause = "liegt dein Ruhepuls am nächsten Morgen im Schnitt " + Js.formatDe(Math.abs(c.diff()), 1) + " bpm " + (up ? "höher" : "niedriger");
                detail = Js.formatDe(c.meanA(), 1) + " statt " + Js.formatDe(c.meanB(), 1) + " bpm";
                value = signed(c.diff(), 1);
                unit = "bpm";
            }
            default -> {
                String label = t.outcome().label();
                clause = "liegt „" + label + "“ am selben Tag im Schnitt " + Js.formatDe(Math.abs(c.diff()), 1) + " Punkte " + (up ? "höher" : "niedriger");
                detail = Js.formatDe(c.meanA(), 1) + " statt " + Js.formatDe(c.meanB(), 1);
                value = signed(c.diff(), 1);
                unit = "Punkte";
            }
        }
        String text = when + ", " + clause + " als " + otherwise + " (" + detail + ", " + c.n() + " Tage).";
        return new String[] {text, value, unit};
    }

    /** +1,5 / −13 (echtes Minuszeichen wie in der Oberfläche) */
    private static String signed(double v, int decimals) {
        String s = Js.formatDe(Math.abs(v), decimals);
        if (s.equals(Js.formatDe(0, decimals))) return s;
        return (v > 0 ? "+" : "−") + s;
    }

    private static int strength(double q) {
        return q <= 0.01 ? 3 : q <= 0.05 ? 2 : 1;
    }

    private static String confidence(double q) {
        if (q <= 0.01) return "Deutlicher Zusammenhang";
        if (q <= 0.05) return "Wahrscheinlicher Zusammenhang";
        return "Erster Hinweis";
    }

    /** Kurze Bildunterschrift zur Kennzahl, z. B. „Schlaf in der Nacht danach“. */
    private static String caption(Outcome o) {
        return switch (o.key()) {
            case "recovery" -> "Erholung am nächsten Morgen";
            case "sleep" -> "Schlaf in der Nacht danach";
            case "hrv" -> "HRV am nächsten Morgen";
            case "restingHr" -> "Ruhepuls am nächsten Morgen";
            default -> "„" + o.label() + "“ am selben Tag";
        };
    }

    /** Mittelwert einer Gruppe mit Einheit, z. B. „6,5 h“ oder „58 Punkte“. */
    private static String groupValue(Outcome o, double v) {
        return switch (o.key()) {
            case "recovery" -> Js.formatDe(v, 0);
            case "sleep" -> Js.formatDe(v, 1) + " h";
            case "hrv" -> Js.formatDe(v, 0) + " ms";
            case "restingHr" -> Js.formatDe(v, 1) + " bpm";
            default -> Js.formatDe(v, 1);
        };
    }

    /** Kurze Namen der beiden Gruppen („mit Koffein“ / „ohne“, bei Skalen „viel Stress (6–10)“ / „wenig (1–5)“). */
    private static String[] groupNames(Test t) {
        Template tpl = CheckinService.templateOf(t.factor());
        boolean scale = CheckinService.isScale(t.factor());
        String yes = tpl != null ? tpl.yesShort() : scale ? "hoch" : "Ja";
        String no = tpl != null ? tpl.noShort() : scale ? "niedrig" : "Nein";
        if (scale) {
            yes += " (" + t.split().rangeA() + ")";
            no += " (" + t.split().rangeB() + ")";
        }
        return new String[] {yes, no};
    }

    private static ObjectNode pattern(Test t, double q) {
        Comparison c = t.result();
        String[] d = describe(t);
        Boolean good = t.outcome().higherIsGood();
        String level = good == null ? "info" : (c.diff() > 0) == good ? "good" : "warning";
        boolean scale = CheckinService.isScale(t.factor());
        String factorLabel = t.factor().get("label").asText();
        ArrayNode groups = Json.arrOf(
                Json.obj("label", scale ? "Hoch (" + t.split().rangeA() + ")" : "Ja", "mean", Js.round1(c.meanA()), "n", c.nA(), "values", Json.arr(t.split().a())),
                Json.obj("label", scale ? "Niedrig (" + t.split().rangeB() + ")" : "Nein", "mean", Js.round1(c.meanB()), "n", c.nB(), "values", Json.arr(t.split().b())));
        return Json.obj(
                "id", "q" + t.factor().get("id").asLong() + ":" + t.outcome().key(),
                "questionId", t.factor().get("id"),
                "factor", factorLabel,
                "outcome", Json.obj("key", t.outcome().question() == null ? t.outcome().key() : "question", "label", t.outcome().label(),
                        "unit", unitOf(t.outcome()), "nextDay", t.outcome().lag() == 1),
                "title", factorLabel + " und " + t.outcome().label(),
                "text", d[0],
                "value", d[1],
                "unit", d[2],
                "level", level,
                "confidence", confidence(q),
                "strength", strength(q),
                "days", c.n(),
                "effectSize", Math.round(c.cohensD() * 100) / 100.0,
                "p", Math.round(c.p() * 1000) / 1000.0,
                "q", Math.round(q * 1000) / 1000.0,
                "groups", groups,
                "caption", caption(t.outcome()),
                "compare", Json.arrOf(
                        Json.obj("label", groupNames(t)[0], "value", groupValue(t.outcome(), c.meanA())),
                        Json.obj("label", groupNames(t)[1], "value", groupValue(t.outcome(), c.meanB()))),
                "factorTemplate", Json.str(t.factor(), "template"),
                "outcomeTemplate", t.outcome().question() == null ? null : Json.str(t.outcome().question(), "template"));
    }

    private static String unitOf(Outcome o) {
        return switch (o.key()) {
            case "recovery" -> "Punkte";
            case "sleep" -> "h";
            case "hrv" -> "ms";
            case "restingHr" -> "bpm";
            default -> "";
        };
    }

    // ------------------------------------------------------------------ Auswertung

    /** Antworten je Frage: Datum → Wert. */
    private static Map<Long, TreeMap<String, Double>> answersByQuestion(long userId, String from, String to) {
        Map<Long, TreeMap<String, Double>> out = new HashMap<>();
        for (Answer a : CheckinRepository.answers(userId, from, to)) {
            out.computeIfAbsent(a.questionId(), k -> new TreeMap<>()).put(a.date(), a.value());
        }
        return out;
    }

    /** Muster, Stand je Frage und die allgemeinen Zusammenhänge aus {@link Analytics#insights}. */
    public static ObjectNode overview(long userId, String date) {
        ObjectNode out = patterns(userId, date);
        out.set("general", Analytics.insights(userId, date));
        return out;
    }

    /** Nur die Muster aus dem Check-in (auch für Dashboard und Coach). */
    public static ObjectNode patterns(long userId, String date) {
        String from = Dates.addDays(date, -(WINDOW_DAYS - 1));
        List<ObjectNode> questions = CheckinRepository.questions(userId);
        Map<Long, TreeMap<String, Double>> answers = answersByQuestion(userId, from, date);
        Map<String, Map<String, Double>> body = bodyValues(userId, from, Dates.addDays(date, 1));

        List<Outcome> scaleOutcomes = new ArrayList<>();
        for (ObjectNode q : questions) {
            if (!CheckinService.isScale(q)) continue;
            Template t = CheckinService.templateOf(q);
            scaleOutcomes.add(new Outcome("q" + q.get("id").asLong(), q.get("label").asText(), t != null ? t.higherIsGood() : null, 0, q));
        }

        List<Test> tests = new ArrayList<>();
        Map<Long, ObjectNode> status = new LinkedHashMap<>();
        for (ObjectNode q : questions) {
            long qid = q.get("id").asLong();
            TreeMap<String, Double> xs = answers.getOrDefault(qid, new TreeMap<>());
            boolean scale = CheckinService.isScale(q);
            long distinct = xs.values().stream().distinct().count();
            ObjectNode st = Json.obj("questionId", qid, "label", q.get("label"), "type", q.get("type"), "active", q.get("active"),
                    "days", xs.size(), "needed", MIN_DAYS);
            status.put(qid, st);
            if (xs.size() < MIN_DAYS) {
                st.put("state", "collecting");
                continue;
            }
            if (distinct < 2) {
                st.put("state", "one_sided");
                continue;
            }
            boolean anyTested = false;
            List<Outcome> outcomes = new ArrayList<>(BODY_OUTCOMES);
            for (Outcome o : scaleOutcomes) if (o.question().get("id").asLong() != qid) outcomes.add(o);
            for (Outcome o : outcomes) {
                List<double[]> pairs = new ArrayList<>();
                for (Map.Entry<String, Double> e : xs.entrySet()) {
                    Double y;
                    if (o.question() != null) {
                        TreeMap<String, Double> ys = answers.get(o.question().get("id").asLong());
                        y = ys == null ? null : ys.get(e.getKey());
                    } else {
                        Map<String, Double> day = body.get(Dates.addDays(e.getKey(), o.lag()));
                        y = day == null ? null : day.get(o.key());
                    }
                    if (y != null) pairs.add(new double[] {e.getValue(), y});
                }
                if (pairs.size() < MIN_DAYS) continue;
                Split s = split(scale, pairs);
                if (s.a().size() < MIN_GROUP || s.b().size() < MIN_GROUP) continue;
                anyTested = true;
                Comparison c = PatternFinder.compare(s.a(), s.b(), PatternFinder.seedOf("q" + qid + ":" + o.key()));
                tests.add(new Test(q, o, s, c));
            }
            st.put("state", anyTested ? "no_pattern" : "one_sided");
        }

        double[] p = new double[tests.size()];
        for (int i = 0; i < p.length; i++) p[i] = tests.get(i).result().p();
        double[] q = PatternFinder.benjaminiHochberg(p);
        List<Integer> found = new ArrayList<>();
        for (int i = 0; i < tests.size(); i++) {
            if (q[i] <= MAX_Q && Math.abs(tests.get(i).result().cohensD()) >= MIN_EFFECT) found.add(i);
        }
        // Reihenfolge: zuerst nach Sicherheit (drei Stufen), bei gleicher Stufe Erholung vor Schlaf, HRV, Ruhepuls und
        // Skalenfragen (die Erholung ist das, was im Alltag zählt), dann nach Effektgröße
        List<String> priority = List.of("recovery", "sleep", "hrv", "restingHr");
        found.sort(Comparator.<Integer>comparingInt(i -> -strength(q[i]))
                .thenComparingInt(i -> {
                    int k = priority.indexOf(tests.get(i).outcome().key());
                    return k < 0 ? priority.size() : k;
                })
                .thenComparingDouble(i -> -Math.abs(tests.get(i).result().cohensD())));

        // Zwei Skalenfragen, die sich gegenseitig „erklären“ (Stress → Stimmung und Stimmung → Stress): nur die stärkere Richtung zeigen
        Set<String> seenPairs = new HashSet<>();
        ArrayNode patterns = Json.arr();
        for (int i : found) {
            Test t = tests.get(i);
            long a = t.factor().get("id").asLong();
            if (t.outcome().question() != null) {
                long b = t.outcome().question().get("id").asLong();
                String key = Math.min(a, b) + ":" + Math.max(a, b);
                if (!seenPairs.add(key)) continue;
            }
            patterns.add(pattern(t, q[i]));
            ObjectNode st = status.get(a);
            st.put("state", "found");
            st.put("patterns", st.path("patterns").asInt() + 1);
        }

        int answeredDays = 0;
        Set<String> days = new HashSet<>();
        for (TreeMap<String, Double> m : answers.values()) days.addAll(m.keySet());
        answeredDays = days.size();
        int bodyDays = 0;
        for (Map<String, Double> d : body.values()) if (d.containsKey("recovery")) bodyDays++;

        return Json.obj(
                "date", date,
                "from", from,
                "days", WINDOW_DAYS,
                "patterns", patterns,
                "questions", Json.arr(new ArrayList<>(status.values())),
                "tested", tests.size(),
                "coverage", Json.obj("answeredDays", answeredDays, "recoveryDays", bodyDays),
                "method", Json.obj("minDays", MIN_DAYS, "minGroup", MIN_GROUP, "maxQ", MAX_Q, "minEffect", MIN_EFFECT,
                        "permutations", PatternFinder.PERMUTATIONS));
    }

    /** Kurzfassung für das Dashboard: Stand heute und der stärkste Fund. */
    public static ObjectNode compact(long userId, String date) {
        ObjectNode day = CheckinService.day(userId, date);
        ObjectNode result = Json.obj("answered", day.get("answered"), "total", day.get("total"));
        if (day.get("total").asInt() == 0) return result;
        ObjectNode p = patterns(userId, date);
        JsonNode top = p.get("patterns").path(0);
        result.put("patterns", p.get("patterns").size());
        if (!top.isMissingNode()) {
            result.set("top", Json.obj("title", top.get("title"), "text", top.get("text"), "value", top.get("value"), "unit", top.get("unit"),
                    "level", top.get("level")));
        }
        return result;
    }
}
