/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import megamek.client.ui.clientGUI.GUIPreferences;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The quality switches' saved form: presets and Custom sets. */
class BoardSwitchesTest {
    private static final String[] KEYS = { GUIPreferences.BOARD_QUALITY, GUIPreferences.BOARD_QUALITY_SWITCHES };
    private final GUIPreferences preferences = GUIPreferences.getInstance();
    private final Map<String, String> saved = new LinkedHashMap<>();

    @BeforeEach
    void keep() {
        for (String key : KEYS) {
            saved.put(key, preferences.getString(key));
            preferences.setValue(key, preferences.getDefaultString(key));
        }
    }

    @AfterEach
    void restore() {
        saved.forEach(preferences::setValue);
    }

    @Test
    void retiredControlsInSavedSettingsLeaveTheVulkanPresetIntact() {
        var settings = BoardSwitches.parse("HIGH;TESSELLATION=1;TERRAIN_PARALLAX=0;RELIEF_PREPASS=1");
        assertEquals(BoardSwitches.Preset.HIGH, settings.preset());
        assertEquals(BoardSwitches.of(BoardSwitches.Preset.HIGH), settings);
        assertFalse(settings.format().contains("TESSELLATION"));
    }

    @Test
    void waterQualityScalesByPresetAndRemembersCustomChoices() {
        var low = BoardSwitches.of(BoardSwitches.Preset.LOW);
        var medium = BoardSwitches.of(BoardSwitches.Preset.MEDIUM);
        var high = BoardSwitches.of(BoardSwitches.Preset.HIGH);
        assertFalse(low.on(BoardSwitch.WATER_EFFECTS));
        assertFalse(low.on(BoardSwitch.WATER_REFLECTIONS));
        assertTrue(medium.on(BoardSwitch.WATER_EFFECTS));
        assertFalse(medium.on(BoardSwitch.WATER_REFLECTIONS));
        assertTrue(high.on(BoardSwitch.WATER_EFFECTS));
        assertTrue(high.on(BoardSwitch.WATER_REFLECTIONS));

        var custom = medium.with(BoardSwitch.WATER_REFLECTIONS, true).with(BoardSwitch.WATER_EFFECTS, false);
        BoardSwitches.save(preferences, custom, custom);
        assertEquals(custom, BoardSwitches.saved(preferences));
    }

    @Test
    void changingGroundWearRestoresACustomChoice() {
        var unworn = BoardSwitches.of(BoardSwitches.Preset.HIGH).with(BoardSwitch.GROUND_WEAR_THROUGH, false);
        assertEquals(BoardSwitches.Preset.CUSTOM, unworn.preset());
        BoardSwitches.save(preferences, unworn, unworn);
        assertEquals(unworn, BoardSwitches.saved(preferences));
    }

    @Test
    void theChoiceAndItsCustomSetReadBack() {
        BoardSwitches high = BoardSwitches.of(BoardSwitches.Preset.HIGH);
        BoardSwitches custom = high.with(BoardSwitch.AMBIENT_OCCLUSION, false);
        BoardSwitches.save(preferences, high, custom);
        assertEquals("HIGH", preferences.getBoardQuality());
        assertEquals(high, BoardSwitches.saved(preferences), "a saved preset is its own values");
        assertTrue(high.on(BoardSwitch.AMBIENT_OCCLUSION));
        assertEquals(custom, BoardSwitches.savedCustom(preferences));
        BoardSwitches.save(preferences, custom, custom);
        assertEquals("CUSTOM", preferences.getBoardQuality());
        assertEquals(custom, BoardSwitches.saved(preferences));
    }

    @Test
    void theTextReadsBackAndToleratesWhatItDoesNotKnow() {
        BoardSwitches set = BoardSwitches.of(BoardSwitches.Preset.MEDIUM).with(BoardSwitch.MEADOW_SHARE, .35f)
              .with(BoardSwitch.TERRAIN_ANISOTROPY, 4);
        assertEquals(set, BoardSwitches.parse(set.format()));
        assertEquals(BoardSwitches.of(BoardSwitches.Preset.HIGH).with(BoardSwitch.AMBIENT_OCCLUSION, false),
              BoardSwitches.parse("high;AMBIENT_OCCLUSION=0;NO_SUCH_SWITCH=3;HALF_RATE_WAVES=1;DETAIL_SCALE=x"));
        assertEquals(BoardSwitches.of(BoardSwitches.Preset.MEDIUM), BoardSwitches.parse(""), "nothing named is Medium");
        assertEquals(4, BoardSwitches.parse("DETAIL_SCALE=9").get(BoardSwitch.DETAIL_SCALE), "kept within the range");
    }

    @Test
    void thePresetIsDerivedFromTheValues() {
        for (BoardSwitches.Preset preset : new BoardSwitches.Preset[] { BoardSwitches.Preset.LOW, BoardSwitches.Preset.MEDIUM,
              BoardSwitches.Preset.HIGH }) {
            assertEquals(preset, BoardSwitches.of(preset).preset());
        }
        BoardSwitches medium = BoardSwitches.of(BoardSwitches.Preset.MEDIUM);
        assertEquals(BoardSwitches.Preset.CUSTOM, medium.with(BoardSwitch.MEADOW_SHARE, .65f).preset());
        assertEquals(BoardSwitches.Preset.MEDIUM, medium.with(BoardSwitch.MEADOW_SHARE, .65f)
              .with(BoardSwitch.MEADOW_SHARE, .6f).preset(), "back to Medium's value is Medium again");
    }
}
