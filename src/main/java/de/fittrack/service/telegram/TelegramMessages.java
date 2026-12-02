package de.fittrack.service.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import de.fittrack.lib.Js;
import de.fittrack.lib.Json;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Texte der Telegram-Nachrichten – reine Funktionen ohne Datenbank und Netz.
 *
 * Telegram zeigt eine kleine Auswahl an HTML (fett, kursiv). Alles, was aus den Daten des Nutzers stammt
 * (Namen von Gerichten und Lebensmitteln), wird maskiert, damit ein „&lt;“ im Namen die Nachricht nicht zerstört.
 */
public final class TelegramMessages {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN);

    /** Reihenfolge der Mahlzeiten über den Tag. */
    public static final List<String> MEALS = List.of("breakfast", "lunch", "snack", "dinner");

    private static final Map<String, String> LABELS = Map.of(
            "breakfast", "Frühstück", "lunch", "Mittagessen", "dinner", "Abendessen", "snack", "Snack");
    private static final Map<String, String> ICONS = Map.of(
            "breakfast", "🍳", "lunch", "🥗", "dinner", "🍽", "snack", "🍎");

    private TelegramMessages() {
    }

    public static String label(String meal) {
        return LABELS.getOrDefault(meal, "Mahlzeit");
    }

    /** Maskiert die drei Zeichen, die in Telegram-HTML eine Bedeutung haben. */
    static String esc(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String number(JsonNode node, String field, int decimals) {
        Double value = Json.dbl(node, field);
        return value == null ? "–" : Js.formatDe(value, decimals);
    }

    /**
     * Eine Mahlzeit aus dem Essensplan.
     *
     * @param date    Tag der Mahlzeit (JJJJ-MM-TT)
     * @param meal    breakfast, lunch, dinner oder snack
     * @param entries die Mahlzeiten dieser Art an diesem Tag (meist eine; bei zwei Snacks beide)
     * @param day     der ganze Tag aus dem Essensplan (für „Mahlzeit 2 von 4“ und die Tagessumme)
     * @param test    Testnachricht: wird als solche gekennzeichnet
     */
    public static String meal(String date, String meal, List<JsonNode> entries, JsonNode day, boolean test) {
        StringBuilder out = new StringBuilder();
        if (test) out.append("🧪 <i>Testnachricht – so sehen deine Mahlzeiten aus</i>\n\n");
        out.append(ICONS.getOrDefault(meal, "🍴")).append(" <b>").append(label(meal)).append("</b>  ·  ")
                .append(LocalDate.parse(date).format(DAY)).append('\n');

        for (JsonNode entry : entries) {
            String title = Json.str(entry, "title");
            out.append('\n');
            if (title != null) out.append("<b>").append(esc(title)).append("</b>\n");
            for (JsonNode item : Json.arrOrEmpty(entry, "items")) {
                String name = Json.str(item, "name");
                out.append("▫️ <b>").append(number(item, "grams", 0)).append(" g</b>  ")
                        .append(esc(name == null ? "Lebensmittel" : name));
                if (Json.dbl(item, "kcal") != null) out.append("  <i>").append(number(item, "kcal", 0)).append(" kcal</i>");
                out.append('\n');
            }
            JsonNode totals = entry.get("totals");
            if (totals != null) {
                out.append("\n🔥 <b>").append(number(totals, "kcal", 0)).append(" kcal</b>\n")
                        .append("💪 Eiweiß <b>").append(number(totals, "protein", 0)).append(" g</b>  ·  ")
                        .append("🌾 Kohlenhydrate <b>").append(number(totals, "carbs", 0)).append(" g</b>  ·  ")
                        .append("🥑 Fett <b>").append(number(totals, "fat", 0)).append(" g</b>\n");
            }
        }

        // Wo im Tag steht diese Mahlzeit? ●●○○ Mahlzeit 2 von 4
        List<JsonNode> all = new java.util.ArrayList<>();
        Json.arrOrEmpty(day, "meals").forEach(all::add);
        // Gezählt wird in der Reihenfolge über den Tag (Frühstück, Mittagessen, Snack, Abendessen),
        // nicht in der Reihenfolge, in der der Plan die Mahlzeiten ablegt
        int position = 0;
        boolean present = false;
        for (JsonNode m : all) {
            String kind = Json.str(m, "meal");
            if (meal.equals(kind)) present = true;
            if (MEALS.indexOf(kind) <= MEALS.indexOf(meal)) position++;
        }
        if (!present) position = 0;
        if (position > 0 && all.size() > 1) {
            out.append('\n').append("●".repeat(position)).append("○".repeat(all.size() - position))
                    .append("  Mahlzeit ").append(position).append(" von ").append(all.size());
            JsonNode dayTotals = day.get("totals");
            if (dayTotals != null) out.append("  ·  Tagesplan ").append(number(dayTotals, "kcal", 0)).append(" kcal");
            out.append('\n');
        }
        out.append("\n<i>Guten Appetit!</i>");
        return out.toString();
    }

    /** Hinweis, wenn für heute kein Essensplan vorliegt (höchstens einmal pro Woche). */
    public static String noPlan(boolean test) {
        return (test ? "🧪 <i>Testnachricht</i>\n\n" : "")
                + "📭 <b>Kein Essensplan für heute</b>\n\n"
                + "Erstelle in FitTrack unter <b>Ernährung → Essensplan</b> einen neuen Plan. "
                + "Dann schicke ich dir deine Mahlzeiten wieder zu den eingestellten Zeiten.";
    }

    public static String connected(String name) {
        return "✅ <b>Verbunden mit FitTrack</b>\n\n"
                + (name == null ? "" : "Hallo " + esc(name) + "! ")
                + "Ab jetzt kann ich dir deinen Essensplan schicken und dich abends an deinen Check-in erinnern. "
                + "Zeiten und Ein/Aus stellst du in FitTrack im Profil ein.\n\n"
                + "💬 Außerdem kannst du mir hier jederzeit Fragen zu deinem Training und deiner Ernährung stellen – "
                + "ich antworte mit deinen Daten aus FitTrack.\n\n"
                + "<i>/hilfe zeigt alle Befehle.</i>";
    }

    public static String help() {
        return "🤖 <b>FitTrack-Coach</b>\n\n"
                + "🍽 Schick mir ein Foto oder schreib, was du gegessen hast – ich trage es ins Tagebuch ein.\n\n"
                + "Schreib mir einfach deine Frage, zum Beispiel:\n"
                + "• <i>Wie war meine Trainingswoche?</i>\n"
                + "• <i>Habe ich heute genug Eiweiß gegessen?</i>\n"
                + "• <i>Soll ich heute hart trainieren?</i>\n\n"
                + "/essen – Essen eintragen (Text danach oder Foto)\n"
                + "/checkin – Tages-Check-in beantworten\n"
                + "/neu – neues Gespräch beginnen\n"
                + "/stop – Essensplan und Check-in-Erinnerung pausieren\n"
                + "/hilfe – diese Übersicht";
    }

    public static String notConnected() {
        return "👋 Hallo! Um mir Fragen zu stellen oder deinen Essensplan zu bekommen, verbinde zuerst dein Konto:\n\n"
                + "Öffne FitTrack, geh ins <b>Profil → Telegram</b> und tippe auf „Mit Telegram verbinden“.";
    }

    // ------------------------------------------------------------------ Essen per Telegram

    /** „Heute noch offen: 820 kcal von 2.400 kcal“ bzw. „150 kcal über deinem Ziel“. */
    static String batteryLine(JsonNode battery, String dayLabel) {
        long remaining = battery.path("remaining").asLong();
        String target = Js.formatDe(battery.path("target").asDouble(), 0);
        String when = dayLabel == null ? "Heute" : "Am " + dayLabel;
        if (remaining >= 0) return "🔋 " + when + " noch offen: <b>" + Js.formatDe(remaining, 0) + " kcal</b> von " + target + " kcal";
        return "🔋 " + when + " <b>" + Js.formatDe(-remaining, 0) + " kcal über</b> deinem Ziel von " + target + " kcal";
    }

    /** Bestätigung nach dem Eintragen: was, wie viel, und was heute noch offen ist. */
    public static String foodLogged(String mealLabel, String dish, List<? extends JsonNode> entries, List<String> unmatched, JsonNode battery, String dayLabel) {
        StringBuilder out = new StringBuilder("✅ <b>Eingetragen</b> · ").append(esc(mealLabel));
        if (dayLabel != null) out.append(" · ").append(esc(dayLabel));
        out.append('\n');
        if (dish != null && !dish.isBlank()) out.append("<b>").append(esc(dish)).append("</b>\n");
        double kcal = 0;
        double protein = 0;
        for (JsonNode e : entries) {
            kcal += e.path("kcal").asDouble();
            protein += e.path("protein").asDouble();
            out.append("• ").append(number(e, "grams", 0)).append(" g ").append(esc(Json.str(e, "name")))
                    .append(" – ").append(number(e, "kcal", 0)).append(" kcal\n");
        }
        if (entries.size() > 1) {
            out.append("Zusammen <b>").append(Js.formatDe(kcal, 0)).append(" kcal</b> · ").append(Js.formatDe(protein, 0)).append(" g Eiweiß\n");
        }
        if (unmatched != null && !unmatched.isEmpty()) {
            List<String> parts = new java.util.ArrayList<>();
            for (String u : unmatched) parts.add(esc(u));
            out.append("<i>Nicht erkannt: ").append(String.join(", ", parts)).append("</i>\n");
        }
        out.append('\n').append(batteryLine(battery, dayLabel));
        return out.toString();
    }

    public static String foodUndone(JsonNode battery, String dayLabel) {
        return "↩️ <b>Rückgängig gemacht</b> – der Eintrag ist wieder aus dem Tagebuch.\n\n" + batteryLine(battery, dayLabel);
    }

    public static String foodNotRecognized(List<String> unmatched) {
        List<String> parts = new java.util.ArrayList<>();
        if (unmatched != null) for (String u : unmatched) parts.add(esc(u));
        return "🤔 Darin habe ich kein Lebensmittel aus der FitTrack-Datenbank erkannt"
                + (parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")") + ".\n\n"
                + "Beschreib es etwas genauer, z. B. <i>200 g Nudeln mit Tomatensoße</i>, oder schick ein Foto.";
    }

    public static String foodHelp() {
        return "🍽 <b>Essen eintragen</b>\n\n"
                + "Schick mir ein <b>Foto</b> von deinem Teller oder schreib, was du gegessen hast – zum Beispiel "
                + "<i>2 Brötchen mit Käse und ein Kaffee</i>. Ich trage es ins Ernährungstagebuch ein und sage dir, "
                + "wie viele kcal heute noch offen sind.\n\n"
                + "Wird ein Text als Frage verstanden, schreib <code>/essen</code> davor.";
    }

    public static String newConversation() {
        return "🆕 Neues Gespräch. Was möchtest du wissen?";
    }

    /**
     * Antwort des Coaches für Telegram: Text maskieren, dann die wenige Markdown-Formatierung des Coaches
     * (**fett**, Aufzählungen mit „- “) in Telegram-HTML umsetzen. Telegram erlaubt höchstens 4096 Zeichen.
     */
    public static String coachAnswer(String markdown) {
        String text = esc(markdown == null ? "" : markdown.strip());
        text = text.replaceAll("\\*\\*([^*\\n]+?)\\*\\*", "<b>$1</b>");
        text = text.replaceAll("(?m)^\\s*[-*] ", "• ");
        if (text.isEmpty()) text = "Dazu habe ich gerade keine Antwort. Versuch es bitte noch einmal.";
        if (text.length() > 3900) {
            text = text.substring(0, 3900);
            int open = text.lastIndexOf("<b>");
            if (open > text.lastIndexOf("</b>")) text = text.substring(0, open);
            text = text + " …";
        }
        return text;
    }

    public static String unknownCode() {
        return "🔑 Dieser Verbindungslink ist nicht mehr gültig.\n\n"
                + "Öffne FitTrack, geh ins <b>Profil → Telegram</b> und tippe dort auf „Mit Telegram verbinden“.";
    }

    public static String stopped() {
        return "⏸ <b>Nachrichten pausiert</b>\n\nEssensplan und Check-in-Erinnerung sind aus. In FitTrack kannst du sie im Profil "
                + "jederzeit wieder einschalten. /checkin funktioniert weiterhin.";
    }

    public static String noCheckinQuestions() {
        return "📝 <b>Check-in</b>\n\nDu hast noch keine Fragen für deinen Tages-Check-in. Lege sie in FitTrack unter "
                + "<b>Insights</b> an – zum Beispiel „Hast du heute Koffein getrunken?“ oder „Wie viel Stress hattest du?“.";
    }
}
