package de.fittrack.domain;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Das Backend kennt die Schlüssel des Avatars, das Frontend zeichnet sie. Dieser Test hält beide zusammen:
 * Jeder Schlüssel aus AvatarCatalog muss in frontend/js/ui/avatar.js als Eintrag vorkommen.
 */
class AvatarCatalogTest {

    @Test
    void frontendKenntJedenSchluessel() throws IOException {
        String js = Files.readString(Path.of("frontend/js/ui/avatar.js"), StandardCharsets.UTF_8);
        List<String> keys = new ArrayList<>();
        keys.addAll(AvatarCatalog.MODES);
        keys.addAll(AvatarCatalog.SKIN_TONES);
        keys.addAll(AvatarCatalog.HAIR_STYLES);
        keys.addAll(AvatarCatalog.HAIR_COLORS);
        keys.addAll(AvatarCatalog.EYES);
        keys.addAll(AvatarCatalog.BACKGROUNDS);
        keys.addAll(AvatarCatalog.SLOTS);
        for (AvatarCatalog.Item item : AvatarCatalog.ITEMS) keys.add(item.id());
        for (String key : keys) {
            assertTrue(Pattern.compile("(^|[\\s{,])" + Pattern.quote(key) + "\\s*:", Pattern.MULTILINE).matcher(js).find(),
                    "frontend/js/ui/avatar.js kennt den Schlüssel „" + key + "“ nicht");
        }
    }

    @Test
    void objekteSindEindeutigUndVollstaendigBeschrieben() {
        Set<String> ids = new HashSet<>();
        for (AvatarCatalog.Item item : AvatarCatalog.ITEMS) {
            assertTrue(ids.add(item.id()), "doppelt: " + item.id());
            assertTrue(AvatarCatalog.SLOTS.contains(item.slot()) || item.slot().equals(AvatarCatalog.SLOT_BACKGROUND), item.id());
            if (item.slot().equals(AvatarCatalog.SLOT_BACKGROUND)) {
                assertTrue(item.id().startsWith("bg_") && AvatarCatalog.BACKGROUNDS.contains(item.id().substring(3)), item.id());
            }
            assertTrue(List.of(AvatarCatalog.TRACK_NUTRITION, AvatarCatalog.TRACK_TRAINING).contains(item.track()), item.id());
            assertTrue(item.threshold() >= 1, item.id());
            assertTrue(!item.label().isBlank(), item.id());
        }
        // Jede Serie hat ein frühes Ziel, damit der Einstieg schnell belohnt wird
        assertEquals(3, AvatarCatalog.ITEMS.stream().filter(i -> i.track().equals(AvatarCatalog.TRACK_NUTRITION)).mapToInt(AvatarCatalog.Item::threshold).min().orElseThrow());
        assertEquals(1, AvatarCatalog.ITEMS.stream().filter(i -> i.track().equals(AvatarCatalog.TRACK_TRAINING)).mapToInt(AvatarCatalog.Item::threshold).min().orElseThrow());
        assertNotNull(AvatarCatalog.item("cap"));
        assertNull(AvatarCatalog.item("helm"));
        assertNull(AvatarCatalog.item(null));
    }
}
