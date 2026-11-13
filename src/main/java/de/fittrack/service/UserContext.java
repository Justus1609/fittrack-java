package de.fittrack.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.RequestCache;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;

/**
 * Bündelt alles, was viele Berechnungen über einen Nutzer brauchen:
 * Profil, Alter am Stichtag und das aktuellste Gewicht (Port von server/services/userContext.js).
 */
public record UserContext(
        User user,
        ObjectNode profile,
        int age,
        double weightKg,
        double heightCm,
        String sex,
        String calcBasis,
        String activityLevel,
        String nutritionGoal) {

    /** Kontext an einem Stichtag; innerhalb einer lesenden Anfrage nur einmal geladen (siehe RequestCache). */
    public static UserContext of(long userId, String date) {
        return RequestCache.get("userContext:" + userId + ":" + date, () -> load(userId, date));
    }

    private static UserContext load(long userId, String date) {
        User user = UserRepository.findById(userId);
        if (user == null) throw HttpError.notFound("Nutzer nicht gefunden.");
        ObjectNode profile = user.profile();
        ObjectNode weight = MetricRepository.latestMetric(userId, "weight", date);
        if (weight == null) weight = MetricRepository.latestMetric(userId, "weight", null);
        String calcBasis = Json.str(profile, "calcBasis");
        String activity = Json.str(profile, "activityLevel");
        String goal = Json.str(profile, "nutritionGoal");
        return new UserContext(
                user,
                profile,
                Dates.ageOn(Json.str(profile, "birthDate"), date),
                weight == null ? 70 : weight.get("value").asDouble(),
                Json.dbl(profile, "heightCm", Double.NaN),
                Json.str(profile, "sex"),
                calcBasis == null ? "average" : calcBasis,
                activity == null ? "sedentary" : activity,
                goal == null ? "maintain" : goal);
    }

    public static UserContext of(long userId) {
        return of(userId, Dates.todayIso());
    }

    /**
     * Öffentliche Sicht auf den Nutzer (ohne Passwort-Hash). Die Avatar-Einstellungen liegen im Profil,
     * gehen aber als eigenes Feld "avatar" hinaus – vollständig, auch wenn noch nichts eingestellt wurde.
     */
    public static ObjectNode publicUser(User user) {
        ObjectNode o = Json.obj();
        o.put("id", user.id());
        o.put("email", user.email());
        ObjectNode profile = user.profile().deepCopy();
        profile.remove("avatar");
        o.set("profile", profile);
        o.set("avatar", AvatarService.config(user));
        o.put("consentAt", user.consentAt());
        o.put("createdAt", user.createdAt());
        o.put("role", user.role());
        o.put("aiStatus", user.isAdmin() ? "approved" : user.aiStatus());
        return o;
    }
}
