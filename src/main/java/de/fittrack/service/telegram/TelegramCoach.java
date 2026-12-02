package de.fittrack.service.telegram;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.AiAccess;
import de.fittrack.service.ai.ChatService;
import de.fittrack.service.ai.ChatService.ChatMessage;
import de.fittrack.service.ai.ClaudeProvider;
import de.fittrack.service.ai.DemoChat;
import de.fittrack.service.ai.StreamSignal;
import de.fittrack.service.telegram.TelegramClient.TelegramException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * KI-Coach über Telegram: Fragen, die ein verbundener Nutzer dem Bot schreibt, beantwortet derselbe Coach wie in
 * der App – mit denselben Werkzeugen (eigene Trainings-, Körper- und Ernährungsdaten), derselben Freigabe durch
 * einen Admin und demselben Tokenbudget. Ohne API-Key antwortet der Demo-Coach.
 *
 * Unterschiede zur App: keine Vorschlagskarten (in Telegram gibt es nichts zu bestätigen), kürzere Antworten.
 * Damit Folgefragen funktionieren, merkt sich FitTrack die letzten Nachrichten 30 Minuten lang – nur im
 * Arbeitsspeicher, nicht in der Datenbank. /neu beginnt ein neues Gespräch.
 *
 * Antworten entstehen in eigenen Threads, damit das Abholen neuer Nachrichten nicht auf Claude warten muss.
 */
public final class TelegramCoach {

    private static final Logger LOG = Logger.getLogger(TelegramCoach.class.getName());
    private static final int MAX_QUESTION_CHARS = 2000;
    private static final int HISTORY_MESSAGES = 8;
    private static final Duration HISTORY_TTL = Duration.ofMinutes(30);
    /** Höchstens so viele Fragen pro Nutzer im Zeitfenster (wie der Coach in der App: 30 in 10 Minuten). */
    static final int RATE_LIMIT = 20;
    private static final Duration RATE_WINDOW = Duration.ofMinutes(10);

    private record Conversation(List<ChatMessage> messages, Instant lastAt) {
    }

    private static final Map<Long, Conversation> CONVERSATIONS = new ConcurrentHashMap<>();
    private static final Map<Long, Deque<Instant>> RECENT = new ConcurrentHashMap<>();
    private static final AtomicInteger PENDING = new AtomicInteger();
    private static volatile ExecutorService workers;
    private static volatile ScheduledExecutorService typing;

    private TelegramCoach() {
    }

    private static synchronized ExecutorService workers() {
        if (workers == null) {
            AtomicInteger n = new AtomicInteger();
            workers = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "fittrack-telegram-coach-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
            typing = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "fittrack-telegram-typing");
                t.setDaemon(true);
                return t;
            });
        }
        return workers;
    }

    /** Beim Herunterfahren: laufende Antworten abbrechen, Threads beenden. */
    public static synchronized void shutdown() {
        if (workers != null) workers.shutdownNow();
        if (typing != null) typing.shutdownNow();
        workers = null;
        typing = null;
        CONVERSATIONS.clear();
        RECENT.clear();
        PENDING.set(0);
    }

    /** Vergisst das bisherige Gespräch (Befehl /neu oder Trennen der Verbindung). */
    public static void reset(long userId) {
        CONVERSATIONS.remove(userId);
    }

    /** Nur für Tests: wartet, bis alle angenommenen Fragen beantwortet sind. */
    public static boolean awaitIdle(Duration timeout) throws InterruptedException {
        long end = System.nanoTime() + timeout.toNanos();
        while (PENDING.get() > 0) {
            if (System.nanoTime() > end) return false;
            Thread.sleep(20);
        }
        return true;
    }

    /** Darf der Nutzer jetzt noch eine Frage stellen? Zählt die Frage mit. */
    private static boolean allow(long userId) {
        Instant now = Instant.now();
        Deque<Instant> recent = RECENT.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (recent) {
            while (!recent.isEmpty() && recent.peekFirst().isBefore(now.minus(RATE_WINDOW))) recent.pollFirst();
            if (recent.size() >= RATE_LIMIT) return false;
            recent.addLast(now);
            return true;
        }
    }

    /** Nimmt eine Frage an; die Antwort kommt, sobald der Coach fertig ist. */
    public static void ask(long userId, long chatId, String question) {
        ask(userId, chatId, question, true);
    }

    /** @param countRequest false, wenn die Nachricht schon gezählt wurde (z. B. vorher als mögliches Essen geprüft) */
    static void ask(long userId, long chatId, String question, boolean countRequest) {
        if (countRequest && !allow(userId)) {
            send(chatId, "⏳ Das waren viele Fragen in kurzer Zeit. Bitte warte ein paar Minuten.");
            return;
        }
        String q = question.length() > MAX_QUESTION_CHARS ? question.substring(0, MAX_QUESTION_CHARS) : question;
        PENDING.incrementAndGet();
        try {
            workers().execute(() -> {
                try {
                    answer(userId, chatId, q);
                } finally {
                    PENDING.decrementAndGet();
                }
            });
        } catch (RuntimeException e) {
            PENDING.decrementAndGet();
            throw e;
        }
    }

    /**
     * Führt Arbeit für eine Nachricht im Hintergrund aus (z. B. Essen per Telegram), mit derselben Begrenzung wie Fragen.
     *
     * @return false, wenn der Nutzer gerade zu viele Nachrichten geschickt hat (dann kam schon ein Hinweis)
     */
    static boolean submit(long userId, long chatId, Runnable work) {
        if (!allow(userId)) {
            send(chatId, "⏳ Das waren viele Nachrichten in kurzer Zeit. Bitte warte ein paar Minuten.");
            return false;
        }
        PENDING.incrementAndGet();
        try {
            workers().execute(() -> {
                try {
                    work.run();
                } catch (RuntimeException e) {
                    LOG.log(java.util.logging.Level.WARNING, "[Telegram] Verarbeitung fehlgeschlagen", e);
                    send(chatId, "⚠️ Das hat nicht geklappt. Versuch es bitte noch einmal.");
                } finally {
                    PENDING.decrementAndGet();
                }
            });
        } catch (RuntimeException e) {
            PENDING.decrementAndGet();
            throw e;
        }
        return true;
    }

    /** Zeigt eine Weile „schreibt …“ (für längere Arbeit außerhalb des Coaches). */
    static ScheduledFuture<?> typing(long chatId) {
        return keepTyping(chatId);
    }

    private static void send(long chatId, String html) {
        try {
            TelegramClient.sendMessage(chatId, html);
        } catch (TelegramException e) {
            LOG.warning("[Telegram] Antwort des Coaches nicht zugestellt (" + e.code() + ").");
        }
    }

    /** Hält „schreibt …“ sichtbar, solange der Coach arbeitet (Telegram blendet es nach etwa 5 Sekunden aus). */
    private static ScheduledFuture<?> keepTyping(long chatId) {
        workers();
        return typing.scheduleAtFixedRate(() -> {
            try {
                TelegramClient.sendTyping(chatId);
            } catch (RuntimeException ignored) {
                // nur Anzeige
            }
        }, 0, 4500, TimeUnit.MILLISECONDS);
    }

    private static List<ChatMessage> history(long userId, String question) {
        Conversation c = CONVERSATIONS.get(userId);
        List<ChatMessage> messages = new ArrayList<>();
        if (c != null && c.lastAt().isAfter(Instant.now().minus(HISTORY_TTL))) messages.addAll(c.messages());
        messages.add(new ChatMessage("user", question));
        return messages;
    }

    private static void remember(long userId, List<ChatMessage> messages, String answer) {
        List<ChatMessage> all = new ArrayList<>(messages);
        all.add(new ChatMessage("assistant", answer));
        List<ChatMessage> tail = new ArrayList<>(all.subList(Math.max(0, all.size() - HISTORY_MESSAGES), all.size()));
        // Der Verlauf muss mit einer Frage beginnen
        while (!tail.isEmpty() && !tail.get(0).role().equals("user")) tail.remove(0);
        CONVERSATIONS.put(userId, new Conversation(tail, Instant.now()));
    }

    private static void answer(long userId, long chatId, String question) {
        User user = UserRepository.findById(userId);
        if (user == null) return;
        try {
            AiAccess.assertAiAccess(user);
        } catch (HttpError e) {
            send(chatId, "🔒 " + TelegramMessages.esc(e.getMessage()) + "\n\nSobald ein Admin ihn freigegeben hat, beantworte ich hier deine Fragen.");
            return;
        }
        boolean claude = AppConfig.get().ai.configured;
        try {
            if (claude) AiAccess.reserveTokens(user, 3000);
        } catch (HttpError e) {
            send(chatId, "⏳ " + TelegramMessages.esc(e.getMessage()));
            return;
        }

        ScheduledFuture<?> typingTask = keepTyping(chatId);
        StringBuilder text = new StringBuilder();
        boolean[] proposed = {false};
        Consumer<ObjectNode> onEvent = event -> {
            String type = event.path("type").asText();
            if (type.equals("delta")) text.append(event.path("text").asText());
            if (type.equals("proposal")) proposed[0] = true;
        };
        List<ChatMessage> messages = history(userId, question);
        String today = Dates.todayIso();
        try {
            if (claude) {
                ChatService.runClaudeChat(userId, today, messages, onEvent,
                        () -> AiAccess.remainingTokens(user),
                        (usage, model) -> AiAccess.recordUsage(userId, "chat", usage, model),
                        new StreamSignal(), true);
            } else {
                DemoChat.runDemoChat(userId, today, question, onEvent, new StreamSignal());
                if (proposed[0]) text.append("\n\nÄndern kannst du das in der FitTrack-App unter Training.");
            }
        } catch (RuntimeException e) {
            typingTask.cancel(false);
            LOG.warning("[Telegram] Coach-Antwort fehlgeschlagen: " + e.getMessage());
            send(chatId, "⚠️ " + TelegramMessages.esc(ClaudeProvider.describeAiError(e)));
            return;
        }
        typingTask.cancel(false);
        String answer = text.toString().strip();
        remember(userId, messages, answer);
        send(chatId, TelegramMessages.coachAnswer(answer));
    }
}
