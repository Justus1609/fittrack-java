package de.fittrack.web.servlet;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.HttpError;
import de.fittrack.lib.Json;
import de.fittrack.repository.AvatarRepository;
import de.fittrack.repository.User;
import de.fittrack.repository.UserRepository;
import de.fittrack.service.AvatarService;
import de.fittrack.service.UserContext;
import de.fittrack.web.support.ApiRequest;
import de.fittrack.web.support.ApiServlet;

import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Profilbild: Avatar gestalten, Foto hochladen, Serien und freigeschaltete Objekte.
 *
 * Das Foto kommt wie alle Anfragen als JSON (Data-URL), damit CSRF-Schutz und Größenbegrenzung der
 * Filterkette unverändert greifen. Ausgeliefert wird es nur an den angemeldeten Nutzer selbst,
 * mit Cache-Control: no-store wie alle persönlichen Daten.
 */
@WebServlet(name = "AvatarServlet", urlPatterns = "/api/avatar/*")
public class AvatarServlet extends ApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void routes() {
        get("/avatar", r -> AvatarService.overview(user(r)));
        put("/avatar", r -> {
            AvatarService.save(user(r), r.bodyObject());
            return userJson(r);
        });
        get("/avatar/photo", this::photo);
        put("/avatar/photo", r -> {
            AvatarService.savePhoto(user(r), r.bodyObject().get("image"));
            return userJson(r);
        });
        delete("/avatar/photo", r -> {
            AvatarService.deletePhoto(user(r));
            return userJson(r);
        });
    }

    private static User user(ApiRequest r) {
        return UserRepository.findById(r.userId());
    }

    /** Antwort wie bei PUT /profile: der Nutzer mit den neuen Einstellungen (für Seitenleiste und Profil). */
    private static JsonNode userJson(ApiRequest r) {
        return Json.obj("user", UserContext.publicUser(user(r)));
    }

    private JsonNode photo(ApiRequest r) throws IOException {
        AvatarRepository.Photo photo = AvatarRepository.findPhoto(r.userId());
        if (photo == null) throw HttpError.notFound("Kein Profilbild vorhanden.");
        HttpServletResponse res = r.response();
        res.setContentType(photo.type());
        res.setContentLength(photo.bytes().length);
        res.getOutputStream().write(photo.bytes());
        return null;
    }
}
