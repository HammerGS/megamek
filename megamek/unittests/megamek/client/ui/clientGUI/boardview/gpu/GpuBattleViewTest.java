/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.Input;
import megamek.client.ui.widgets.Keys;
import org.junit.jupiter.api.Test;

class GpuBattleViewTest {
    /**
     * Alt+Enter is the window's fullscreen switch and never an Enter: its press, the newline the window types for it
     * and its repeats, and its release reach neither the HUD nor the game's bindings. A plain Enter still does.
     */
    @Test
    void altEnterSwitchesFullscreenWithoutReachingTheHudOrTheGame() {
        Input original = Gdx.input;
        Graphics graphics = Gdx.graphics;
        // The test sets libGDX's input and graphics: an ended application of an earlier test may have left its
        // graphics there, whose closed window the switch itself would act on.
        Gdx.input = mock(Input.class);
        Gdx.graphics = mock(Graphics.class);
        try {
            var keys = new GpuBattleView(null).fullscreenKey;
            assertFalse(keys.keyDown(Keys.ENTER), "A plain Enter goes on to the HUD and the game");
            assertFalse(keys.keyTyped('\n'));
            assertFalse(keys.keyUp(Keys.ENTER));
            when(Gdx.input.isKeyPressed(Keys.ALT_RIGHT)).thenReturn(true);
            for (int enter : new int[] { Keys.ENTER, Keys.NUMPAD_ENTER }) {
                assertTrue(keys.keyDown(enter), "Either Alt with either Enter is the switch");
                assertTrue(keys.keyTyped('\n'), "The newline typed for the press");
                assertTrue(keys.keyTyped('\n'), "and for each repeat");
                assertFalse(keys.keyTyped('a'), "Other characters pass");
                assertTrue(keys.keyUp(enter), "Its release");
                assertFalse(keys.keyTyped('\n'), "After the release Enter types again");
            }
            // The window may never deliver the release (focus lost): the next plain Enter is the game's again.
            assertTrue(keys.keyDown(Keys.ENTER));
            when(Gdx.input.isKeyPressed(Keys.ALT_RIGHT)).thenReturn(false);
            assertFalse(keys.keyDown(Keys.ENTER));
            assertFalse(keys.keyTyped('\n'));
            assertFalse(keys.keyUp(Keys.ENTER));
        } finally {
            Gdx.input = original;
            Gdx.graphics = graphics;
        }
    }

    @Test
    void pausingBeforeAMapIsAttachedDoesNotCrash() {
        var view = new GpuBattleView(null);
        assertDoesNotThrow(view::pause, "Closing the window during loading must not ask the absent map's editor");
    }
}
