package de.fittrack.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Regelbasierter Trainingsplan-Generator („Vorlagen-Generator“, ohne KI) – Port von trainingGenerator.js.
 *
 * Er liefert dasselbe JSON-Format wie Claude (siehe {@link Schemas}). Er erstellt Pläne für Nutzer
 * ohne KI-Freigabe und springt ein, wenn die KI-API nicht erreichbar ist oder ihr Plan die
 * Sicherheitsprüfung nicht besteht.
 *
 * Trainingsprinzipien:
 *  - Periodisierung: Grundlage → Aufbau → Spezifisch → Tapering (Formzuspitzung vor dem Wettkampf)
 *  - Umfang steigt um höchstens ~8 % pro Woche (Faustregel: max. 10 %)
 *  - Jede 4. Woche ist eine Entlastungswoche (ca. 70 % Umfang)
 *  - Höchstens 2 harte Einheiten pro Woche, harte Tage möglichst nicht direkt hintereinander
 *
 * Das Ergebnis ist byte-gleich zum Node-Original (per Test mit 600 Plänen abgesichert).
 */
public final class TrainingGenerator {

    private TrainingGenerator() {
    }

    private static double round5(double v) {
        return Math.max(5, Math.round(v / 5) * 5);
    }

    private static double round1(double v) {
        return Js.round1(v);
    }

    private static double clamp(double v, double min, double max) {
        return Js.clamp(v, min, max);
    }

    /** Standard-Trainingstage (0 = Montag … 6 = Sonntag), letzter Tag = langer Tag. */
    public static final Map<Integer, List<Integer>> DEFAULT_DAYS = Map.of(
            3, List.of(1, 3, 6),
            4, List.of(1, 3, 5, 6),
            5, List.of(0, 1, 3, 5, 6),
            6, List.of(0, 1, 2, 3, 5, 6));

    /** DEFAULT_DAYS als JSON (für /api/training/meta). */
    public static ObjectNode defaultDaysJson() {
        ObjectNode o = Json.obj();
        for (int n = 3; n <= 6; n++) o.set(String.valueOf(n), Json.arr(DEFAULT_DAYS.get(n)));
        return o;
    }

    /** Wochenumfang in Minuten [Start, Spitze] je Ziel und Niveau. */
    private static final Map<String, Map<String, double[]>> VOLUME = Map.of(
            "5k", Map.of("beginner", new double[] {90, 150}, "intermediate", new double[] {140, 220}, "advanced", new double[] {200, 300}),
            "10k", Map.of("beginner", new double[] {110, 180}, "intermediate", new double[] {160, 260}, "advanced", new double[] {230, 360}),
            "half", Map.of("beginner", new double[] {140, 230}, "intermediate", new double[] {200, 320}, "advanced", new double[] {270, 420}),
            "marathon", Map.of("beginner", new double[] {200, 380}, "intermediate", new double[] {260, 460}, "advanced", new double[] {340, 560}),
            "tri_sprint", Map.of("beginner", new double[] {180, 300}, "intermediate", new double[] {240, 390}, "advanced", new double[] {300, 480}),
            "tri_olympic", Map.of("beginner", new double[] {240, 420}, "intermediate", new double[] {300, 510}, "advanced", new double[] {360, 600}));
    private static final Map<String, Double> LONG_RUN_MAX = Map.of("5k", 70.0, "10k", 90.0, "half", 130.0, "marathon", 180.0);

    /** Richtwerte für den Wochenumfang (auch als Vorgabe für die KI): [Start, Spitze] oder null. */
    public static double[] volumeGuide(String goal, String level) {
        Map<String, double[]> byLevel = VOLUME.get(goal);
        return byLevel == null ? null : byLevel.get(level);
    }

    private static final Map<String, Double> RACE_PACE_FACTOR = Map.of("5k", 0.82, "10k", 0.86, "half", 0.9, "marathon", 0.94);
    private static final Map<String, Double> EASY_PACE = Map.of("beginner", 7.0, "intermediate", 6.0, "advanced", 5.2); // min/km
    private static final Map<String, Double> BIKE_SPEED = Map.of("beginner", 22.0, "intermediate", 27.0, "advanced", 31.0); // km/h
    private static final Map<String, Double> SWIM_PACE = Map.of("beginner", 2.75, "intermediate", 2.25, "advanced", 1.85); // min/100 m

    // ------------------------------------------------------------------ Wochenstruktur

    /** Pläne beginnen immer an einem Montag (am oder nach dem gewünschten Start). */
    public static String planStartMonday(String startDate) {
        int dow = Dates.weekdayIndex(startDate);
        return dow == 0 ? startDate : Dates.addDays(startDate, 7 - dow);
    }

    private record Meta(String kind, String phase) {
    }

    /** Kontext einer Woche: Art, Phase, Ziel, Niveau, Index der Woche und der Aufbauwoche. */
    private record Ctx(String kind, String phase, String goal, String level, int weekIndex, int buildIndex) {
    }

    private static List<Meta> weekPlanLayout(int weeks, boolean hasEvent, String goal) {
        int taperWeeks = hasEvent ? (weeks >= 10 && List.of("half", "marathon", "tri_olympic").contains(goal) ? 2 : 1) : 0;
        int buildWeeks = weeks - taperWeeks;
        List<Meta> layout = new ArrayList<>();
        for (int w = 0; w < weeks; w += 1) {
            if (w >= buildWeeks) {
                layout.add(new Meta(w == weeks - 1 ? "race" : "taper", "Tapering"));
                continue;
            }
            String phase = w < buildWeeks * 0.4 ? "Grundlage" : w < buildWeeks * 0.75 ? "Aufbau" : "Spezifisch";
            boolean recovery = (w + 1) % 4 == 0 && w < buildWeeks - 1;
            layout.add(new Meta(recovery ? "recovery" : "build", phase));
        }
        return layout;
    }

    private static final Map<String, String> FOCUS = Map.of(
            "Grundlage", "Aerobe Grundlage aufbauen: viel lockerer Umfang, Technik, Kraft.",
            "Aufbau", "Umfang weiter steigern, erste intensive Reize (Tempo, Intervalle).",
            "Spezifisch", "Wettkampfspezifisch: Einheiten im Zieltempo, Belastung bleibt hoch.",
            "Tapering", "Umfang deutlich reduzieren, Intensität kurz halten, frisch werden.",
            "recovery", "Entlastungswoche: weniger Umfang, damit sich der Körper anpasst.");

    /** Ziel-Wochenumfang für jede Woche (Minuten). */
    private static double[] volumeCurve(List<Meta> layout, double start, double peak) {
        Double lastBuild = null;
        String prevKind = null;
        double[] out = new double[layout.size()];
        for (int i = 0; i < layout.size(); i++) {
            String kind = layout.get(i).kind();
            double target;
            if (kind.equals("build")) {
                if (lastBuild == null) target = start;
                else if ("recovery".equals(prevKind)) target = lastBuild; // nach Entlastung auf altem Niveau weitermachen
                else target = Math.min(lastBuild * 1.08, peak);
                lastBuild = target;
            } else if (kind.equals("recovery")) target = (lastBuild == null ? start : lastBuild) * 0.7;
            else if (kind.equals("taper")) target = (lastBuild == null ? start : lastBuild) * 0.75;
            else target = (lastBuild == null ? start : lastBuild) * 0.5;
            prevKind = kind;
            out[i] = target;
        }
        return out;
    }

    // ------------------------------------------------------------------ Einheiten-Bausteine

    private static ObjectNode step(String label, double durationMin, String intensity) {
        return Json.obj("label", label, "durationMin", durationMin, "intensity", intensity);
    }

    private static ArrayNode steps(ObjectNode... items) {
        ArrayNode a = Json.arr();
        for (ObjectNode s : items) a.add(s);
        return a;
    }

    private static String n(double v) {
        return Js.numberToString(v);
    }

    private static ObjectNode easyRun(double min, Ctx ctx, boolean strides, String title) {
        return Json.obj(
                "sport", "run",
                "type", "easy",
                "title", title != null ? title : (strides ? "Lockerer Lauf mit Steigerungen" : "Lockerer Dauerlauf"),
                "durationMin", min,
                "distanceKm", round1(min / EASY_PACE.get(ctx.level())),
                "intensity", "locker",
                "key", false,
                "description", "Ruhiges Tempo, bei dem du dich noch gut unterhalten kannst (Zone 2).",
                "steps", strides
                        ? steps(step("Lockerer Dauerlauf", min - 5, "Z2"),
                                step("6 × 20 s Steigerungslauf, dazwischen 60 s gehen", 5, "Z4"))
                        : steps(step("Lockerer Dauerlauf", min, "Z2")));
    }

    private static ObjectNode longRun(double min, Ctx ctx) {
        boolean withRacePace = ctx.phase().equals("Spezifisch") && List.of("half", "marathon").contains(ctx.goal()) && ctx.kind().equals("build");
        double racePart = withRacePace ? Math.min(30, round5(min * 0.25)) : 0;
        return Json.obj(
                "sport", "run",
                "type", "long",
                "title", withRacePace ? "Langer Lauf mit Endbeschleunigung" : "Langer Lauf",
                "durationMin", min,
                "distanceKm", round1(min / (EASY_PACE.get(ctx.level()) * 1.03)),
                "intensity", withRacePace ? "mittel" : "locker",
                "key", true,
                "isLong", true,
                "description", withRacePace
                        ? "Langer, ruhiger Lauf. Das letzte Stück im geplanten Wettkampftempo."
                        : "Wichtigste Einheit der Woche für die Ausdauer. Bewusst langsam laufen.",
                "steps", withRacePace
                        ? steps(step("Ruhiger Dauerlauf", min - racePart, "Z2"), step("Wettkampftempo", racePart, "Z3"))
                        : steps(step("Ruhiger Dauerlauf", min, "Z2")));
    }

    /** {...base, title, intensity, description, steps} */
    private static ObjectNode quality(ObjectNode base, String title, String intensity, String description, ArrayNode steps) {
        ObjectNode o = base.deepCopy();
        o.put("title", title);
        o.put("intensity", intensity);
        o.put("description", description);
        o.set("steps", steps);
        return o;
    }

    private static ObjectNode qualityRun(double min, Ctx ctx, int variant) {
        // Kurze Einheiten (Einsteiger): Ein- und Auslaufen schrumpfen mit
        double edge = min < 35 ? 5 : 10;
        double main = min - 2 * edge;
        ObjectNode base = Json.obj("sport", "run", "type", "quality", "durationMin", min,
                "distanceKm", round1(min / (EASY_PACE.get(ctx.level()) * 0.92)), "key", true);

        if (ctx.phase().equals("Grundlage") || ctx.kind().equals("taper")) {
            double reps = clamp(Math.floor(main / 3), 4, 10);
            return quality(base, "Fahrtspiel", "mittel", "Spielerischer Tempowechsel, um das Tempo zu üben, ohne voll zu belasten.",
                    steps(step("Einlaufen", edge, "Z2"), step(n(reps) + " × 1 min zügig, 2 min locker", main, "Z3"), step("Auslaufen", edge, "Z1")));
        }
        if (ctx.phase().equals("Aufbau")) {
            if (variant == 0) {
                return quality(base, "Tempodauerlauf", "mittel", "Gleichmäßig an der Schwelle: anstrengend, aber kontrolliert.",
                        steps(step("Einlaufen", edge, "Z2"), step("Tempodauerlauf an der Schwelle", main, "Z3–Z4"), step("Auslaufen", edge, "Z1")));
            }
            double reps = clamp(Math.floor(main / 5), 3, 8);
            return quality(base, "Intervalle 3 Minuten", "hart", "Verbessert die VO2max. Die Pausen locker traben.",
                    steps(step("Einlaufen", edge, "Z2"), step(n(reps) + " × 3 min zügig, 2 min Trabpause", main, "Z4"), step("Auslaufen", edge, "Z1")));
        }
        // Spezifische Phase: zielabhängig
        if (ctx.goal().equals("half") || ctx.goal().equals("marathon")) {
            String label = ctx.goal().equals("half") ? "Halbmarathon" : "Marathon";
            if (variant == 0) {
                double block = round5(main / 2 - 3);
                return quality(base, label + "-Renntempo", "mittel", "Tempo für den " + label + " verinnerlichen.",
                        steps(step("Einlaufen", edge, "Z2"), step("2 × " + n(block) + " min im " + label + "-Tempo, 5 min locker dazwischen", main, "Z3"),
                                step("Auslaufen", edge, "Z1")));
            }
            double reps = clamp(Math.floor(main / 6), 2, 6);
            return quality(base, "1000-m-Intervalle", "hart", "Schnelle Kilometer, um das Renntempo leichter wirken zu lassen.",
                    steps(step("Einlaufen", edge, "Z2"), step(n(reps) + " × 1000 m zügig, 2 min Trabpause", main, "Z4"), step("Auslaufen", edge, "Z1")));
        }
        if (variant == 0) {
            double reps = clamp(Math.floor(main / 3.5), 4, 12);
            return quality(base, "Kurze Intervalle (400 m)", "hart", "Schnelligkeit für 5 und 10 km.",
                    steps(step("Einlaufen", edge, "Z2"), step(n(reps) + " × 400 m schnell, 90 s Trabpause", main, "Z5"), step("Auslaufen", edge, "Z1")));
        }
        double reps = clamp(Math.floor(main / 6), 2, 6);
        return quality(base, "1000-m-Intervalle im Renntempo", "hart", "Wettkampftempo über längere Abschnitte.",
                steps(step("Einlaufen", edge, "Z2"), step(n(reps) + " × 1000 m im Wettkampftempo, 2 min Trabpause", main, "Z4"), step("Auslaufen", edge, "Z1")));
    }

    private static ObjectNode runnerStrength() {
        return Json.obj(
                "sport", "strength",
                "type", "strength",
                "title", "Kraft & Stabilität für Läufer",
                "durationMin", 30,
                "distanceKm", null,
                "intensity", "mittel",
                "key", false,
                "description", "Beugt Verletzungen vor und macht den Laufstil ökonomischer.",
                "steps", steps(
                        step("Kniebeugen 3 × 12", 6, "Kraft"),
                        step("Ausfallschritte 3 × 10 je Seite", 6, "Kraft"),
                        step("Glute Bridge 3 × 15", 5, "Kraft"),
                        step("Wadenheben 3 × 15", 4, "Kraft"),
                        step("Unterarmstütz 3 × 40 s", 5, "Rumpf"),
                        step("Seitstütz 3 × 30 s je Seite", 4, "Rumpf")));
    }

    private static ObjectNode swimSession(double min, Ctx ctx, boolean quality) {
        double main = Math.max(10, min - 25);
        String mainLabel;
        String intensity = "locker";
        if (!quality || ctx.phase().equals("Grundlage") || ctx.kind().equals("recovery")) {
            mainLabel = n(Math.max(4, Math.floor(main / 2.5))) + " × 100 m ruhig, 20 s Pause";
        } else if (ctx.phase().equals("Aufbau")) {
            mainLabel = n(Math.max(3, Math.floor(main / 5))) + " × 200 m zügig, 30 s Pause";
            intensity = "mittel";
        } else {
            mainLabel = n(Math.max(2, Math.floor(main / 9))) + " × 400 m im Wettkampftempo, 45 s Pause";
            intensity = "mittel";
        }
        return Json.obj(
                "sport", "swim",
                "type", quality ? "quality" : "technique",
                "title", quality ? "Schwimmen: Ausdauer & Tempo" : "Schwimmen: Technik & Grundlage",
                "durationMin", min,
                "distanceKm", round1((min / SWIM_PACE.get(ctx.level())) / 10),
                "intensity", intensity,
                "key", false,
                "description", "Saubere Technik spart im Wettkampf viel Kraft.",
                "steps", steps(
                        step("Einschwimmen, locker gemischt", 10, "Z1"),
                        step("Technik: 6 × 50 m Übungen (z. B. Abschlag, Faustschwimmen)", 10, "Technik"),
                        step(mainLabel, main, intensity.equals("locker") ? "Z2" : "Z3"),
                        step("Ausschwimmen", 5, "Z1")));
    }

    private static ObjectNode bikeSession(double min, Ctx ctx, boolean quality, boolean isLong) {
        double speed = BIKE_SPEED.get(ctx.level());
        if (quality && !ctx.kind().equals("recovery") && !ctx.phase().equals("Grundlage")) {
            double main = min - 25;
            boolean spec = ctx.phase().equals("Spezifisch");
            return Json.obj(
                    "sport", "bike",
                    "type", "quality",
                    "title", spec ? "Rad: Wettkampftempo" : "Rad: Sweet-Spot-Intervalle",
                    "durationMin", min,
                    "distanceKm", round1((min / 60) * speed * 1.05),
                    "intensity", spec ? "hart" : "mittel",
                    "key", true,
                    "description", spec ? "Lange Abschnitte im geplanten Renntempo." : "Knapp unter der Schwelle: viel Trainingswirkung bei überschaubarer Ermüdung.",
                    "steps", steps(
                            step("Einfahren", 15, "Z2"),
                            step(spec ? "2 × " + n(round5(main / 2 - 3)) + " min Renntempo, 5 min locker"
                                    : "3 × " + n(round5(main / 3 - 3)) + " min Sweet Spot, 5 min locker", main, spec ? "Z4" : "Z3–Z4"),
                            step("Ausfahren", 10, "Z1")));
        }
        return Json.obj(
                "sport", "bike",
                "type", isLong ? "long" : "easy",
                "title", isLong ? "Lange Grundlagenausfahrt" : quality ? "Rad: hohe Trittfrequenz" : "Lockere Radeinheit",
                "durationMin", min,
                "distanceKm", round1((min / 60) * speed),
                "intensity", "locker",
                "key", isLong,
                "isLong", isLong,
                "description", isLong ? "Gleichmäßig in Zone 2, ausreichend trinken und essen." : "Locker kurbeln, Fokus auf runden Tritt.",
                "steps", quality
                        ? steps(step("Locker einfahren", 15, "Z2"),
                                step("5 × 3 min mit 100+ Umdrehungen/min, 2 min locker", Math.max(10, min - 25), "Z2–Z3"),
                                step("Ausfahren", 10, "Z1"))
                        : steps(step(isLong ? "Lange Ausfahrt" : "Lockeres Radfahren", min, "Z2")));
    }

    private static ObjectNode brickSession(double bikeMin, double runMin, Ctx ctx) {
        boolean spec = ctx.phase().equals("Spezifisch");
        return Json.obj(
                "sport", "brick",
                "type", "brick",
                "title", "Koppeltraining Rad + Lauf",
                "durationMin", bikeMin + runMin,
                "distanceKm", round1((bikeMin / 60) * BIKE_SPEED.get(ctx.level()) + runMin / EASY_PACE.get(ctx.level())),
                "intensity", spec ? "mittel" : "locker",
                "key", true,
                "isLong", true,
                "description", "Gewöhnt die Beine an den Wechsel vom Rad auf das Laufen.",
                "steps", steps(
                        step("Rad, gleichmäßig", bikeMin, spec ? "Z2–Z3" : "Z2"),
                        step("Schneller Wechsel (Schuhe, Helm ab)", 0, "–"),
                        step("Lauf direkt im Anschluss", runMin, "Z3")));
    }

    private static final Map<String, List<String>> STRENGTH_ROUTINES = Map.of(
            "Ganzkörper A", List.of("Kniebeuge", "Bankdrücken", "Rudern vorgebeugt", "Rumänisches Kreuzheben", "Unterarmstütz"),
            "Ganzkörper B", List.of("Kreuzheben", "Schulterdrücken", "Latziehen oder Klimmzüge", "Ausfallschritte", "Liegestütze"),
            "Oberkörper", List.of("Bankdrücken", "Rudern am Kabel", "Schulterdrücken", "Latziehen", "Bizeps-Curls", "Trizepsdrücken"),
            "Unterkörper", List.of("Kniebeuge", "Rumänisches Kreuzheben", "Beinpresse", "Ausfallschritte", "Wadenheben"),
            "Push", List.of("Bankdrücken", "Schrägbankdrücken (Kurzhantel)", "Schulterdrücken", "Seitheben", "Dips"),
            "Pull", List.of("Kreuzheben", "Klimmzüge oder Latziehen", "Rudern am Kabel", "Face Pulls", "Bizeps-Curls"),
            "Beine", List.of("Kniebeuge", "Beinpresse", "Beinbeuger", "Ausfallschritte", "Wadenheben"));

    private static ObjectNode strengthSession(String routine, Ctx ctx) {
        int sets;
        String reps;
        int rpe;
        if (ctx.kind().equals("recovery") || ctx.kind().equals("taper")) {
            sets = 2;
            reps = "10";
            rpe = 6;
        } else if (ctx.phase().equals("Grundlage")) {
            sets = 3;
            reps = "12";
            rpe = 7;
        } else if (ctx.phase().equals("Aufbau")) {
            sets = 4;
            reps = "8–10";
            rpe = 8;
        } else {
            sets = 4;
            reps = "5–6";
            rpe = 8;
        }
        List<String> exercises = STRENGTH_ROUTINES.get(routine);
        double duration = round5(10 + exercises.size() * sets * 2.2);
        ArrayNode stepList = steps(step("Aufwärmen: 5 min Rad/Rudern + Mobilisation", 10, "Z1"));
        for (String ex : exercises) stepList.add(step(ex + " " + sets + " × " + reps, round5(sets * 2.2), "RPE " + rpe));
        return Json.obj(
                "sport", "strength",
                "type", "strength",
                "title", "Krafttraining: " + routine,
                "durationMin", duration,
                "distanceKm", null,
                "intensity", "mittel",
                "key", false,
                "description", sets + " Sätze à " + reps + " Wiederholungen, Anstrengung ca. " + rpe + "/10 (2–3 Wiederholungen „im Tank“).",
                "steps", stepList);
    }

    private static ObjectNode mobilitySession() {
        return Json.obj(
                "sport", "mobility",
                "type", "mobility",
                "title", "Mobilität & Dehnen",
                "durationMin", 25,
                "distanceKm", null,
                "intensity", "locker",
                "key", false,
                "description", "Beweglichkeit und aktive Erholung.",
                "steps", steps(
                        step("Faszienrolle Beine & Rücken", 8, "locker"),
                        step("Hüftöffner, Brustwirbelsäule mobilisieren", 10, "locker"),
                        step("Atemübung im Liegen", 7, "locker")));
    }

    private static ObjectNode cardioSession(double min, Ctx ctx, boolean intervals, boolean alt) {
        if (!alt) {
            if (intervals && !ctx.kind().equals("recovery")) {
                boolean hard = !ctx.level().equals("beginner") && !ctx.phase().equals("Grundlage");
                return Json.obj(
                        "sport", "run", "type", "quality", "title", "Intervall-Lauf", "durationMin", min,
                        "distanceKm", round1(min / (EASY_PACE.get(ctx.level()) * 0.95)), "intensity", hard ? "hart" : "mittel", "key", true,
                        "description", "Kurze, zügige Abschnitte verbessern die Ausdauer schnell.",
                        "steps", steps(
                                step("Einlaufen", 10, "Z2"),
                                step(n(clamp(Math.floor((min - 15) / 2), 4, 10)) + " × 1 min zügig, 1 min gehen/traben", min - 15, hard ? "Z4" : "Z3"),
                                step("Auslaufen", 5, "Z1")));
            }
            return easyRun(min, ctx, false, "Ausdauerlauf");
        }
        return bikeSession(min, ctx, false, false);
    }

    // ------------------------------------------------------------------ Wochen je Zielgruppe

    private static List<ObjectNode> runWeek(double w, Ctx ctx, List<Integer> days) {
        int d = days.size();
        List<ObjectNode> sessions = new ArrayList<>();

        double longShare = Map.of(3, 0.4, 4, 0.35, 5, 0.3, 6, 0.27).get(d);
        if (ctx.goal().equals("marathon")) longShare += 0.05;
        double longMin = Math.min(round5(w * longShare), LONG_RUN_MAX.get(ctx.goal()));
        sessions.add(longRun(longMin, ctx));

        int qualityCount = 0;
        if (ctx.kind().equals("taper")) qualityCount = 1;
        else if (ctx.kind().equals("build")) {
            if (ctx.phase().equals("Grundlage")) qualityCount = ctx.level().equals("beginner") ? 0 : 1;
            else if (ctx.phase().equals("Aufbau")) qualityCount = ctx.level().equals("advanced") && d >= 5 ? 2 : 1;
            else qualityCount = ctx.level().equals("beginner") ? 1 : d >= 4 ? 2 : 1;
        }
        int strength = d >= 5 && !ctx.kind().equals("taper") ? 1 : 0;
        int easyCount = d - 1 - qualityCount - strength;
        double qualityMin = round5(clamp(w * (ctx.kind().equals("taper") ? 0.15 : 0.18), ctx.level().equals("beginner") ? 25 : 30, 75));
        // Lockere Läufe bleiben immer deutlich kürzer als der lange Lauf
        double easyMin = easyCount > 0
                ? round5(clamp((w - longMin - qualityCount * qualityMin) / easyCount, 20, Math.min(75, Math.max(20, longMin - 10))))
                : 0;

        for (int i = 0; i < qualityCount; i += 1) sessions.add(qualityRun(qualityMin, ctx, (ctx.weekIndex() + i) % 2));
        for (int i = 0; i < easyCount; i += 1) {
            // Einsteiger üben in der Grundlage Steigerungen statt harter Einheiten
            sessions.add(easyRun(easyMin, ctx, i == 0 && qualityCount == 0, null));
        }
        if (strength == 1) sessions.add(runnerStrength());
        return sessions;
    }

    private record Slot(String s, boolean quality, boolean isLong, boolean brick) {
    }

    private static Slot slot(String s) {
        return new Slot(s, false, false, false);
    }

    private static Slot quality(String s) {
        return new Slot(s, true, false, false);
    }

    private static final Map<Integer, List<Slot>> TRI_SLOTS = Map.of(
            3, List.of(slot("swim"), quality("run"), new Slot("bike", false, true, true)),
            4, List.of(slot("swim"), quality("run"), quality("bike"), new Slot("bike", false, true, true)),
            5, List.of(slot("swim"), quality("run"), quality("bike"), quality("swim"), new Slot("bike", false, true, true)),
            6, List.of(slot("swim"), quality("run"), quality("bike"), quality("swim"), new Slot("run", false, true, false),
                    new Slot("bike", false, true, true)));

    private static double weight(Slot slot) {
        return slot.isLong() ? 1.6 : 1;
    }

    private static List<ObjectNode> triWeek(double w, Ctx ctx, List<Integer> days) {
        List<Slot> slots = TRI_SLOTS.get(days.size());
        double poolSwim = w * 0.22;
        double poolBike = w * 0.46;
        double poolRun = w * 0.32;
        double brickRun = ctx.phase().equals("Grundlage") || !ctx.kind().equals("build") ? 0 : ctx.phase().equals("Aufbau") ? 15 : 20;
        poolRun -= brickRun;

        // In Entlastungs- und Taperwochen dürfen Einheiten kürzer sein, sonst würde die Woche nicht leichter
        boolean easyWeek = !ctx.kind().equals("build");
        double minSwim = easyWeek ? 20 : 25;
        double minRun = easyWeek ? 20 : 25;
        double minBike = easyWeek ? 30 : 40;
        double minLongBike = easyWeek ? 45 : 60;

        List<ObjectNode> out = new ArrayList<>();
        for (Slot slot : slots) {
            double total = 0;
            for (Slot x : slots) if (x.s().equals(slot.s())) total = total + weight(x);
            double pool = slot.s().equals("swim") ? poolSwim : slot.s().equals("bike") ? poolBike : poolRun;
            double share = (pool * weight(slot)) / total;
            boolean isQuality = slot.quality() && ctx.kind().equals("build");
            if (slot.s().equals("swim")) {
                out.add(swimSession(round5(clamp(share, minSwim, 75)), ctx, isQuality));
                continue;
            }
            if (slot.s().equals("run")) {
                // Der lange Tag gehört beim Triathlon der Rad-/Koppeleinheit
                if (slot.isLong()) {
                    ObjectNode run = longRun(round5(clamp(share, 40, 110)), ctx);
                    run.put("isLong", false);
                    out.add(run);
                    continue;
                }
                double maxRun = Map.of("beginner", 45.0, "intermediate", 60.0, "advanced", 70.0).get(ctx.level());
                out.add(isQuality && !ctx.phase().equals("Grundlage")
                        ? qualityRun(round5(clamp(share, 30, maxRun)), ctx, ctx.weekIndex() % 2)
                        : easyRun(round5(clamp(share, minRun, maxRun)), ctx, true, null));
                continue;
            }
            if (slot.isLong()) {
                double bikeMin = round5(clamp(share, minLongBike, 240));
                out.add(brickRun > 0 && slot.brick() ? brickSession(bikeMin, brickRun, ctx) : bikeSession(bikeMin, ctx, false, true));
                continue;
            }
            out.add(bikeSession(round5(clamp(share, minBike, 90)), ctx, isQuality, false));
        }
        return out;
    }

    private static List<ObjectNode> fitnessWeek(Ctx ctx, List<Integer> days) {
        int d = days.size();
        double base = Map.of("beginner", 25.0, "intermediate", 35.0, "advanced", 45.0).get(ctx.level());
        double growth = Math.min(1.5, Math.pow(1.05, ctx.buildIndex()));
        double factor = ctx.kind().equals("recovery") ? 0.7 : 1;
        double cardioMin = round5(base * growth * factor);
        boolean altCardio = ctx.weekIndex() % 2 == 1;
        List<ObjectNode> sessions = new ArrayList<>(List.of(
                strengthSession("Ganzkörper A", ctx),
                cardioSession(cardioMin, ctx, false, altCardio),
                strengthSession("Ganzkörper B", ctx)));
        if (d >= 4) sessions.add(mobilitySession());
        if (d >= 5) sessions.add(cardioSession(round5(cardioMin * 0.8), ctx, true, false));
        if (d >= 6) {
            ObjectNode longOne = cardioSession(round5(cardioMin * 1.4), ctx, false, !altCardio);
            longOne.put("key", true);
            longOne.put("isLong", true);
            longOne.put("title", "Lange Ausdauereinheit");
            sessions.add(longOne);
        }
        return sessions;
    }

    // ------------------------------------------------------------------ Individuell (eigene Kombination)

    private static final Map<String, String> MIX_NAMES = Map.of("strength", "Kraft", "run", "Laufen", "bike", "Rad", "swim", "Schwimmen",
            "walk", "Gehen", "mobility", "Mobilität");

    /** „Individuell: Kraft, Laufen & Rad“ */
    static String mixTitle(PlanProvider.Mix mix) {
        List<String> names = new ArrayList<>();
        if (mix != null) {
            for (String s : PlanProvider.Mix.ORDER) if (mix.sports().contains(s)) names.add(MIX_NAMES.get(s));
            if (mix.other() != null) names.add(mix.other());
        }
        if (names.isEmpty()) return "Individuell";
        if (names.size() == 1) return "Individuell: " + names.get(0);
        return "Individuell: " + String.join(", ", names.subList(0, names.size() - 1)) + " & " + names.get(names.size() - 1);
    }

    private static ObjectNode walkSession(double min, boolean isLong) {
        return Json.obj("sport", "walk", "type", isLong ? "long" : "easy", "title", isLong ? "Lange Wanderung / Walking" : "Zügiges Gehen",
                "durationMin", min, "distanceKm", round1(min / 11), "intensity", "locker", "key", isLong, "isLong", isLong,
                "description", "Zügig gehen, so dass du dich noch unterhalten kannst – schont die Gelenke.",
                "steps", steps(step("Locker einlaufen", 5, "Z1"), step("Zügig gehen", min - 10, "Z2"), step("Ausgehen", 5, "Z1")));
    }

    private static ObjectNode otherSession(String name, double min) {
        return Json.obj("sport", "other", "type", "custom", "title", name, "durationMin", min, "distanceKm", null, "intensity", "mittel",
                "key", false, "description", "Dein Wunschtraining – Inhalt und Tempo nach Gefühl.", "steps", Json.arr());
    }

    /**
     * Woche aus frei gewählten Sportarten: Die Trainingstage werden reihum verteilt (Kraft, Laufen, Rad, Schwimmen, Gehen,
     * Mobilität, eigene Sportart). Kommt eine Ausdauersportart mehrmals vor, ist eine Einheit in Aufbauwochen eine
     * Qualitätseinheit; die häufigste Ausdauersportart bekommt die lange Einheit am letzten Trainingstag.
     */
    static List<ObjectNode> mixWeek(Ctx ctx, List<Integer> days, PlanProvider.Mix mix) {
        List<String> sports = new ArrayList<>();
        if (mix != null) for (String s : PlanProvider.Mix.ORDER) if (mix.sports().contains(s)) sports.add(s);
        if (mix != null && mix.other() != null) sports.add("other");
        if (sports.isEmpty()) sports.add("run");
        // Mobilität und eigene Sportart höchstens einmal pro Woche, solange es andere gibt
        List<String> repeatable = new ArrayList<>();
        for (String s : sports) if (!s.equals("mobility") && !s.equals("other")) repeatable.add(s);
        if (repeatable.isEmpty()) repeatable = sports;
        List<String> slots = new ArrayList<>(sports.subList(0, Math.min(sports.size(), days.size())));
        for (int i = 0; slots.size() < days.size(); i++) slots.add(repeatable.get(i % repeatable.size()));

        double base = Map.of("beginner", 30.0, "intermediate", 40.0, "advanced", 50.0).get(ctx.level());
        double growth = Math.min(1.5, Math.pow(1.05, ctx.buildIndex()));
        double min = round5(base * growth * (ctx.kind().equals("recovery") ? 0.7 : 1));
        boolean build = ctx.kind().equals("build");

        // Lange Einheit: häufigste Ausdauersportart (bei Gleichstand die zuerst gewählte)
        String longSport = null;
        int best = 0;
        for (String s : List.of("run", "bike", "swim", "walk")) {
            int count = java.util.Collections.frequency(slots, s);
            if (count > best) {
                best = count;
                longSport = s;
            }
        }
        int longIndex = longSport == null || days.size() < 3 ? -1 : slots.lastIndexOf(longSport);

        Map<String, Integer> seen = new java.util.HashMap<>();
        List<ObjectNode> out = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            String s = slots.get(i);
            int n = seen.merge(s, 1, Integer::sum);
            boolean isLong = i == longIndex;
            boolean quality = build && n == 2 && !isLong;
            ObjectNode session = switch (s) {
                case "strength" -> strengthSession(n % 2 == 1 ? "Ganzkörper A" : "Ganzkörper B", ctx);
                case "run" -> isLong ? longRun(round5(clamp(min * 1.5, 40, 120)), ctx)
                        : quality ? qualityRun(round5(clamp(min, 30, 60)), ctx, ctx.weekIndex() % 2)
                        : easyRun(round5(clamp(min, 20, 60)), ctx, false, "Ausdauerlauf");
                case "bike" -> bikeSession(round5(clamp(min * (isLong ? 2.2 : 1.4), 30, isLong ? 180 : 90)), ctx, quality, isLong);
                case "swim" -> swimSession(round5(clamp(min * (isLong ? 1.3 : 1), 20, 75)), ctx, quality);
                case "walk" -> walkSession(round5(clamp(min * (isLong ? 2 : 1.3), 30, 150)), isLong);
                case "mobility" -> mobilitySession();
                default -> otherSession(mix != null && mix.other() != null ? mix.other() : "Training", round5(clamp(min * 1.4, 45, 90)));
            };
            if (isLong) {
                session.put("isLong", true);
                session.put("key", true);
            } else {
                session.put("isLong", false);
            }
            out.add(session);
        }
        return out;
    }

    private static List<ObjectNode> strengthWeek(Ctx ctx, List<Integer> days) {
        int d = days.size();
        List<String> plan = switch (d) {
            case 3 -> ctx.weekIndex() % 2 == 0 ? List.of("Ganzkörper A", "Ganzkörper B", "Ganzkörper A") : List.of("Ganzkörper B", "Ganzkörper A", "Ganzkörper B");
            case 4 -> List.of("Oberkörper", "Unterkörper", "Oberkörper", "Unterkörper");
            case 5 -> List.of("Push", "Pull", "Beine", "Oberkörper", "Unterkörper");
            default -> List.of("Push", "Pull", "Beine", "Push", "Pull", "Beine");
        };
        List<ObjectNode> out = new ArrayList<>();
        for (String r : plan) out.add(strengthSession(r, ctx));
        return out;
    }

    // ------------------------------------------------------------------ Tage zuweisen

    private static <T> List<List<T>> permutations(List<T> items) {
        if (items.size() <= 1) return List.of(items);
        List<List<T>> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            List<T> rest = new ArrayList<>(items.subList(0, i));
            rest.addAll(items.subList(i + 1, items.size()));
            for (List<T> perm : permutations(rest)) {
                List<T> p = new ArrayList<>();
                p.add(items.get(i));
                p.addAll(perm);
                out.add(p);
            }
        }
        return out;
    }

    private static boolean isKey(JsonNode s) {
        return Json.truthy(s.get("key")) || "hart".equals(Json.str(s, "intensity"));
    }

    private static ObjectNode withDay(ObjectNode s, int day) {
        ObjectNode copy = s.deepCopy();
        copy.put("day", day);
        return copy;
    }

    /**
     * Verteilt die Einheiten auf die Trainingstage: Die lange Einheit kommt auf den langen Tag,
     * die übrigen so, dass möglichst keine zwei Schlüsseleinheiten direkt aufeinander folgen.
     */
    private static List<ObjectNode> assignDays(List<ObjectNode> sessions, List<Integer> days) {
        List<Integer> sorted = new ArrayList<>(days);
        sorted.sort(Integer::compare);
        int longDay = sorted.get(sorted.size() - 1);
        int longIdx = -1;
        for (int i = 0; i < sessions.size(); i++) {
            if (Json.truthy(sessions.get(i).get("isLong"))) {
                longIdx = i;
                break;
            }
        }
        List<ObjectNode> fixed = new ArrayList<>();
        if (longIdx >= 0) fixed.add(withDay(sessions.get(longIdx), longDay));
        List<ObjectNode> others = new ArrayList<>();
        for (int i = 0; i < sessions.size(); i++) if (i != longIdx) others.add(sessions.get(i));
        List<Integer> freeDays = new ArrayList<>();
        for (int d : sorted) if (longIdx < 0 || d != longDay) freeDays.add(d);

        List<ObjectNode> best = null;
        int bestScore = Integer.MAX_VALUE;
        for (List<ObjectNode> perm : permutations(others)) {
            List<ObjectNode> placed = new ArrayList<>(fixed);
            for (int i = 0; i < perm.size(); i++) placed.add(withDay(perm.get(i), freeDays.get(i)));
            List<Integer> keyDays = new ArrayList<>();
            for (ObjectNode s : placed) if (isKey(s)) keyDays.add(s.get("day").asInt());
            keyDays.sort(Integer::compare);
            int score = 0;
            for (int i = 1; i < keyDays.size(); i += 1) if (keyDays.get(i) - keyDays.get(i - 1) == 1) score += 1;
            if (score < bestScore) {
                bestScore = score;
                best = placed;
            }
            if (score == 0) break;
        }
        best.sort(Comparator.comparingInt(s -> s.get("day").asInt()));
        return best;
    }

    // ------------------------------------------------------------------ Wettkampfwoche

    private static ObjectNode raceSession(Ctx ctx) {
        double pace = EASY_PACE.get(ctx.level());
        JsonNode goalDef = Constants.TRAINING_GOALS.get(ctx.goal());
        if (goalDef.get("family").asText().equals("run")) {
            double raceKm = goalDef.get("raceKm").asDouble();
            String label = goalDef.get("label").asText();
            long minutes = Math.round(raceKm * pace * RACE_PACE_FACTOR.get(ctx.goal()));
            return Json.obj(
                    "sport", "run", "type", "race", "title", "Wettkampf: " + label,
                    "durationMin", minutes,
                    "distanceKm", raceKm, "intensity", "wettkampf", "key", true,
                    "description", "Dein Ziel! Locker beginnen, gleichmäßig laufen, am Ende alles geben.",
                    "steps", steps(
                            step("10 min einlaufen mit 3 Steigerungen", 10, "Z2"),
                            step(label + " im Wettkampftempo", minutes, "Wettkampf")));
        }
        boolean sprint = ctx.goal().equals("tri_sprint");
        double swimKm = sprint ? 0.75 : 1.5;
        double bikeKm = sprint ? 20 : 40;
        double runKm = sprint ? 5 : 10;
        long swimMin = Math.round(swimKm * 10 * SWIM_PACE.get(ctx.level()));
        long bikeMin = Math.round((bikeKm / (BIKE_SPEED.get(ctx.level()) * 1.1)) * 60);
        long runMin = Math.round(runKm * pace * 0.92);
        return Json.obj(
                "sport", "triathlon", "type", "race", "title", "Wettkampf: " + goalDef.get("label").asText(),
                "durationMin", swimMin + bikeMin + runMin + 5, "distanceKm", swimKm + bikeKm + runKm, "intensity", "wettkampf", "key", true,
                "description", "Dein Ziel! Wechselzone vorher in Ruhe vorbereiten.",
                "steps", steps(
                        step("Schwimmen " + n(swimKm).replace('.', ',') + " km", swimMin, "Wettkampf"),
                        step("Wechsel 1", 2, "–"),
                        step("Rad " + n(bikeKm) + " km", bikeMin, "Wettkampf"),
                        step("Wechsel 2", 1, "–"),
                        step("Laufen " + n(runKm) + " km", runMin, "Wettkampf")));
    }

    private static List<ObjectNode> raceWeek(Ctx ctx, List<Integer> days, int eventDow) {
        String family = Constants.TRAINING_GOALS.get(ctx.goal()).get("family").asText();
        // Am Tag vor dem Wettkampf: Ruhetag
        List<Integer> available = new ArrayList<>();
        days.stream().sorted().filter(d -> d < eventDow - 1).forEach(available::add);
        int count = Math.min(Math.min(available.size(), Math.max(1, days.size() - 2)), 3);
        List<Integer> chosen = available.subList(available.size() - count, available.size());
        List<ObjectNode> sessions = new ArrayList<>();
        for (int i = 0; i < chosen.size(); i++) {
            int day = chosen.get(i);
            if (family.equals("tri")) {
                List<ObjectNode> variants = List.of(swimSession(30, ctx, false), bikeSession(40, ctx, false, false), easyRun(20, ctx, true, null));
                sessions.add(withDay(variants.get(i % 3), day));
            } else {
                sessions.add(withDay(easyRun(i == chosen.size() - 1 ? 20 : 30, ctx, true, null), day));
            }
        }
        sessions.add(withDay(raceSession(ctx), eventDow));
        return sessions;
    }

    // ------------------------------------------------------------------ Umfang feinjustieren

    private static final Set<String> ENDURANCE = Set.of("run", "bike", "swim", "brick", "walk");

    private static boolean isEndurance(JsonNode s) {
        return ENDURANCE.contains(Json.str(s, "sport"));
    }

    private static double duration(JsonNode s) {
        return s.get("durationMin").asDouble();
    }

    /** Ausdauerminuten einer Woche (ohne Wettkampf). */
    public static double enduranceMinutes(Iterable<JsonNode> sessions) {
        double sum = 0;
        for (JsonNode s : sessions) {
            if (isEndurance(s) && !"wettkampf".equals(Json.str(s, "intensity"))) sum = sum + Js.number(s.get("durationMin"));
        }
        return sum;
    }

    /** Erlaubter Umfang nach der 10-%-Regel (bei sehr kleinen Umfängen mind. +5 min wegen Rundung). */
    public static double volumeLimit(double reference) {
        return Math.max(reference * 1.1, reference + 5);
    }

    private static List<JsonNode> list(ArrayNode a) {
        List<JsonNode> out = new ArrayList<>();
        a.forEach(out::add);
        return out;
    }

    /** Erster Eintrag mit der längsten Dauer (wie sort(absteigend)[0]). */
    private static ObjectNode longest(List<JsonNode> candidates) {
        ObjectNode best = null;
        for (JsonNode s : candidates) if (best == null || duration(s) > duration(best)) best = (ObjectNode) s;
        return best;
    }

    /** Den längsten Abschnitt kürzen (meist der Hauptteil), damit Ein-/Auslaufen gleich bleiben. */
    private static void shortenLongestStep(ObjectNode session) {
        ArrayNode steps = (ArrayNode) session.get("steps");
        ObjectNode longestStep = (ObjectNode) steps.get(0);
        for (JsonNode b : steps) if (duration(b) > duration(longestStep)) longestStep = (ObjectNode) b;
        longestStep.set("durationMin", Json.num(Math.max(0, duration(longestStep) - 5)));
    }

    /** Kürzt lockere Einheiten, falls Rundungen den Umfang um mehr als 10 % steigen lassen. */
    private static void enforceVolumeRule(List<ObjectNode> weeks) {
        Double reference = null;
        for (ObjectNode week : weeks) {
            ArrayNode sessions = (ArrayNode) week.get("sessions");
            boolean build = week.get("kind").asText().equals("build");
            if (build && reference != null) {
                double limit = volumeLimit(reference);
                int guard = 50;
                while (enduranceMinutes(sessions) > limit && guard > 0) {
                    guard -= 1;
                    List<JsonNode> first = new ArrayList<>();
                    for (JsonNode s : sessions) if (isEndurance(s) && !Json.truthy(s.get("key")) && duration(s) > 20) first.add(s);
                    ObjectNode candidate = longest(first);
                    if (candidate == null) {
                        List<JsonNode> second = new ArrayList<>();
                        for (JsonNode s : sessions) {
                            if (isEndurance(s) && duration(s) > 30 && !"wettkampf".equals(Json.str(s, "intensity"))) second.add(s);
                        }
                        candidate = longest(second);
                    }
                    if (candidate == null) break;
                    candidate.set("durationMin", Json.num(duration(candidate) - 5));
                    shortenLongestStep(candidate);
                }
            }
            if (build) reference = enduranceMinutes(sessions);
        }
    }

    private static double totalMinutes(ArrayNode sessions) {
        double sum = 0;
        for (JsonNode s : sessions) if (!"wettkampf".equals(Json.str(s, "intensity"))) sum = sum + duration(s);
        return sum;
    }

    /**
     * Entlastungswochen müssen spürbar leichter sein (max. 85 % der Vorwoche).
     * Mindestdauern einzelner Einheiten verhindern das manchmal, dann wird hier nachgekürzt
     * und notfalls eine lockere Einheit gestrichen.
     */
    private static void enforceRecovery(List<ObjectNode> weeks) {
        for (int i = 1; i < weeks.size(); i += 1) {
            ObjectNode week = weeks.get(i);
            if (!week.get("kind").asText().equals("recovery")) continue;
            ArrayNode sessions = (ArrayNode) week.get("sessions");
            double limit = totalMinutes((ArrayNode) weeks.get(i - 1).get("sessions")) * 0.85;
            int guard = 60;
            while (totalMinutes(sessions) > limit && guard > 0) {
                guard -= 1;
                List<JsonNode> first = new ArrayList<>();
                for (JsonNode s : sessions) if (!Json.truthy(s.get("key")) && duration(s) > 20) first.add(s);
                ObjectNode candidate = longest(first);
                if (candidate == null) {
                    List<JsonNode> second = new ArrayList<>();
                    for (JsonNode s : sessions) if (duration(s) > 30) second.add(s);
                    candidate = longest(second);
                }
                if (candidate == null) {
                    // Alles schon minimal: eine lockere Einheit streichen (mehr Ruhe = echte Entlastung)
                    int idx = -1;
                    for (int k = 0; k < sessions.size(); k++) {
                        JsonNode s = sessions.get(k);
                        if (!Json.truthy(s.get("key")) && "locker".equals(Json.str(s, "intensity"))) {
                            idx = k;
                            break;
                        }
                    }
                    if (idx < 0 || sessions.size() <= 2) break;
                    sessions.remove(idx);
                    continue;
                }
                double newDuration = duration(candidate) - 5;
                candidate.set("durationMin", Json.num(newDuration));
                JsonNode dist = candidate.get("distanceKm");
                if (Json.truthy(dist)) {
                    candidate.set("distanceKm", Json.num(Math.round(dist.asDouble() * ((newDuration) / (newDuration + 5)) * 10) / 10.0));
                }
                shortenLongestStep(candidate);
            }
        }
    }

    // ------------------------------------------------------------------ Hauptfunktion

    /**
     * @param goal      Schlüssel aus TRAINING_GOALS
     * @param level     beginner | intermediate | advanced
     * @param startDate gewünschter Start (YYYY-MM-DD)
     * @param eventDate Wettkampftag oder null
     * @param weeks     Dauer ohne Wettkampf oder null (Standard des Ziels)
     * @param inputDays Trainingstage 0–6 (3 bis 6 Tage) oder null (Standard: 4 Tage)
     */
    public static ObjectNode generateTrainingPlan(String goal, String level, String startDate, String eventDate, Integer weeks,
                                                  List<Integer> inputDays) {
        return generateTrainingPlan(goal, level, startDate, eventDate, weeks, inputDays, null);
    }

    /** @param mix Sportarten für das Ziel „Individuell“ (sonst null) */
    public static ObjectNode generateTrainingPlan(String goal, String level, String startDate, String eventDate, Integer weeks,
                                                  List<Integer> inputDays, PlanProvider.Mix mix) {
        JsonNode goalDef = Constants.TRAINING_GOALS.get(goal);
        String family = goalDef.get("family").asText();
        List<Integer> days = new ArrayList<>(new LinkedHashSet<>(inputDays != null ? inputDays : DEFAULT_DAYS.get(4)));
        days.sort(Integer::compare);
        String planStart = planStartMonday(startDate);
        boolean hasEvent = eventDate != null && !eventDate.isEmpty() && List.of("run", "tri").contains(family);
        int totalWeeks = hasEvent
                ? Math.floorDiv(Dates.diffDays(planStart, eventDate), 7) + 1
                : (weeks != null ? weeks : goalDef.get("defaultWeeks").asInt());

        List<Meta> layout = weekPlanLayout(totalWeeks, hasEvent, goal);
        double[] guide = volumeGuide(goal, level);
        double[] volumes = guide != null ? volumeCurve(layout, guide[0], guide[1]) : new double[0];
        int eventDow = hasEvent ? Dates.weekdayIndex(eventDate) : -1;

        int buildIndex = 0;
        List<ObjectNode> weekList = new ArrayList<>();
        for (int weekIndex = 0; weekIndex < layout.size(); weekIndex++) {
            Meta meta = layout.get(weekIndex);
            Ctx ctx = new Ctx(meta.kind(), meta.phase(), goal, level, weekIndex, buildIndex);
            if (meta.kind().equals("build")) buildIndex += 1;
            List<ObjectNode> sessions;
            if (meta.kind().equals("race")) sessions = raceWeek(ctx, days, eventDow);
            else {
                List<ObjectNode> raw;
                if (family.equals("run")) raw = runWeek(volumes[weekIndex], ctx, days);
                else if (family.equals("tri")) raw = triWeek(volumes[weekIndex], ctx, days);
                else if (family.equals("fitness")) raw = fitnessWeek(ctx, days);
                else if (family.equals("mix")) raw = mixWeek(ctx, days, mix);
                else raw = strengthWeek(ctx, days);
                sessions = assignDays(raw, days);
            }
            ArrayNode sessionArray = Json.arr();
            for (ObjectNode s : sessions) {
                ObjectNode copy = s.deepCopy();
                copy.remove("isLong");
                sessionArray.add(copy);
            }
            weekList.add(Json.obj(
                    "week", weekIndex + 1,
                    "phase", meta.phase(),
                    "kind", meta.kind(),
                    "focus", meta.kind().equals("recovery") ? FOCUS.get("recovery") : FOCUS.get(meta.phase()),
                    "sessions", sessionArray));
        }

        enforceVolumeRule(weekList);
        enforceRecovery(weekList);

        String levelLabel = Map.of("beginner", "Einsteiger", "intermediate", "Fortgeschrittene", "advanced", "Ambitionierte").get(level);
        String label = family.equals("mix") ? mixTitle(mix) : goalDef.get("label").asText();
        return Json.obj(
                "title", hasEvent ? label + " – " + totalWeeks + "-Wochen-Plan" : label + " – " + totalWeeks + " Wochen",
                "summary", totalWeeks + " Wochen für " + levelLabel + " mit " + days.size() + " Trainingstagen pro Woche. "
                        + (hasEvent ? "Aufbau in Phasen mit Formzuspitzung zum Wettkampf. " : "Aufbau in Phasen mit regelmäßigen Entlastungswochen. ")
                        + "Lockere Einheiten bilden die Basis, harte Einheiten sind gezielt verteilt.",
                "planStart", planStart,
                "weeks", Json.arr(weekList));
    }
}
