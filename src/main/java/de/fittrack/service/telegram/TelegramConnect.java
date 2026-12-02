package de.fittrack.service.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Constants;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.repository.TelegramRepository;
import de.fittrack.repository.User;
import de.fittrack.service.ConnectService;
import de.fittrack.service.telegram.TelegramClient.TelegramException;

import java.util.logging.Logger;

/**
 * Connect über Telegram: Einladungen zu gemeinsamen Trainings mit Knöpfen „Zusagen“/„Absagen“, dazu kurze
 * Nachrichten, wenn jemand zusagt, absagt oder eine Einladung zum Verbinden annimmt. Nur an Nutzer, die Telegram
 * verbunden haben; ohne Bot passiert nichts.
 */
public final class TelegramConnect implements ConnectService.Notifier {

    private static final Logger LOG = Logger.getLogger(TelegramConnect.class.getName());
    static final String PREFIX = "jt:";

    private static void send(User to, String html, ObjectNode markup) {
        if (to == null || !AppConfig.get().telegram.configured) return;
        TelegramRepository.Settings s = TelegramRepository.find(to.id());
        if (!s.connected()) return;
        try {
            TelegramClient.sendMessage(s.chatId(), html, markup);
        } catch (TelegramException e) {
            LOG.warning("[Telegram] Connect-Nachricht an Nutzer " + to.id() + " nicht zugestellt (" + e.code() + ").");
        }
    }

    static String esc(String s) {
        return TelegramMessages.esc(s);
    }

    /** Text einer Einladung (auch nach dem Antworten, dann ohne Knöpfe). */
    static String inviteText(JsonNode j, String creatorName) {
        StringBuilder out = new StringBuilder("🤝 <b>").append(esc(creatorName)).append(" lädt dich zum Training ein</b>\n\n");
        String sport = Constants.text(Constants.SPORTS, Json.str(j, "sport"));
        out.append("<b>").append(esc(j.path("title").asText(sport))).append("</b>");
        if (sport != null && !sport.equals(j.path("title").asText())) out.append(" · ").append(esc(sport));
        out.append("\n📅 ").append(esc(ConnectService.when(j))).append(" Uhr");
        String intensity = Constants.label(Constants.INTENSITIES, Json.str(j, "intensity"));
        out.append("\n⏱ ").append(j.path("durationMin").asInt()).append(" min").append(intensity != null ? " · " + esc(intensity) : "");
        if (Json.str(j, "place") != null) out.append("\n📍 ").append(esc(j.get("place").asText()));
        if (Json.str(j, "note") != null) out.append("\n💬 ").append(esc(j.get("note").asText()));
        return out.toString();
    }

    @Override
    public void invited(ObjectNode joint, User creator, User partner) {
        long id = joint.get("id").asLong();
        ObjectNode markup = Json.obj("inline_keyboard", Json.arrOf(Json.arrOf(
                Json.obj("text", "✓ Zusagen", "callback_data", PREFIX + "a:" + id),
                Json.obj("text", "Absagen", "callback_data", PREFIX + "d:" + id))));
        send(partner, inviteText(joint, ConnectService.nameOf(creator)), markup);
    }

    @Override
    public void answered(ObjectNode joint, User from, User to, String status) {
        String name = esc(ConnectService.firstName(from));
        String what = esc(joint.path("title").asText("Training")) + " am " + esc(ConnectService.when(joint)) + " Uhr";
        String text = switch (status) {
            case "accepted" -> "✅ <b>" + name + " hat zugesagt</b>\n" + what + " steht jetzt in deinem Trainingsplan.";
            case "declined" -> "🙅 <b>" + name + " hat abgesagt</b>\n" + what + ". Schlag in FitTrack einen anderen Termin vor.";
            default -> "🚫 <b>" + name + " hat das gemeinsame Training abgesagt</b>\n" + what + " ist aus deinem Plan entfernt.";
        };
        send(to, text, null);
    }

    @Override
    public void connected(User inviter, User friend) {
        send(inviter, "🤝 <b>" + esc(ConnectService.nameOf(friend)) + " hat deine Einladung angenommen.</b>\n"
                + "Ihr seid jetzt in FitTrack verbunden. Unter <b>Connect</b> legst du fest, was du teilst.", null);
    }

    /** Knopf „Zusagen“/„Absagen“ unter einer Einladung. */
    static String handleCallback(long userId, long chatId, long messageId, String data) {
        String[] p = data.substring(PREFIX.length()).split(":");
        if (p.length != 2 || !(p[0].equals("a") || p[0].equals("d"))) return "Unbekannter Knopf.";
        long id;
        try {
            id = Long.parseLong(p[1]);
        } catch (NumberFormatException e) {
            return "Unbekannter Knopf.";
        }
        boolean accept = p[0].equals("a");
        ObjectNode result;
        try {
            result = ConnectService.respond(userId, id, accept);
        } catch (HttpError e) {
            TelegramClient.editMessage(chatId, messageId, "🤝 <i>" + esc(e.getMessage()) + "</i>", null);
            return e.getMessage();
        }
        String text = inviteText(result, result.path("with").path("name").asText("Jemand"))
                + (accept ? "\n\n✅ <b>Zugesagt</b> – steht jetzt in deinem Trainingsplan." : "\n\n<b>Abgesagt.</b>");
        TelegramClient.editMessage(chatId, messageId, text, null);
        return accept ? "Zugesagt" : "Abgesagt";
    }
}
