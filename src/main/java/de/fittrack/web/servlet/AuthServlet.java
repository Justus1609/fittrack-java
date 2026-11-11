package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Devices;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.LoginChallengeRepository;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.SessionRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.SecurityService;
import de.fittrack.service.UserContext;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;
import de.fittrack.web.support.Cookies;
import de.fittrack.web.support.LoginAttempts;
import de.fittrack.web.support.ProfileInput;

import javax.servlet.annotation.WebServlet;
import java.util.Locale;

/**
 * Registrierung, Login (optional mit zweitem Faktor), Logout, „Passwort vergessen“ und aktueller Nutzer
 * (Port von server/routes/auth.js, erweitert um F17/F18).
 */
@WebServlet(name = "AuthServlet", urlPatterns = "/api/auth/*")
public class AuthServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        post("/auth/register", this::register);
        post("/auth/login", this::login);
        post("/auth/login/verify", this::verifySecondFactor);
        post("/auth/recover", this::recover);
        post("/auth/logout", this::logout);
        get("/auth/me", this::me);
    }

    private JsonNode register(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String email = Validate.email(body.get("email"));
        String password = Validate.password(body.get("password"));
        ObjectNode profile = Json.obj("activityLevel", "sedentary", "nutritionGoal", "maintain", "calcBasis", "average");
        profile.setAll(ProfileInput.parse(body, false));
        double weightKg = Validate.number(body.get("weightKg"), "Gewicht", 30, 300);
        JsonNode consent = body.get("consent");
        if (consent == null || !consent.isBoolean() || !consent.booleanValue()) {
            throw HttpError.badRequest("Bitte stimme der Verarbeitung deiner Gesundheitsdaten zu, um FitTrack zu nutzen.");
        }

        String passwordHash = Crypto.hashPassword(password);
        long userId = UserRepository.createUser(email, passwordHash, profile, Dates.nowIso());
        MetricRepository.upsertMetric(userId, Dates.todayIso(), "weight", Js.round1(weightKg), "manual");

        startSession(r, userId);
        r.status(201);
        // Wiederherstellungscodes für „Passwort vergessen“ (F17): werden genau einmal angezeigt
        return Json.obj("user", UserContext.publicUser(UserRepository.findById(userId)),
                "recoveryCodes", Json.arr(SecurityService.issueRecoveryCodes(userId)));
    }

    /** Schlüssel für das Versuchslimit pro Konto (E-Mail-Suchindex, nie die E-Mail selbst). */
    private static String accountKey(String email) {
        return "login:" + Crypto.blindIndex(email);
    }

    private JsonNode login(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String email = Validate.text(body.get("email"), "E-Mail").length(1, 254).get().toLowerCase(Locale.ROOT);
        String password = Validate.text(body.get("password"), "Passwort").length(1, 200).get();
        String key = accountKey(email);
        LoginAttempts.check(key);

        User user = UserRepository.findByEmail(email);
        // Auch bei unbekannter E-Mail wird ein Hash geprüft → gleiche Antwortzeit, keine Rückschlüsse
        boolean valid = Crypto.verifyPassword(password, user != null ? user.passwordHash() : Crypto.dummyHash());
        if (user == null || !valid) {
            LoginAttempts.failure(key);
            throw HttpError.unauthorized("E-Mail oder Passwort ist falsch.");
        }

        if (user.totpEnabled()) {
            // Zweiter Schritt (F18): Passwort stimmt, jetzt fehlt der Code aus der Authenticator-App
            String challenge = LoginChallengeRepository.create(user.id());
            return Json.obj("twoFactor", true, "challenge", challenge);
        }
        LoginAttempts.success(key);
        startSession(r, user.id());
        return Json.obj("user", UserContext.publicUser(user));
    }

    private JsonNode verifySecondFactor(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String challenge = Validate.text(body.get("challenge"), "Anmeldung").length(1, 100).get();
        String code = Validate.text(body.get("code"), "Code").length(6, 20).get();
        Long userId = LoginChallengeRepository.peek(challenge);
        if (userId == null) throw HttpError.unauthorized("Die Anmeldung ist abgelaufen. Bitte gib dein Passwort erneut ein.");
        String key = "2fa:" + userId;
        LoginAttempts.check(key);
        User user = UserRepository.findById(userId);
        if (user == null || !SecurityService.verifySecondFactor(user, code)) {
            LoginAttempts.failure(key);
            throw HttpError.unauthorized("Der Code ist nicht gültig.");
        }
        LoginAttempts.success(key);
        LoginChallengeRepository.delete(challenge);
        startSession(r, user.id());
        return Json.obj("user", UserContext.publicUser(UserRepository.findById(userId)),
                "recoveryCodes", SecurityService.recoveryCodeStatus(userId));
    }

    /**
     * „Passwort vergessen“ (F17) ohne E-Mail-Versand: E-Mail + Wiederherstellungscode → neues Passwort.
     * Es gehen keine Daten verloren, weil die Verschlüsselung am Master-Key hängt, nicht am Passwort.
     * Danach sind alle Geräte abgemeldet; angemeldet wird man wie gewohnt (bei Zwei-Faktor mit Code).
     */
    private JsonNode recover(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String email = Validate.email(body.get("email"));
        String code = Validate.text(body.get("code"), "Wiederherstellungscode").length(1, 40).get();
        String newPassword = Validate.password(body.get("newPassword"), "Neues Passwort");
        String key = "recover:" + Crypto.blindIndex(email);
        LoginAttempts.check(key);
        User user;
        try {
            user = SecurityService.resetPasswordWithCode(email, code, newPassword);
        } catch (HttpError e) {
            LoginAttempts.failure(key);
            throw e;
        }
        LoginAttempts.success(key);
        LoginAttempts.success(accountKey(email));
        return Json.obj("ok", true, "remainingCodes", SecurityService.recoveryCodeStatus(user.id()).get("remaining"));
    }

    private JsonNode logout(ApiRequest r) {
        if (r.sessionToken() != null) SessionRepository.deleteSession(r.sessionToken());
        Cookies.clearSession(r.raw(), r.response());
        return Json.obj("ok", true);
    }

    private JsonNode me(ApiRequest r) {
        Long userId = r.userIdOrNull();
        User user = userId == null ? null : UserRepository.findById(userId);
        return Json.obj("user", user == null ? null : UserContext.publicUser(user));
    }

    private static void startSession(ApiRequest r, long userId) {
        String device = Devices.describe(r.raw().getHeader("User-Agent"));
        SessionRepository.NewSession session = SessionRepository.createSession(userId, AppConfig.get().sessionDays, device);
        Cookies.setSession(r.raw(), r.response(), session.token(), session.expiresAt());
    }
}
