package de.fittrack.domain;

import java.util.List;

/**
 * Was sich am Profilbild einstellen lässt: Darstellungsarten, Avatar-Merkmale und die Objekte,
 * die Nutzer per Serie (Streak) freischalten.
 *
 * Das Backend kennt nur die Schlüssel und die Regeln (wer darf was). Wie ein Merkmal oder Objekt
 * aussieht, zeichnet das Frontend (frontend/js/ui/avatar.js). AvatarCatalogTest prüft, dass das
 * Frontend jeden Schlüssel von hier kennt.
 */
public final class AvatarCatalog {

    private AvatarCatalog() {
    }

    /** Darstellung des Profilbilds: Anfangsbuchstaben, gezeichneter Avatar oder eigenes Foto. */
    public static final List<String> MODES = List.of("initials", "avatar", "photo");

    public static final List<String> SKIN_TONES = List.of("s1", "s2", "s3", "s4", "s5", "s6");
    public static final List<String> HAIR_STYLES = List.of(
            "none", "buzz", "short", "side", "curly", "mohawk", "bun", "ponytail", "bob", "long", "afro");
    public static final List<String> HAIR_COLORS = List.of(
            "black", "darkbrown", "brown", "blond", "red", "gray", "white", "blue", "pink");
    public static final List<String> EYES = List.of(
            "round", "big", "smile", "almond", "relaxed", "wink", "lashes", "focused");
    public static final List<String> BACKGROUNDS = List.of(
            "sky", "mint", "sun", "peach", "rose", "lilac", "coral", "teal", "sand", "ink", "lime");

    /** Platz für freischaltbare Hintergrundfarben (gewählt über „background“, nicht über „items“). */
    public static final String SLOT_BACKGROUND = "background";

    /** Plätze für Objekte: pro Platz höchstens ein Objekt. */
    public static final List<String> SLOTS = List.of("headwear", "eyewear", "extra");

    /** Serien, mit denen Objekte freigeschaltet werden. */
    public static final String TRACK_NUTRITION = "nutrition";
    public static final String TRACK_TRAINING = "training";

    /** Eine Trainingswoche zählt für die Serie, wenn an mindestens so vielen Tagen trainiert wurde. */
    public static final int TRAINING_DAYS_PER_WEEK = 2;

    /**
     * Ein Objekt für den Avatar.
     *
     * @param slot      Platz am Avatar (headwear, eyewear, extra)
     * @param track     Serie, die es freischaltet: nutrition (Tage in Folge mit Tagebucheintrag)
     *                  oder training (Wochen in Folge mit genug Trainingstagen)
     * @param threshold nötige Länge der Serie (Tage bzw. Wochen)
     */
    public record Item(String id, String slot, String label, String track, int threshold) {
    }

    public static final List<Item> ITEMS = List.of(
            // Ernährung: Tage in Folge mit mindestens einem Tagebucheintrag
            new Item("glasses_round", "eyewear", "Runde Brille", TRACK_NUTRITION, 3),
            new Item("cap", "headwear", "Cap", TRACK_NUTRITION, 7),
            new Item("beanie", "headwear", "Mütze", TRACK_NUTRITION, 14),
            new Item("chef", "headwear", "Kochmütze", TRACK_NUTRITION, 30),
            new Item("aviator", "eyewear", "Pilotenbrille", TRACK_NUTRITION, 60),
            new Item("chain", "extra", "Goldkette", TRACK_NUTRITION, 100),
            // Training: Wochen in Folge mit mindestens TRAINING_DAYS_PER_WEEK Trainingstagen
            new Item("headband", "headwear", "Stirnband", TRACK_TRAINING, 1),
            new Item("towel", "extra", "Handtuch", TRACK_TRAINING, 2),
            new Item("sunglasses_fast", "eyewear", "Schnelle Sonnenbrille", TRACK_TRAINING, 4),
            new Item("medal", "extra", "Medaille", TRACK_TRAINING, 8),
            new Item("headphones", "headwear", "Kopfhörer", TRACK_TRAINING, 12),
            new Item("crown", "headwear", "Krone", TRACK_TRAINING, 26),
            // Hintergrund in der Markenfarbe
            new Item("bg_lime", SLOT_BACKGROUND, "Hintergrund Neon-Lime", TRACK_TRAINING, 6));

    /** Das Objekt, das eine Hintergrundfarbe freischaltet, oder null, wenn die Farbe allen offensteht. */
    public static Item backgroundItem(String background) {
        return background == null ? null : item("bg_" + background);
    }

    public static Item item(String id) {
        for (Item item : ITEMS) if (item.id().equals(id)) return item;
        return null;
    }
}
