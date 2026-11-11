package de.fittrack.repository;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Ein Nutzer mit entschlüsselten Daten.
 *
 * @param profile           Name, Geburtsdatum, Geschlecht, Größe, Alltagsaktivität, Ziele, Zielgewicht (freies JSON-Objekt wie im Original)
 * @param tokenLimit        eigenes Monatslimit für KI-Tokens oder null (= Standard aus der Konfiguration)
 * @param calendarEnabled   Kalender-Abo eingerichtet (der Token selbst liegt nur als HMAC in der Datenbank)
 * @param totpSecretEnc     verschlüsseltes TOTP-Geheimnis oder null (Zwei-Faktor-Anmeldung noch nicht eingerichtet)
 * @param totpEnabled       Zwei-Faktor-Anmeldung aktiv (Geheimnis wurde mit einem gültigen Code bestätigt)
 */
public record User(
        long id,
        String email,
        ObjectNode profile,
        String passwordHash,
        String consentAt,
        String createdAt,
        String role,
        String aiStatus,
        String aiStatusAt,
        Long tokenLimit,
        boolean calendarEnabled,
        String calendarCreatedAt,
        String totpSecretEnc,
        boolean totpEnabled) {

    public boolean isAdmin() {
        return "admin".equals(role);
    }

    @Override
    public String toString() {
        // Keine Personendaten in Logs
        return "User{id=" + id + ", role=" + role + "}";
    }
}
