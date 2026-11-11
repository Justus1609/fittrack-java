package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.config.AppConfig;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.SessionRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.UserContext;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;
import de.fittrack.web.support.Cookies;
import de.fittrack.web.support.ProfileInput;

import javax.servlet.annotation.WebServlet;
import java.util.Locale;

/** Registrierung, Login, Logout und aktueller Nutzer (Port von server/routes/auth.js). */
@WebServlet(name = "AuthServlet", urlPatterns = "/api/auth/*")
public class AuthServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        post("/auth/register", this::register);
        post("/auth/login", this::login);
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
        return Json.obj("user", UserContext.publicUser(UserRepository.findById(userId)));
    }

    private JsonNode login(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String email = Validate.text(body.get("email"), "E-Mail", 254).toLowerCase(Locale.ROOT);
        String password = Validate.text(body.get("password"), "Passwort").length(1, 200).get();

        User user = UserRepository.findByEmail(email);
        // Auch bei unbekannter E-Mail wird ein Hash geprüft → gleiche Antwortzeit, keine Rückschlüsse
        boolean valid = Crypto.verifyPassword(password, user != null ? user.passwordHash() : Crypto.dummyHash());
        if (user == null || !valid) throw HttpError.unauthorized("E-Mail oder Passwort ist falsch.");

        startSession(r, user.id());
        return Json.obj("user", UserContext.publicUser(user));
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
        SessionRepository.NewSession session = SessionRepository.createSession(userId, AppConfig.get().sessionDays);
        Cookies.setSession(r.raw(), r.response(), session.token(), session.expiresAt());
    }
}
