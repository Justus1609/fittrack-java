package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;
import de.fittrack.repository.MetricRepository;
import de.fittrack.repository.NutritionRepository;
import de.fittrack.repository.PlanRepository;
import de.fittrack.repository.SessionRepository;
import de.fittrack.repository.SettingsRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.repository.WorkoutRepository;
import de.fittrack.service.UserContext;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;
import de.fittrack.web.support.Cookies;
import de.fittrack.web.support.ProfileInput;

import javax.servlet.annotation.WebServlet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Profil, Zugangsdaten, DSGVO-Export, Konto löschen, Dashboard-Layout (Port von server/routes/profile.js). */
@WebServlet(name = "ProfileServlet", urlPatterns = "/api/profile/*")
public class ProfileServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/profile", r -> Json.obj("user", UserContext.publicUser(UserRepository.findById(r.userId()))));
        put("/profile", this::updateProfile);
        put("/profile/email", this::updateEmail);
        put("/profile/password", this::updatePassword);
        get("/profile/export", this::export);
        post("/profile/delete", this::deleteAccount);
        get("/profile/dashboard", r -> Json.obj("layout", SettingsRepository.getDashboardLayout(r.userId())));
        put("/profile/dashboard", this::saveDashboard);
    }

    private JsonNode updateProfile(ApiRequest r) {
        ObjectNode patch = ProfileInput.parse(r.bodyObject(), true);
        User user = UserRepository.findById(r.userId());
        ObjectNode profile = user.profile().deepCopy();
        profile.setAll(patch);
        UserRepository.updateProfile(r.userId(), profile);
        return Json.obj("user", UserContext.publicUser(UserRepository.findById(r.userId())));
    }

    private static User confirmPassword(long userId, JsonNode password) {
        User user = UserRepository.findById(userId);
        boolean ok = password != null && password.isTextual() && Crypto.verifyPassword(password.textValue(), user.passwordHash());
        if (!ok) throw HttpError.unauthorized("Das Passwort ist nicht korrekt.");
        return user;
    }

    private JsonNode updateEmail(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        String email = Validate.email(body.get("email"));
        confirmPassword(r.userId(), body.get("password"));
        UserRepository.updateEmail(r.userId(), email);
        return Json.obj("user", UserContext.publicUser(UserRepository.findById(r.userId())));
    }

    private JsonNode updatePassword(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        confirmPassword(r.userId(), body.get("currentPassword"));
        String newPassword = Validate.password(body.get("newPassword"), "Neues Passwort");
        UserRepository.updatePasswordHash(r.userId(), Crypto.hashPassword(newPassword));
        // Andere Geräte werden abgemeldet, dieses bleibt angemeldet
        SessionRepository.deleteOtherSessions(r.userId(), r.sessionToken());
        return Json.obj("ok", true);
    }

    /** DSGVO Art. 15/20: Alle eigenen Daten als lesbare JSON-Datei. */
    private JsonNode export(ApiRequest r) {
        long userId = r.userId();
        User user = UserRepository.findById(userId);
        ArrayNode plans = Json.arr();
        for (ObjectNode p : PlanRepository.listPlans(userId)) plans.add(PlanRepository.getPlan(userId, p.get("id").asLong()));
        ObjectNode data = Json.obj(
                "exportedAt", Dates.nowIso(),
                "account", UserContext.publicUser(user),
                "dashboardLayout", SettingsRepository.getDashboardLayout(userId),
                "bodyMetrics", Json.arr(MetricRepository.listMetrics(userId)),
                "trainingPlans", plans,
                "workouts", Json.arr(WorkoutRepository.listWorkouts(userId, null, null)),
                "foodLog", Json.arr(NutritionRepository.listLogEntries(userId, "0000-01-01", "9999-12-31")),
                "customFoods", Json.arr(NutritionRepository.listCustomFoods(userId)),
                "mealPlans", Json.arr(NutritionRepository.listMealPlans(userId)));
        r.response().setHeader("Content-Disposition", "attachment; filename=\"fittrack-export.json\"");
        return data;
    }

    /** DSGVO Art. 17: Konto und alle Daten endgültig löschen. */
    private JsonNode deleteAccount(ApiRequest r) {
        ObjectNode body = r.bodyObject();
        confirmPassword(r.userId(), body.get("password"));
        UserRepository.deleteUser(r.userId());
        Cookies.clearSession(r.raw(), r.response());
        return Json.obj("ok", true);
    }

    private JsonNode saveDashboard(ApiRequest r) {
        ArrayNode layout = Validate.array(r.bodyObject().get("layout"), "Layout", Constants.WIDGETS.size(), false);
        Set<String> seen = new HashSet<>();
        ArrayNode clean = Json.arr();
        for (JsonNode item : layout) {
            String id = Validate.oneOf(item == null ? null : item.get("id"), "Widget", Constants.WIDGETS);
            if (!seen.add(id)) throw HttpError.badRequest("Jedes Widget darf nur einmal vorkommen.");
            List<String> sizes = Json.MAPPER.convertValue(Constants.WIDGETS.get(id).get("sizes"),
                    Json.MAPPER.getTypeFactory().constructCollectionType(List.class, String.class));
            String size = Validate.oneOf(item.get("size"), "Widget-Größe", sizes);
            clean.add(Json.obj("id", id, "size", size));
        }
        SettingsRepository.saveDashboardLayout(r.userId(), clean);
        return Json.obj("layout", clean);
    }
}
