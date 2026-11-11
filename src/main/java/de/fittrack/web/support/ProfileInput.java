package de.fittrack.web.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.domain.Constants;
import de.fittrack.domain.Dates;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;
import de.fittrack.lib.Validate;

/** Prüft die Profildaten aus Registrierung und Profilseite (parseProfile aus routes/auth.js). */
public final class ProfileInput {

    private ProfileInput() {
    }

    public static ObjectNode parse(JsonNode body, boolean partial) {
        ObjectNode profile = Json.obj();
        String name = Validate.text(body.get("name"), "Name", 1, 80, partial);
        if (name != null) profile.put("name", name);

        String birthDate = Validate.isoDate(body.get("birthDate"), "Geburtsdatum", partial, null, null);
        if (birthDate != null) {
            int age = Dates.ageOn(birthDate);
            if (age < 16) throw HttpError.badRequest("Du musst mindestens 16 Jahre alt sein.");
            if (age > 110) throw HttpError.badRequest("Bitte prüfe dein Geburtsdatum.");
            profile.put("birthDate", birthDate);
        }
        String sex = Validate.oneOf(body.get("sex"), "Geschlecht", Constants.SEXES, partial);
        if (sex != null) profile.put("sex", sex);
        String calcBasis = Validate.oneOf(body.get("calcBasis"), "Berechnungsgrundlage", Constants.CALC_BASES, true);
        if (calcBasis != null) profile.put("calcBasis", calcBasis);
        Double heightCm = Validate.number(body.get("heightCm"), "Größe", 120, 230, false, partial);
        if (heightCm != null) profile.put("heightCm", Js.round(heightCm));
        String activityLevel = Validate.oneOf(body.get("activityLevel"), "Alltagsaktivität", Constants.ACTIVITY_LEVELS, true);
        if (activityLevel != null) profile.put("activityLevel", activityLevel);
        String nutritionGoal = Validate.oneOf(body.get("nutritionGoal"), "Ernährungsziel", Constants.NUTRITION_GOALS, true);
        if (nutritionGoal != null) profile.put("nutritionGoal", nutritionGoal);
        // Zielgewicht (optional): null löscht es wieder
        JsonNode target = body.get("targetWeightKg");
        if (target != null && target.isNull()) profile.putNull("targetWeightKg");
        else {
            Double targetWeight = Validate.numberOpt(target, "Zielgewicht", 30, 300);
            if (targetWeight != null) profile.put("targetWeightKg", Js.round1(targetWeight));
        }
        return profile;
    }
}
