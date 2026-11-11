package de.fittrack.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;

/**
 * Kalender-Abo (Erweiterung F4): Statt einer .ics-Datei abonniert der Kalender eine geheime Adresse.
 * Der Token hat 256 Bit Zufall, in der Datenbank liegt nur sein HMAC. Er wird nur einmal angezeigt;
 * „Neu erzeugen“ macht den alten Link ungültig.
 */
public final class CalendarService {

    private CalendarService() {
    }

    static String tokenHash(String token) {
        return Crypto.blindIndex("calendar:" + token);
    }

    /** Neuen Token erzeugen (ersetzt einen vorhandenen). */
    public static ObjectNode create(long userId) {
        String token = Crypto.randomToken(32);
        UserRepository.setCalendarToken(userId, tokenHash(token));
        User user = UserRepository.findById(userId);
        return Json.obj("token", token, "createdAt", user.calendarCreatedAt());
    }

    public static void disable(long userId) {
        UserRepository.clearCalendarToken(userId);
    }

    /** Nutzer zu einem Abo-Token oder null (ungültig oder abgeschaltet). */
    public static User userForToken(String token) {
        if (token == null || token.length() < 20 || token.length() > 100 || !token.matches("[A-Za-z0-9_-]+")) return null;
        return UserRepository.findByCalendarTokenHash(tokenHash(token));
    }
}
