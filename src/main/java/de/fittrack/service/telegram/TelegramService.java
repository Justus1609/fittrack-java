package de.fittrack.service.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.TelegramRepository;
import de.fittrack.repository.TelegramRepository.Settings;
import de.fittrack.service.telegram.TelegramClient.TelegramException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Essensplan per Telegram: Jeder Nutzer verbindet sein Telegram mit dem Bot des Servers, legt fest, wann er isst,
 * und bekommt zu diesen Zeiten die passende Mahlzeit aus seinem Essensplan.
 *
 * Verbinden: FitTrack erzeugt einen Link https://t.me/&lt;Bot&gt;?start=&lt;Code&gt;. Öffnet der Nutzer ihn in Telegram
 * und tippt auf „Start“, schickt Telegram „/start &lt;Code&gt;“ an den Bot. Über den Code erkennt FitTrack das Konto
 * und merkt sich den Chat. Der Code gilt 15 Minuten und nur einmal; in der Datenbank liegt nur sein HMAC.
 *
 * Fragen: Jede andere Nachricht eines verbundenen Nutzers beantwortet der KI-Coach (TelegramCoach).
 * Essen: Fotos und Texte, die Essen beschreiben, landen im Ernährungstagebuch (TelegramFood).
 * Check-in: /checkin oder die Erinnerung am Abend starten den Fragebogen der Insights mit Knöpfen (TelegramCheckin).
 * Neue Nachrichten holt ein eigener Thread per Long-Polling ab: Telegram hält die Anfrage offen, bis etwas kommt,
 * sodass Fragen sofort ankommen.
 *
 * Senden: Ein Hintergrund-Thread prüft regelmäßig (Standard: alle 30 Sekunden), ob eine Essenszeit erreicht ist.
 * Jede Mahlzeit geht pro Tag höchstens einmal hinaus (telegram_deliveries). War FitTrack zur Essenszeit aus,
 * wird die Nachricht bis zu 30 Minuten später nachgeholt, danach nicht mehr.
 *
 * Uhrzeiten gelten in der Zeitzone des Servers.
 */
public final class TelegramService {

    private static final Logger LOG = Logger.getLogger(TelegramService.class.getName());
    private static final Pattern TIME = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    /** So lange nach der Essenszeit wird eine verpasste Nachricht noch nachgeholt. */
    static final int GRACE_MINUTES = 30;
    private static final int LINK_MINUTES = 15;
    private static final String NOTICE = "notice";
    private static final String CHECKIN = "checkin";

    /** Name des Bots (für den Link); einmal bei Telegram erfragt und dann gemerkt. */
    private static volatile String botName;
    /** Nächste update_id für getUpdates (alles davor ist erledigt). */
    private static long updateOffset;
    private static String lastPurge;
    /** Läuft der Long-Polling-Thread? Dann holt nur er Nachrichten ab (Telegram erlaubt nur einen Abholer gleichzeitig). */
    private static volatile Thread poller;
    static final int POLL_SECONDS = 25;

    private TelegramService() {
    }

    private static boolean available() {
        return AppConfig.get().telegram.configured;
    }

    private static void requireBot() {
        if (!available()) throw new HttpError(503, "Auf dem Server ist kein Telegram-Bot eingerichtet.");
    }

    /** Wandelt Fehler von Telegram in eine verständliche Antwort für den Browser um. */
    private static HttpError toHttpError(TelegramException e) {
        if (e.code() == 401 || e.code() == 404) return new HttpError(502, "Der Bot-Token auf dem Server ist ungültig. Bitte den Admin, ihn zu prüfen.");
        if (e.code() == 0) return new HttpError(502, e.getMessage());
        if (e.chatGone()) return new HttpError(409, "Telegram stellt nicht zu: Hast du den Bot blockiert? Verbinde Telegram bitte neu.");
        return new HttpError(502, "Telegram hat die Anfrage abgelehnt (" + e.code() + ").");
    }

    private static String botName() {
        String name = botName;
        if (name == null) {
            name = Json.str(TelegramClient.getMe(), "username");
            botName = name;
        }
        return name;
    }

    /** Nur für Tests: vergisst Bot-Namen und Lesezeichen, als wäre die Anwendung neu gestartet. */
    public static synchronized void resetForTests() {
        botName = null;
        updateOffset = 0;
        lastPurge = null;
    }

    // ------------------------------------------------------------------ Nachrichten abholen (Long-Polling)

    /**
     * Sperre nur für Start und Stopp des Abhol-Threads. Bewusst nicht die Klassen-Sperre: processUpdates hält diese
     * während einer Anfrage an Telegram. Hing eine Anfrage (z. B. nach Ruhezustand oder WLAN-Wechsel), blieb sonst das
     * Herunterfahren von Tomcat in stopPolling stehen und der Port blieb belegt.
     */
    private static final Object POLLER_LOCK = new Object();

    /** Startet den Thread, der neue Nachrichten an den Bot abholt (einmal beim Start der Anwendung). */
    public static void startPolling() {
        synchronized (POLLER_LOCK) {
            if (poller != null || !available()) return;
            Thread t = new Thread(TelegramService::pollLoop, "fittrack-telegram-empfang");
            t.setDaemon(true);
            poller = t;
            t.start();
        }
    }

    /** Beendet das Abholen (beim Herunterfahren) sofort: Die Unterbrechung bricht auch eine laufende Anfrage ab. */
    public static void stopPolling() {
        Thread t;
        synchronized (POLLER_LOCK) {
            t = poller;
            poller = null;
        }
        if (t != null) t.interrupt();
    }

    /** Nur für Tests: läuft der Abhol-Thread noch? */
    static Thread pollerThread() {
        return poller;
    }

    private static void pollLoop() {
        Thread self = Thread.currentThread();
        while (poller == self && !self.isInterrupted()) {
            long pause = 0;
            long started = System.nanoTime();
            try {
                // Antwortet Telegram ohne Nachricht sofort (statt zu warten), nicht im Kreis fragen
                if (processUpdates(POLL_SECONDS) == 0 && System.nanoTime() - started < 1_000_000_000L) pause = 1_000;
            } catch (TelegramException e) {
                // Netz weg: kurz warten; Token ungültig: selten nachfragen; anderer Abholer aktiv (409): etwas warten
                pause = e.code() == 401 || e.code() == 404 ? 60_000 : e.code() == 409 ? 10_000 : 5_000;
                LOG.fine("[Telegram] Abholen fehlgeschlagen (" + e.code() + ").");
            } catch (RuntimeException e) {
                pause = 5_000;
                LOG.log(Level.WARNING, "[Telegram] Fehler beim Abholen der Nachrichten", e);
            }
            if (pause > 0) {
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    // ------------------------------------------------------------------ Einstellungen

    /** Alles für die Karte „Telegram“ im Profil. */
    public static ObjectNode status(long userId) {
        Settings s = TelegramRepository.find(userId);
        ObjectNode out = Json.obj("available", available());
        String name = null;
        String botError = null;
        if (available()) {
            try {
                name = botName();
            } catch (TelegramException e) {
                botError = toHttpError(e).getMessage();
            }
        }
        out.put("botName", name);
        out.put("botError", botError);
        out.put("connected", s.connected());
        out.put("chatName", s.chatName());
        out.put("connectedAt", s.connectedAt());
        out.put("enabled", s.enabled() && s.connected());
        out.set("times", normalizeTimes(s.times()));
        out.put("linkPending", s.linkExpiresAt() != null && s.linkExpiresAt().compareTo(Dates.nowIso()) > 0);
        out.put("lastError", s.lastError());
        out.put("timezone", ZoneId.systemDefault().getId());
        out.put("serverTime", LocalTime.now().format(HH_MM));
        out.put("graceMinutes", GRACE_MINUTES);
        out.set("checkin", Json.obj("enabled", s.checkinEnabled() && s.connected(), "time", s.checkinTime(),
                "questions", de.fittrack.repository.CheckinRepository.questions(userId).stream().filter(q -> q.get("active").asBoolean()).count()));
        return out;
    }

    private static ObjectNode normalizeTimes(JsonNode stored) {
        ObjectNode times = Json.obj();
        for (String meal : TelegramMessages.MEALS) {
            String value = Json.str(stored, meal);
            times.put(meal, value != null && TIME.matcher(value).matches() ? value : null);
        }
        return times;
    }

    /**
     * Speichert Ein/Aus und die Uhrzeiten. Es müssen nur die Felder mitkommen, die sich ändern.
     * Eine Uhrzeit ist "HH:MM" oder null (zu dieser Mahlzeit keine Nachricht).
     */
    public static ObjectNode save(long userId, ObjectNode body) {
        Settings s = TelegramRepository.find(userId);
        ObjectNode times = normalizeTimes(s.times());
        if (body.has("times")) {
            ObjectNode wanted = Validate.object(body.get("times"), "Uhrzeiten");
            for (String meal : TelegramMessages.MEALS) {
                if (!wanted.has(meal)) continue;
                JsonNode value = wanted.get(meal);
                if (Validate.isEmpty(value)) {
                    times.putNull(meal);
                } else if (value.isTextual() && TIME.matcher(value.textValue()).matches()) {
                    times.put(meal, value.textValue());
                } else {
                    throw HttpError.badRequest("Uhrzeit für " + TelegramMessages.label(meal) + " ist ungültig (Form: 07:30).");
                }
            }
        }
        // Check-in-Erinnerung: erst prüfen, gespeichert wird alles zusammen am Ende
        boolean checkinOn = s.checkinEnabled();
        String checkinTime = s.checkinTime();
        if (body.has("checkin")) {
            ObjectNode c = Validate.object(body.get("checkin"), "Check-in-Erinnerung");
            Boolean cOn = Validate.bool(c.get("enabled"), "Erinnerung", true);
            if (cOn != null) checkinOn = cOn;
            if (c.has("time")) {
                JsonNode t = c.get("time");
                if (t == null || !t.isTextual() || !TIME.matcher(t.textValue()).matches()) throw HttpError.badRequest("Uhrzeit der Erinnerung ist ungültig (Form: 21:30).");
                checkinTime = t.textValue();
            }
            if (checkinOn && !s.connected()) throw HttpError.badRequest("Verbinde zuerst dein Telegram.");
        }
        Boolean enabled = Validate.bool(body.get("enabled"), "Eingeschaltet", true);
        boolean on = enabled == null ? s.enabled() : enabled;
        if (on && !s.connected()) throw HttpError.badRequest("Verbinde zuerst dein Telegram.");
        if (on) {
            boolean any = false;
            for (String meal : TelegramMessages.MEALS) any = any || !times.get(meal).isNull();
            if (!any) throw HttpError.badRequest("Lege mindestens eine Essenszeit fest.");
        }
        boolean finalCheckinOn = checkinOn;
        String finalCheckinTime = checkinTime;
        de.fittrack.db.Database.transaction(() -> {
            TelegramRepository.save(userId, on, times);
            TelegramRepository.saveCheckin(userId, finalCheckinOn, finalCheckinTime);
        });
        if (on || checkinOn) TelegramRepository.setLastError(userId, null);
        return status(userId);
    }

    // ------------------------------------------------------------------ Verbinden und Trennen

    /** Erzeugt einen neuen Verbindungslink (ein früherer wird ungültig). */
    public static ObjectNode startLink(long userId) {
        requireBot();
        String name;
        try {
            name = botName();
        } catch (TelegramException e) {
            throw toHttpError(e);
        }
        // 16 Zeichen aus A–Z, a–z, 0–9, _ und - (nur diese erlaubt Telegram im Link)
        String code = Crypto.randomToken(12);
        String expiresAt = Dates.iso(Instant.now().plus(Duration.ofMinutes(LINK_MINUTES)));
        TelegramRepository.setLinkCode(userId, linkHash(code), expiresAt);
        return Json.obj("url", "https://t.me/" + name + "?start=" + code, "botName", name, "expiresAt", expiresAt, "validMinutes", LINK_MINUTES);
    }

    private static String linkHash(String code) {
        return Crypto.blindIndex("telegram-link:" + code);
    }

    private static String chatHash(long chatId) {
        return Crypto.blindIndex("telegram-chat:" + chatId);
    }

    /**
     * Hat der Nutzer in Telegram schon auf „Start“ getippt? Läuft der Abhol-Thread, hat er die Nachricht längst
     * verarbeitet; sonst (z. B. in Tests) holt diese Anfrage die Nachrichten selbst ab.
     */
    public static ObjectNode checkLink(long userId) {
        requireBot();
        if (poller == null) {
            try {
                processUpdates();
            } catch (TelegramException e) {
                throw toHttpError(e);
            }
        }
        return status(userId);
    }

    public static ObjectNode disconnect(long userId) {
        TelegramRepository.disconnect(userId);
        TelegramCoach.reset(userId);
        return status(userId);
    }

    /** Holt Nachrichten ab, ohne zu warten. */
    public static void processUpdates() {
        processUpdates(0);
    }

    /**
     * Verarbeitet eingegangene Nachrichten: „/start &lt;Code&gt;“ verbindet ein Konto, „/stop“ pausiert die
     * Essensplan-Nachrichten, „/neu“ und „/hilfe“ steuern den Coach, jeder andere Text ist eine Frage an den Coach.
     * Nur private Chats zählen. Immer nur ein Thread gleichzeitig.
     *
     * @param waitSeconds so lange wartet Telegram auf neue Nachrichten (0 = sofort antworten)
     * @return Anzahl der abgeholten Nachrichten
     */
    public static synchronized int processUpdates(int waitSeconds) {
        List<JsonNode> updates = TelegramClient.getUpdates(updateOffset, waitSeconds);
        for (JsonNode update : updates) {
            updateOffset = Math.max(updateOffset, update.path("update_id").asLong() + 1);
            if (update.has("callback_query")) {
                handleCallback(update.get("callback_query"));
                continue;
            }
            JsonNode message = update.get("message");
            if (message == null || !"private".equals(message.path("chat").path("type").asText())) continue;
            String text = Json.str(message, "text");
            long chatId = message.get("chat").get("id").asLong();
            if (text == null && message.has("photo")) {
                try {
                    handlePhoto(chatId, message);
                } catch (TelegramException e) {
                    LOG.warning("[Telegram] Antwort auf ein Foto ließ sich nicht senden (" + e.code() + ").");
                }
                continue;
            }
            if (text == null) continue;
            try {
                handleCommand(chatId, text.trim(), Json.str(message.get("from"), "first_name"));
            } catch (TelegramException e) {
                LOG.warning("[Telegram] Antwort auf eine Nachricht ließ sich nicht senden (" + e.code() + ").");
            }
        }
        return updates.size();
    }

    /** Foto eines verbundenen Nutzers: Essen erkennen und eintragen. */
    private static void handlePhoto(long chatId, JsonNode message) {
        List<Long> users = TelegramRepository.usersForChat(chatHash(chatId));
        if (users.isEmpty()) {
            TelegramClient.sendMessage(chatId, TelegramMessages.notConnected());
            return;
        }
        TelegramFood.handlePhoto(users.get(users.size() - 1), chatId, message.get("photo"), Json.str(message, "caption"));
    }

    /** Knopf unter einer Nachricht des Bots (Check-in). Gehört der Chat zu keinem Konto, passiert nichts. */
    private static void handleCallback(JsonNode callback) {
        String id = Json.str(callback, "id");
        JsonNode message = callback.get("message");
        String data = Json.str(callback, "data");
        if (id == null) return;
        try {
            if (message == null || data == null || !"private".equals(message.path("chat").path("type").asText())
                    || !(data.startsWith(TelegramCheckin.PREFIX) || data.startsWith(TelegramFood.PREFIX) || data.startsWith(TelegramConnect.PREFIX))) {
                TelegramClient.answerCallback(id, null, false);
                return;
            }
            long chatId = message.get("chat").get("id").asLong();
            List<Long> users = TelegramRepository.usersForChat(chatHash(chatId));
            if (users.isEmpty()) {
                TelegramClient.answerCallback(id, "Dieser Chat ist nicht mehr mit FitTrack verbunden.", true);
                return;
            }
            String toast;
            try {
                long uid = users.get(users.size() - 1);
                long messageId = message.path("message_id").asLong();
                toast = data.startsWith(TelegramFood.PREFIX) ? TelegramFood.handleCallback(uid, chatId, messageId, data)
                        : data.startsWith(TelegramConnect.PREFIX) ? TelegramConnect.handleCallback(uid, chatId, messageId, data)
                        : TelegramCheckin.handle(uid, chatId, messageId, data);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "[Telegram] Check-in-Knopf ließ sich nicht verarbeiten", e);
                toast = "Das hat nicht geklappt. Versuch es bitte noch einmal.";
            }
            TelegramClient.answerCallback(id, toast, false);
        } catch (TelegramException e) {
            LOG.warning("[Telegram] Antwort auf einen Knopf ließ sich nicht senden (" + e.code() + ").");
        }
    }

    private static void handleCommand(long chatId, String text, String firstName) {
        List<Long> users = TelegramRepository.usersForChat(chatHash(chatId));
        if (text.startsWith("/start ")) {
            Long userId = TelegramRepository.userForLinkCode(linkHash(text.substring(7).trim()));
            if (userId == null) {
                TelegramClient.sendMessage(chatId, users.isEmpty() ? TelegramMessages.unknownCode() : TelegramMessages.help());
                return;
            }
            TelegramRepository.connect(userId, chatId, firstName, chatHash(chatId));
            TelegramClient.sendMessage(chatId, TelegramMessages.connected(firstName));
            return;
        }
        if (users.isEmpty()) {
            // Fremder Chat (oder Verbindung getrennt): nur erklären, wie man verbindet
            TelegramClient.sendMessage(chatId, text.equals("/start") ? TelegramMessages.unknownCode() : TelegramMessages.notConnected());
            return;
        }
        // Ist der Chat mit mehreren FitTrack-Konten verbunden, gilt das zuletzt verbundene
        long userId = users.get(users.size() - 1);
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        if (lower.equals("/essen") || lower.startsWith("/essen ") || lower.startsWith("/essen@")) {
            String rest = text.indexOf(' ') < 0 ? "" : text.substring(text.indexOf(' ') + 1).trim();
            if (rest.isEmpty()) TelegramClient.sendMessage(chatId, TelegramMessages.foodHelp());
            else TelegramFood.handleText(userId, chatId, rest, true);
            return;
        }
        switch (lower) {
            case "/checkin", "/check" -> TelegramCheckin.start(userId, chatId, LocalDateTime.now());
            case "/stop" -> {
                for (long id : users) TelegramRepository.stopAll(id);
                TelegramClient.sendMessage(chatId, TelegramMessages.stopped());
            }
            case "/neu", "/new" -> {
                TelegramCoach.reset(userId);
                TelegramClient.sendMessage(chatId, TelegramMessages.newConversation());
            }
            case "/start", "/hilfe", "/help" -> TelegramClient.sendMessage(chatId, TelegramMessages.help());
            default -> {
                if (text.startsWith("/")) TelegramClient.sendMessage(chatId, TelegramMessages.help());
                else TelegramFood.handleText(userId, chatId, text, false);
            }
        }
    }

    // ------------------------------------------------------------------ Senden

    /** Die Mahlzeiten einer Art an einem Tag des Essensplans. */
    private static List<JsonNode> mealsOf(JsonNode day, String meal) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode m : Json.arrOrEmpty(day, "meals")) if (meal.equals(Json.str(m, "meal"))) out.add(m);
        return out;
    }

    /** Der Tag aus dem aktuellen Essensplan des Nutzers oder null, wenn kein Plan diesen Tag enthält. */
    private static JsonNode planDay(long userId, String date) {
        ObjectNode plan = NutritionRepository.mealPlanFor(userId, date);
        for (JsonNode day : Json.arrOrEmpty(plan, "days")) if (date.equals(Json.str(day, "date"))) return day;
        return null;
    }

    /**
     * Verschickt alle Nachrichten, deren Essenszeit erreicht ist (und höchstens GRACE_MINUTES zurückliegt).
     *
     * @return Anzahl der verschickten Nachrichten
     */
    public static int sendDue(LocalDateTime now) {
        if (!available()) return 0;
        String today = now.toLocalDate().toString();
        if (!today.equals(lastPurge)) {
            TelegramRepository.purgeDeliveriesBefore(Dates.addDays(today, -14));
            lastPurge = today;
        }
        int sent = sendCheckinReminders(now);
        for (Settings s : TelegramRepository.listActive()) {
            JsonNode day = null;
            boolean dayLoaded = false;
            for (String meal : TelegramMessages.MEALS) {
                String time = Json.str(s.times(), meal);
                if (time == null || !TIME.matcher(time).matches()) continue;
                long minutesLate = Duration.between(LocalTime.parse(time), now.toLocalTime()).toMinutes();
                if (minutesLate < 0 || minutesLate > GRACE_MINUTES) continue;
                if (!dayLoaded) {
                    day = planDay(s.userId(), today);
                    dayLoaded = true;
                }
                if (day == null) {
                    // Kein Plan für heute: einmal Bescheid geben, dann eine Woche Ruhe
                    if (!TelegramRepository.deliveredSince(s.userId(), NOTICE, Dates.addDays(today, -6))
                            && deliver(s, today, NOTICE, TelegramMessages.noPlan(false))) sent++;
                    break;
                }
                List<JsonNode> entries = mealsOf(day, meal);
                if (!entries.isEmpty() && deliver(s, today, meal, TelegramMessages.meal(today, meal, entries, day, false))) sent++;
            }
        }
        return sent;
    }

    /**
     * Erinnert zur eingestellten Uhrzeit an den Check-in – mit der ersten offenen Frage, sodass ein Tipp genügt.
     * Ist schon alles beantwortet (z. B. in der App), kommt keine Nachricht.
     */
    static int sendCheckinReminders(LocalDateTime now) {
        int sent = 0;
        String date = TelegramCheckin.checkinDate(now);
        for (Settings s : TelegramRepository.listCheckinReminders()) {
            String time = s.checkinTime();
            if (time == null || !TIME.matcher(time).matches()) continue;
            long minutesLate = Duration.between(LocalTime.parse(time), now.toLocalTime()).toMinutes();
            if (minutesLate < 0 || minutesLate > GRACE_MINUTES) continue;
            if (TelegramRepository.deliveredSince(s.userId(), CHECKIN, date)) continue;
            TelegramCheckin.View view = TelegramCheckin.reminder(s.userId(), date);
            if (view == null || !TelegramRepository.claim(s.userId(), date, CHECKIN)) continue;
            try {
                TelegramClient.sendMessage(s.chatId(), view.html(), view.markup());
                sent++;
            } catch (TelegramException e) {
                TelegramRepository.release(s.userId(), date, CHECKIN);
                if (e.chatGone()) {
                    TelegramRepository.stopAll(s.userId());
                    TelegramRepository.setLastError(s.userId(), "Telegram hat die Zustellung abgelehnt (Bot blockiert oder Chat gelöscht). Die Nachrichten wurden ausgeschaltet.");
                }
                LOG.warning("[Telegram] Check-in-Erinnerung an Nutzer " + s.userId() + " nicht zugestellt (" + e.code() + ").");
            }
        }
        return sent;
    }

    /** Reserviert, sendet und gibt die Reservierung bei einem Fehler wieder frei. */
    private static boolean deliver(Settings s, String date, String meal, String html) {
        if (!TelegramRepository.claim(s.userId(), date, meal)) return false;
        try {
            TelegramClient.sendMessage(s.chatId(), html);
            return true;
        } catch (TelegramException e) {
            TelegramRepository.release(s.userId(), date, meal);
            if (e.chatGone()) {
                // Bot blockiert oder Chat gelöscht: nicht jede halbe Minute erneut versuchen
                TelegramRepository.setEnabled(s.userId(), false);
                TelegramRepository.setLastError(s.userId(), "Telegram hat die Zustellung abgelehnt (Bot blockiert oder Chat gelöscht). Die Nachrichten wurden ausgeschaltet.");
            }
            LOG.warning("[Telegram] Nachricht an Nutzer " + s.userId() + " nicht zugestellt (" + e.code() + ").");
            return false;
        } catch (RuntimeException e) {
            TelegramRepository.release(s.userId(), date, meal);
            throw e;
        }
    }

    /**
     * Schickt sofort eine Testnachricht: die nächste Mahlzeit von heute (oder die erste des Tages),
     * ohne Essensplan den Hinweis darauf.
     */
    public static ObjectNode sendTest(long userId) {
        requireBot();
        Settings s = TelegramRepository.find(userId);
        if (!s.connected()) throw HttpError.badRequest("Verbinde zuerst dein Telegram.");
        String today = Dates.todayIso();
        JsonNode day = planDay(userId, today);
        String html = TelegramMessages.noPlan(true);
        String sentMeal = null;
        if (day != null) {
            // Nächste Mahlzeit nach der Uhr; ist der Tag vorbei oder nichts eingestellt, die erste des Plans
            String now = LocalTime.now().format(HH_MM);
            for (String meal : TelegramMessages.MEALS) {
                String time = Json.str(s.times(), meal);
                if (sentMeal == null && time != null && time.compareTo(now) >= 0 && !mealsOf(day, meal).isEmpty()) sentMeal = meal;
            }
            if (sentMeal == null) {
                for (JsonNode m : Json.arrOrEmpty(day, "meals")) if (sentMeal == null) sentMeal = Json.str(m, "meal");
            }
            if (sentMeal != null) html = TelegramMessages.meal(today, sentMeal, mealsOf(day, sentMeal), day, true);
        }
        try {
            TelegramClient.sendMessage(s.chatId(), html);
        } catch (TelegramException e) {
            throw toHttpError(e);
        }
        return Json.obj("sent", true, "meal", sentMeal, "hasPlan", day != null);
    }

    /** Ein Durchlauf des Zeitplans: fällige Mahlzeiten verschicken (Nachrichten holt der Abhol-Thread). */
    public static void tick() {
        if (!available()) return;
        try {
            sendDue(LocalDateTime.now());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "[Telegram] Fehler beim Verschicken", e);
        }
    }

    /** Für den Datenexport (DSGVO Art. 15/20). */
    public static ObjectNode exportData(long userId) {
        Settings s = TelegramRepository.find(userId);
        return Json.obj("enabled", s.enabled(), "times", normalizeTimes(s.times()), "connected", s.connected(),
                "chatName", s.chatName(), "connectedAt", s.connectedAt(),
                "checkinReminder", Json.obj("enabled", s.checkinEnabled(), "time", s.checkinTime()));
    }
}
