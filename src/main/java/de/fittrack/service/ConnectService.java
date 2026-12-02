package de.fittrack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.AvatarCatalog;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.ConnectRepository;
import de.fittrack.repository.ConnectRepository.Friendship;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.repository.WorkoutRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Connect: mit Freunden verbinden, ausgewählte Fitnessdaten teilen und gemeinsam trainieren.
 *
 * <ul>
 *   <li><b>Verbinden</b> per Einladungslink (gilt 7 Tage, einmal). Es gibt keine Suche nach Namen oder E-Mail-Adressen –
 *       so erfährt niemand, wer FitTrack nutzt.</li>
 *   <li><b>Teilen</b> legt jeder für jede Verbindung selbst fest (Bereiche wie „Trainings“ oder „Körperwerte“). Standard:
 *       nur Trainings und Trainingsplan. Was nicht freigegeben ist, verlässt den Server nicht.</li>
 *   <li><b>Gemeinsame Trainings</b>: Terminvorschläge aus beiden Plänen (der des Freundes nur, wenn er ihn teilt) und dem
 *       Wetter am eigenen Ort; nach der Zusage steht die Einheit bei beiden im Plan „Gemeinsame Trainings“
 *       und damit auch im Kalender-Abo.</li>
 * </ul>
 */
public final class ConnectService {

    private static final Logger LOG = Logger.getLogger(ConnectService.class.getName());
    static final int INVITE_DAYS = 7;
    static final int SUGGEST_DAYS = 14;
    static final int MAX_DAYS_AHEAD = 60;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN);

    /** Ein Bereich, der geteilt werden kann. */
    public record Category(String key, String label, String description, boolean defaultOn) {
    }

    public static final Map<String, Category> CATEGORIES = new LinkedHashMap<>();

    static {
        for (Category c : List.of(
                new Category("activity", "Trainings & Serie", "Absolvierte Trainings der letzten 4 Wochen und deine Trainingsserie", true),
                new Category("plan", "Trainingsplan", "Geplante Einheiten der nächsten zwei Wochen – so findet ihr leichter gemeinsame Termine", true),
                new Category("energy", "Energielevel", "Wie erholt du heute bist", false),
                new Category("body", "Körperwerte", "Gewicht, Ruhepuls, VO2max und Fitnessalter", false),
                new Category("nutrition", "Ernährung", "Kalorien heute im Vergleich zum Ziel und erfasste Tage der Woche", false))) {
            CATEGORIES.put(c.key(), c);
        }
    }

    /** Benachrichtigung über Telegram (wird beim Start von TelegramConnect gesetzt; in Tests ersetzbar). */
    public interface Notifier {
        void invited(ObjectNode joint, User creator, User partner);

        void answered(ObjectNode joint, User from, User to, String status);

        void connected(User inviter, User friend);
    }

    private static volatile Notifier notifier;

    public static void setNotifier(Notifier n) {
        notifier = n;
    }

    private static void notify(Consumer<Notifier> action) {
        Notifier n = notifier;
        if (n == null) return;
        try {
            action.accept(n);
        } catch (RuntimeException e) {
            LOG.warning("[Connect] Benachrichtigung fehlgeschlagen: " + e.getMessage());
        }
    }

    private ConnectService() {
    }

    // ------------------------------------------------------------------ Personen

    public static String nameOf(User u) {
        String name = u.profile().path("name").asText("").trim();
        return name.isEmpty() ? "Jemand" : name;
    }

    public static String firstName(User u) {
        String name = nameOf(u);
        int space = name.indexOf(' ');
        return space > 0 ? name.substring(0, space) : name;
    }

    /** Was Freunde von einer Person sehen: Name und Avatar. Ein Foto ist privat, dann erscheinen die Initialen. */
    static ObjectNode person(User u) {
        ObjectNode avatar = AvatarService.config(u).deepCopy();
        if ("photo".equals(Json.str(avatar, "mode"))) avatar.put("mode", "initials");
        avatar.remove("photo");
        return Json.obj("name", nameOf(u), "avatar", avatar);
    }

    static List<String> validShare(JsonNode value) {
        List<String> out = new ArrayList<>();
        for (JsonNode c : Validate.array(value, "Freigaben", CATEGORIES.size(), false)) {
            String key = Validate.oneOf(c, "Bereich", CATEGORIES.keySet());
            if (!out.contains(key)) out.add(key);
        }
        return out;
    }

    static List<String> defaultShare() {
        List<String> out = new ArrayList<>();
        for (Category c : CATEGORIES.values()) if (c.defaultOn()) out.add(c.key());
        return out;
    }

    public static ArrayNode categories() {
        ArrayNode out = Json.arr();
        for (Category c : CATEGORIES.values()) out.add(Json.obj("key", c.key(), "label", c.label(), "description", c.description(), "defaultOn", c.defaultOn()));
        return out;
    }

    // ------------------------------------------------------------------ Einladen und verbinden

    private static String inviteHash(String code) {
        return Crypto.blindIndex("connect-invite:" + code);
    }

    /** Neuer Einladungslink (ein früherer wird ungültig). Der Code steht nur im Link, gespeichert ist sein HMAC. */
    public static ObjectNode createInvite(long me) {
        String code = Crypto.randomToken(9);
        String expiresAt = Dates.iso(Instant.now().plus(Duration.ofDays(INVITE_DAYS)));
        ConnectRepository.setInvite(me, inviteHash(code), expiresAt);
        return Json.obj("code", code, "expiresAt", expiresAt, "validDays", INVITE_DAYS);
    }

    public static void revokeInvite(long me) {
        ConnectRepository.deleteInvite(me);
    }

    private static User inviterOf(long me, String code) {
        if (code == null || !code.matches("[A-Za-z0-9_-]{8,32}")) throw HttpError.notFound("Diese Einladung gibt es nicht oder sie ist abgelaufen.");
        Long id = ConnectRepository.inviter(inviteHash(code));
        if (id == null) throw HttpError.notFound("Diese Einladung gibt es nicht oder sie ist abgelaufen.");
        if (id == me) throw HttpError.badRequest("Das ist deine eigene Einladung. Schick den Link an jemanden, mit dem du dich verbinden willst.");
        User u = UserRepository.findById(id);
        if (u == null) throw HttpError.notFound("Diese Einladung gibt es nicht oder sie ist abgelaufen.");
        return u;
    }

    /** Vorschau: wer lädt ein? */
    public static ObjectNode previewInvite(long me, String code) {
        User inviter = inviterOf(me, code);
        return Json.obj("inviter", person(inviter), "alreadyConnected", ConnectRepository.between(me, inviter.id()) != null,
                "categories", categories());
    }

    /** Einladung annehmen; body.share = was ich teile (sonst Standard). Der Einladende teilt den Standard, bis er es ändert. */
    public static ObjectNode acceptInvite(long me, String code, JsonNode body) {
        User inviter = inviterOf(me, code);
        List<String> share = body != null && body.has("share") ? validShare(body.get("share")) : defaultShare();
        if (ConnectRepository.between(me, inviter.id()) != null) throw HttpError.conflict("Ihr seid schon verbunden.");
        long id = Database.transaction(() -> {
            long fid = ConnectRepository.connect(me, inviter.id(), share, defaultShare());
            ConnectRepository.deleteInvite(inviter.id());
            return fid;
        });
        User self = UserRepository.findById(me);
        notify(n -> n.connected(inviter, self));
        return Json.obj("friendshipId", id, "friend", person(inviter));
    }

    public static ObjectNode setShare(long me, long friendshipId, JsonNode body) {
        if (!ConnectRepository.setShare(me, friendshipId, validShare(body.get("share")))) throw HttpError.notFound("Verbindung nicht gefunden.");
        return overview(me);
    }

    public static void disconnect(long me, long friendshipId) {
        Friendship f = ConnectRepository.friendship(me, friendshipId);
        if (f == null) throw HttpError.notFound("Verbindung nicht gefunden.");
        Database.transaction(() -> {
            ConnectRepository.cancelPendingBetween(me, f.friend());
            ConnectRepository.disconnect(me, friendshipId);
        });
    }

    // ------------------------------------------------------------------ Übersicht

    public static ObjectNode overview(long me) {
        String today = Dates.todayIso();
        Map<Long, User> users = new HashMap<>();
        ArrayNode friends = Json.arr();
        for (Friendship f : ConnectRepository.friends(me)) {
            User u = UserRepository.findById(f.friend());
            if (u == null) continue;
            users.put(u.id(), u);
            ObjectNode o = Json.obj("id", f.id(), "since", f.since(), "iShare", Json.arr(f.iShare()), "theyShare", Json.arr(f.theyShare()));
            o.setAll(person(u));
            if (f.theyShare().contains("activity")) o.set("week", weekActivity(u.id(), today));
            friends.add(o);
        }
        ArrayNode joint = Json.arr();
        for (ObjectNode j : ConnectRepository.joints(me, Dates.addDays(today, -1))) {
            if (List.of("declined", "cancelled").contains(j.get("status").asText()) && j.get("date").asText().compareTo(today) < 0) continue;
            joint.add(jointView(me, j, users));
        }
        return Json.obj("friends", friends, "joint", joint, "categories", categories(),
                "invite", Json.obj("expiresAt", ConnectRepository.activeInvite(me), "validDays", INVITE_DAYS));
    }

    /** Diese Woche: Trainings und Minuten (für die Freundesliste). */
    private static ObjectNode weekActivity(long userId, String today) {
        String monday = Dates.startOfWeek(today);
        int count = 0;
        double minutes = 0;
        for (ObjectNode w : WorkoutRepository.listWorkouts(userId, monday, today)) {
            count++;
            minutes += Json.dbl(w, "durationMin", 0);
        }
        return Json.obj("workouts", count, "minutes", Math.round(minutes));
    }

    private static ObjectNode jointView(long me, ObjectNode j, Map<Long, User> users) {
        long creator = j.get("creatorId").asLong();
        long partner = j.get("partnerId").asLong();
        long other = creator == me ? partner : creator;
        User u = users.computeIfAbsent(other, UserRepository::findById);
        ObjectNode out = Json.obj("id", j.get("id"), "date", j.get("date"), "status", j.get("status"),
                "role", creator == me ? "creator" : "partner",
                "sport", j.get("sport"), "time", j.get("time"), "durationMin", j.get("durationMin"), "intensity", j.get("intensity"),
                "title", j.get("title"), "place", j.get("place"), "note", j.get("note"),
                "with", u == null ? Json.obj("name", "Gelöschtes Konto") : person(u));
        return out;
    }

    // ------------------------------------------------------------------ Geteilte Daten eines Freundes

    private static Friendship friendOrThrow(long me, long friendshipId) {
        Friendship f = ConnectRepository.friendship(me, friendshipId);
        if (f == null) throw HttpError.notFound("Verbindung nicht gefunden.");
        return f;
    }

    /** Nur das, was der Freund mit mir teilt. */
    public static ObjectNode friendView(long me, long friendshipId) {
        Friendship f = friendOrThrow(me, friendshipId);
        User u = UserRepository.findById(f.friend());
        if (u == null) throw HttpError.notFound("Verbindung nicht gefunden.");
        String today = Dates.todayIso();
        ObjectNode data = Json.obj();
        if (f.theyShare().contains("activity")) data.set("activity", activity(u.id(), today));
        if (f.theyShare().contains("plan")) data.set("plan", upcoming(u.id(), today));
        if (f.theyShare().contains("energy")) {
            ObjectNode e = Analytics.computeEnergy(u.id(), today);
            data.set("energy", Json.obj("current", e.get("current"), "morning", e.get("morning"), "label", e.get("label")));
        }
        if (f.theyShare().contains("body")) data.set("body", body(u.id(), today));
        if (f.theyShare().contains("nutrition")) {
            ObjectNode day = NutritionService.dayOverview(u.id(), today);
            ObjectNode week = NutritionService.weekOverview(u.id(), Dates.startOfWeek(today));
            data.set("nutrition", Json.obj("battery", day.get("battery"), "loggedDays", week.get("summary").get("loggedDays")));
        }
        ObjectNode out = Json.obj("id", f.id(), "since", f.since(), "iShare", Json.arr(f.iShare()), "theyShare", Json.arr(f.theyShare()),
                "data", data, "categories", categories());
        out.setAll(person(u));
        return out;
    }

    static ObjectNode activity(long userId, String today) {
        String from = Dates.addDays(today, -27);
        List<ObjectNode> workouts = WorkoutRepository.listWorkouts(userId, from, today);
        double minutes = 0;
        double km = 0;
        long[] weeks = new long[4];
        for (ObjectNode w : workouts) {
            double m = Json.dbl(w, "durationMin", 0);
            minutes += m;
            km += Json.dbl(w, "distanceKm", 0);
            int age = Dates.diffDays(w.get("date").asText(), today);
            weeks[Math.min(3, age / 7)] += Math.round(m);
        }
        workouts.sort(Comparator.comparing((ObjectNode w) -> w.get("date").asText()).reversed());
        ArrayNode recent = Json.arr();
        for (ObjectNode w : workouts) {
            if (recent.size() >= 5) break;
            recent.add(Json.obj("date", w.get("date"), "sport", w.get("sport"), "title", w.get("title"),
                    "durationMin", w.get("durationMin"), "distanceKm", w.get("distanceKm")));
        }
        Streaks.Streak streak = Streaks.weekly(WorkoutRepository.workoutDays(userId, today), today, AvatarCatalog.TRAINING_DAYS_PER_WEEK);
        return Json.obj("workouts", workouts.size(), "minutes", Math.round(minutes), "km", Js.round1(km),
                "weeklyMinutes", Json.arrOf(weeks[3], weeks[2], weeks[1], weeks[0]), "recent", recent,
                "streakWeeks", streak.current(), "bestStreakWeeks", streak.best());
    }

    static ArrayNode upcoming(long userId, String today) {
        ArrayNode out = Json.arr();
        for (ObjectNode s : PlanRepository.sessionsInRange(userId, today, Dates.addDays(today, SUGGEST_DAYS - 1))) {
            out.add(Json.obj("date", s.get("date"), "sport", s.get("sport"), "title", s.get("title"), "durationMin", s.get("durationMin"),
                    "intensity", s.get("intensity"), "status", s.get("status"), "time", s.get("time")));
        }
        return out;
    }

    private static ObjectNode body(long userId, String today) {
        ObjectNode out = Json.obj();
        for (String type : List.of("weight", "resting_hr", "vo2max")) {
            ObjectNode m = MetricRepository.latestMetric(userId, type, today);
            if (m != null) out.set(type, Json.obj("value", m.get("value"), "date", m.get("date")));
        }
        ObjectNode age = Analytics.computeFitnessAge(userId, today);
        if (age.path("available").asBoolean(false)) out.set("fitnessAge", Json.obj("value", age.get("fitnessAge"), "actualAge", age.get("actualAge")));
        return out;
    }

    // ------------------------------------------------------------------ Terminvorschläge

    /**
     * Gute Tage für ein gemeinsames Training in den nächsten zwei Wochen. Bewertet werden:
     * beide frei (oder beide haben dieselbe Sportart geplant – dann lieber zusammen), Wetter am eigenen Ort bei Sport draußen,
     * Wochenende. Den Plan des Freundes nutzt FitTrack nur, wenn er ihn teilt; er sieht dabei nur „frei“ oder „belegt“.
     */
    public static ObjectNode suggestions(long me, long friendshipId, String sport) {
        Friendship f = friendOrThrow(me, friendshipId);
        String today = Dates.todayIso();
        String from = Dates.addDays(today, 1);
        String to = Dates.addDays(today, SUGGEST_DAYS);
        boolean theirPlan = f.theyShare().contains("plan");
        Map<String, List<ObjectNode>> mine = byDate(PlanRepository.sessionsInRange(me, from, to));
        Map<String, List<ObjectNode>> theirs = theirPlan ? byDate(PlanRepository.sessionsInRange(f.friend(), from, to)) : Map.of();
        Map<String, List<ObjectNode>> joint = new HashMap<>();
        for (ObjectNode j : ConnectRepository.joints(me, from)) {
            if (List.of("pending", "accepted").contains(j.get("status").asText())) joint.computeIfAbsent(j.get("date").asText(), k -> new ArrayList<>()).add(j);
        }
        Map<String, ObjectNode> weather = new HashMap<>();
        boolean outdoor = PlanWeatherService.OUTDOOR_SPORTS.contains(sport);
        if (outdoor && WeatherService.enabled()) {
            WeatherService.Place place = PlanWeatherService.location(UserRepository.findById(me));
            if (place != null) {
                try {
                    for (WeatherService.Day d : WeatherService.forecast(place.lat(), place.lon())) {
                        weather.put(d.date(), WeatherService.dayJson(d, WeatherService.assess(d, sport)));
                    }
                } catch (HttpError e) {
                    LOG.fine("[Connect] Wetter für Vorschläge nicht verfügbar: " + e.getMessage());
                }
            }
        }
        String sportLabel = Constants.text(Constants.SPORTS, sport);
        // Kalender (Feature 4): eigene Termine immer, die des Gegenübers nur als frei/belegt und nur, wenn er den Plan teilt
        Map<String, List<CalendarImportService.Busy>> myCal = CalendarImportService.connected(me) ? safeByDate(me, from, to) : null;
        Map<String, List<CalendarImportService.Busy>> theirCal = theirPlan && CalendarImportService.connected(f.friend()) ? safeByDate(f.friend(), from, to) : null;
        String[] myWindow = de.fittrack.repository.CalendarSourceRepository.window(me);
        String[] theirWindow = de.fittrack.repository.CalendarSourceRepository.window(f.friend());
        List<ObjectNode> days = new ArrayList<>();
        for (String d : Dates.dateRange(from, to)) {
            List<ObjectNode> my = active(mine.getOrDefault(d, List.of()));
            List<ObjectNode> their = active(theirs.getOrDefault(d, List.of()));
            if (joint.containsKey(d)) continue;
            int score = 0;
            List<String> reasons = new ArrayList<>();
            boolean mySame = my.stream().anyMatch(s -> sport.equals(Json.str(s, "sport")));
            boolean theirSame = their.stream().anyMatch(s -> sport.equals(Json.str(s, "sport")));
            if (theirPlan && mySame && theirSame) {
                score += 5;
                reasons.add("Ihr habt beide " + (sportLabel == null ? "eine Einheit" : sportLabel) + " geplant – macht sie zusammen");
            } else if (my.isEmpty() && (theirPlan ? their.isEmpty() : true)) {
                score += 3;
                reasons.add(theirPlan ? "Ihr habt beide noch nichts geplant" : "Bei dir ist noch nichts geplant");
            } else {
                score += my.isEmpty() ? 1 : 0;
                if (!my.isEmpty()) reasons.add("Bei dir steht schon „" + my.get(0).path("title").asText("eine Einheit") + "“ an");
                if (theirPlan && !their.isEmpty()) reasons.add("Dein Gegenüber hat schon etwas geplant");
            }
            int weekday = Dates.weekdayIndex(d);
            if (weekday >= 5) {
                score += 1;
                reasons.add("Wochenende");
            }
            ObjectNode w = weather.get(d);
            if (w != null) {
                String status = w.get("status").asText();
                int code = w.get("code").asInt();
                boolean wet = (code >= 51 && code <= 67) || (code >= 80 && code <= 82);
                String firstReason = w.path("reasons").path(0).asText(w.get("label").asText());
                if (status.equals("good")) {
                    score += 2;
                    reasons.add((wet ? "Nur leichter Regen" : "Gutes Wetter: " + w.get("label").asText()) + ", bis " + w.get("tMax").asText() + "°");
                } else if (status.equals("fair")) {
                    reasons.add("Draußen machbar: " + firstReason);
                } else if (status.equals("bad")) {
                    score -= 3;
                    reasons.add("Schlechtes Wetter: " + firstReason);
                }
            }
            String time = weekday >= 5 ? "10:00" : "18:30";
            if (myCal != null) {
                List<CalendarImportService.Slot> slots = CalendarImportService.freeSlots(myWindow, myCal.get(d));
                CalendarImportService.Busy event = myCal.getOrDefault(d, List.of()).stream().filter(b -> b.sport() != null).findFirst().orElse(null);
                if (event != null) reasons.add("Bei dir steht „" + event.title() + "“ im Kalender");
                if (theirCal != null) slots = intersect(slots, CalendarImportService.freeSlots(theirWindow, theirCal.get(d)));
                java.time.LocalTime start = CalendarImportService.bestStart(d, slots, 60);
                if (start == null) {
                    score -= 4;
                    reasons.add(theirCal != null ? "Laut Kalender findet ihr an dem Tag keine gemeinsame Stunde" : "Dein Kalender ist an dem Tag voll");
                } else {
                    time = de.fittrack.lib.IcsImport.hhmm(start);
                    score += theirCal != null ? 2 : 1;
                    reasons.add(theirCal != null ? "Ihr seid beide ab " + time + " Uhr frei" : "Du bist ab " + time + " Uhr frei");
                }
            }
            days.add(Json.obj("date", d, "score", score, "reasons", Json.arr(reasons), "weather", w,
                    "time", time, "mine", my.size(), "theirs", theirPlan ? their.size() : null));
        }
        days.sort(Comparator.comparingInt((ObjectNode o) -> -o.get("score").asInt()).thenComparing(o -> o.get("date").asText()));
        ArrayNode top = Json.arr();
        for (ObjectNode o : days) if (top.size() < 5) top.add(o);
        return Json.obj("sport", sport, "friendSharesPlan", theirPlan, "weather", !weather.isEmpty(), "calendar", myCal != null,
                "friendCalendar", theirCal != null, "suggestions", top);
    }

    private static Map<String, List<CalendarImportService.Busy>> safeByDate(long userId, String from, String to) {
        try {
            return CalendarImportService.byDate(userId, from, to);
        } catch (RuntimeException e) {
            LOG.fine("[Connect] Kalender nicht lesbar: " + e.getMessage());
            return null;
        }
    }

    /** Zeitfenster, in denen beide frei sind. */
    static List<CalendarImportService.Slot> intersect(List<CalendarImportService.Slot> a, List<CalendarImportService.Slot> b) {
        List<CalendarImportService.Slot> out = new ArrayList<>();
        for (CalendarImportService.Slot x : a) {
            for (CalendarImportService.Slot y : b) {
                java.time.LocalTime s = x.start().isAfter(y.start()) ? x.start() : y.start();
                java.time.LocalTime e = x.end().isBefore(y.end()) ? x.end() : y.end();
                if (e.isAfter(s)) out.add(new CalendarImportService.Slot(s, e));
            }
        }
        out.sort((p, q) -> p.start().compareTo(q.start()));
        return out;
    }

    private static Map<String, List<ObjectNode>> byDate(List<ObjectNode> sessions) {
        Map<String, List<ObjectNode>> out = new HashMap<>();
        for (ObjectNode s : sessions) out.computeIfAbsent(s.get("date").asText(), k -> new ArrayList<>()).add(s);
        return out;
    }

    private static List<ObjectNode> active(List<ObjectNode> sessions) {
        List<ObjectNode> out = new ArrayList<>();
        for (ObjectNode s : sessions) if (!"skipped".equals(Json.str(s, "status"))) out.add(s);
        return out;
    }

    // ------------------------------------------------------------------ Gemeinsame Trainings

    /** Einladung zu einem gemeinsamen Training. */
    public static ObjectNode invite(long me, JsonNode body) {
        Friendship f = friendOrThrow(me, Validate.id(body.get("friendshipId"), "Verbindung"));
        String today = Dates.todayIso();
        String date = Validate.date(body.get("date"), "Datum").get();
        if (date.compareTo(today) < 0) throw HttpError.badRequest("Das Datum liegt in der Vergangenheit.");
        if (Dates.diffDays(today, date) > MAX_DAYS_AHEAD) throw HttpError.badRequest("Höchstens " + MAX_DAYS_AHEAD + " Tage im Voraus.");
        String sport = Validate.oneOf(body.get("sport"), "Sportart", Constants.SPORTS);
        String intensity = Validate.oneOf(body.get("intensity"), "Intensität", List.of("locker", "mittel", "hart"));
        int duration = Validate.integer(body.get("durationMin"), "Dauer", 10, 300);
        String time = Validate.text(body.get("time"), "Uhrzeit", 5);
        if (!time.matches("([01]\\d|2[0-3]):[0-5]\\d")) throw HttpError.badRequest("Uhrzeit bitte als HH:MM angeben.");
        String title = Validate.textOpt(body.get("title"), "Titel", 60);
        String place = Validate.textOpt(body.get("place"), "Treffpunkt", 80);
        String note = Validate.textOpt(body.get("note"), "Nachricht", 200);
        if (title == null) title = Constants.text(Constants.SPORTS, sport);
        ObjectNode data = Json.obj("sport", sport, "intensity", intensity, "durationMin", duration, "time", time, "title", title,
                "place", place, "note", note);
        long id = ConnectRepository.addJoint(me, f.friend(), date, data);
        ObjectNode joint = ConnectRepository.joint(me, id);
        User creator = UserRepository.findById(me);
        User partner = UserRepository.findById(f.friend());
        notify(n -> n.invited(joint, creator, partner));
        return jointView(me, joint, new HashMap<>());
    }

    /** Plan „Gemeinsame Trainings“ des Nutzers (wird bei Bedarf angelegt und verlängert). */
    static long jointPlan(long userId, String date) {
        for (ObjectNode p : PlanRepository.listPlans(userId)) {
            if (!"active".equals(Json.str(p, "status")) || !p.path("joint").asBoolean(false)) continue;
            long id = p.get("id").asLong();
            if (Json.str(p, "endDate").compareTo(date) < 0 || Json.str(p, "startDate").compareTo(date) > 0) {
                PlanRepository.setRange(userId, id, min(Json.str(p, "startDate"), date), max(Json.str(p, "endDate"), Dates.addDays(date, 30)));
            }
            return id;
        }
        String today = Dates.todayIso();
        ObjectNode data = Json.obj("title", "Gemeinsame Trainings", "summary", "Trainings mit Freunden aus Connect", "weeks", Json.arr(),
                "validation", Json.arr(), "joint", true);
        return PlanRepository.createPlan(userId, "custom", "manual", min(today, date), Dates.addDays(max(today, date), 180), null, data, List.of());
    }

    private static String min(String a, String b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static String max(String a, String b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    private static long addSession(long userId, ObjectNode joint, String partnerName) {
        long planId = jointPlan(userId, joint.get("date").asText());
        StringBuilder description = new StringBuilder("Gemeinsam mit " + partnerName + " um " + joint.get("time").asText() + " Uhr.");
        if (Json.str(joint, "place") != null) description.append(" Treffpunkt: ").append(joint.get("place").asText()).append('.');
        if (Json.str(joint, "note") != null) description.append(" ").append(joint.get("note").asText());
        ObjectNode session = Json.obj("date", joint.get("date"), "sport", joint.get("sport"),
                "title", joint.get("title").asText() + " mit " + partnerName, "durationMin", joint.get("durationMin"),
                "intensity", joint.get("intensity"), "description", description.toString(), "time", joint.get("time"),
                "jointId", joint.get("id"), "partner", partnerName);
        return TrainingService.addManualSession(userId, planId, session).get("id").asLong();
    }

    /** Zusagen (accept = true) oder absagen – nur die eingeladene Person, nur solange offen. */
    public static ObjectNode respond(long me, long jointId, boolean accept) {
        ObjectNode j = ConnectRepository.joint(me, jointId);
        if (j == null) throw HttpError.notFound("Training nicht gefunden.");
        if (j.get("partnerId").asLong() != me) throw HttpError.forbidden("Nur die eingeladene Person kann zu- oder absagen.");
        if (!"pending".equals(j.get("status").asText())) throw HttpError.conflict("Darauf wurde schon geantwortet.");
        if (j.get("date").asText().compareTo(Dates.todayIso()) < 0) throw HttpError.badRequest("Der Termin ist schon vorbei.");
        User creator = UserRepository.findById(j.get("creatorId").asLong());
        User partner = UserRepository.findById(me);
        if (accept) {
            Database.transaction(() -> {
                long cs = addSession(creator.id(), j, firstName(partner));
                long ps = addSession(me, j, firstName(creator));
                ConnectRepository.setJointStatus(jointId, "accepted", cs, ps);
            });
        } else {
            ConnectRepository.setJointStatus(jointId, "declined", null, null);
        }
        ObjectNode updated = ConnectRepository.joint(me, jointId);
        notify(n -> n.answered(updated, partner, creator, accept ? "accepted" : "declined"));
        return jointView(me, updated, new HashMap<>());
    }

    /** Absagen eines vereinbarten oder Zurückziehen eines offenen Trainings; geplante Einheiten verschwinden bei beiden. */
    public static ObjectNode cancel(long me, long jointId) {
        ObjectNode j = ConnectRepository.joint(me, jointId);
        if (j == null) throw HttpError.notFound("Training nicht gefunden.");
        String status = j.get("status").asText();
        if (!List.of("pending", "accepted").contains(status)) throw HttpError.conflict("Dieses Training ist schon abgesagt.");
        if ("pending".equals(status) && j.get("creatorId").asLong() != me) throw HttpError.badRequest("Eine Einladung lehnst du mit „Absagen“ ab.");
        Database.transaction(() -> {
            removeSession(j.get("creatorId").asLong(), j.get("creatorSessionId"));
            removeSession(j.get("partnerId").asLong(), j.get("partnerSessionId"));
            ConnectRepository.setJointStatus(jointId, "cancelled", null, null);
        });
        long other = j.get("creatorId").asLong() == me ? j.get("partnerId").asLong() : j.get("creatorId").asLong();
        User from = UserRepository.findById(me);
        User to = UserRepository.findById(other);
        ObjectNode updated = ConnectRepository.joint(me, jointId);
        notify(n -> n.answered(updated, from, to, "cancelled"));
        return jointView(me, updated, new HashMap<>());
    }

    /** Nur noch geplante Einheiten entfernen; erledigte bleiben im Trainingsbuch. */
    private static void removeSession(long userId, JsonNode sessionId) {
        if (sessionId == null || sessionId.isNull()) return;
        ObjectNode s = PlanRepository.getSession(userId, sessionId.asLong());
        if (s != null && "planned".equals(Json.str(s, "status"))) PlanRepository.deleteSession(userId, sessionId.asLong());
    }

    /** „Samstag, 21. November um 10:00“ */
    public static String when(JsonNode joint) {
        return LocalDate.parse(joint.get("date").asText()).format(DAY) + " um " + joint.get("time").asText();
    }

    /** Kurzfassung fürs Dashboard: offene Einladungen an mich und das nächste vereinbarte Training. */
    public static ObjectNode compact(long me, String date) {
        int incoming = 0;
        ObjectNode next = null;
        Map<Long, User> users = new HashMap<>();
        for (ObjectNode j : ConnectRepository.joints(me, date)) {
            String st = j.get("status").asText();
            if (st.equals("pending") && j.get("partnerId").asLong() == me) incoming++;
            if (st.equals("accepted") && next == null) next = jointView(me, j, users);
        }
        return Json.obj("friends", ConnectRepository.friends(me).size(), "incoming", incoming, "next", next);
    }

    /** Für den Datenexport. */
    public static ObjectNode exportData(long me) {
        ArrayNode friends = Json.arr();
        for (Friendship f : ConnectRepository.friends(me)) {
            User u = UserRepository.findById(f.friend());
            friends.add(Json.obj("name", u == null ? null : nameOf(u), "since", f.since(), "iShare", Json.arr(f.iShare()), "theyShare", Json.arr(f.theyShare())));
        }
        ArrayNode joint = Json.arr();
        for (ObjectNode j : ConnectRepository.joints(me, "0000-01-01")) joint.add(jointView(me, j, new HashMap<>()));
        return Json.obj("friends", friends, "jointTrainings", joint);
    }
}
