/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static java.awt.event.InputEvent.CTRL_DOWN_MASK;
import static java.awt.event.InputEvent.SHIFT_DOWN_MASK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Keys;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The board's key routing: the HUD has the first say, held camera commands follow the captured binds, and what
 * neither takes reaches MegaMek once, with the modifiers of its press.
 */
class GpuBoardKeysTest {
    private final BoardSource source = mock(BoardSource.class);
    private final GpuBoardHud hud = mock(GpuBoardHud.class);
    private final GpuBoardKeys keys = new GpuBoardKeys(new BoardCamera());

    @BeforeAll
    static void loadMathNatives() {
        GdxNativesLoader.load();
    }

    private void binds(BoardSource.UiPreferences preferences) {
        when(source.uiPreferences()).thenReturn(preferences);
    }

    private void press(int key, int modifiers) {
        keys.down(key, modifiers, source, null, hud, false, false);
    }

    @Test
    void anUnboundKeyReachesMegaMekOnceWithTheModifiersOfItsPress() {
        binds(GpuHudFixtures.preferences());
        // Ctrl comes up before W does: the release still carries it, and the auto-repeat is not sent again.
        press(Keys.W, CTRL_DOWN_MASK);
        press(Keys.W, CTRL_DOWN_MASK);
        keys.up(Keys.W, source, hud);
        verify(source, times(1)).key(KeyEvent.VK_W, true, CTRL_DOWN_MASK);
        verify(source, times(1)).key(KeyEvent.VK_W, false, CTRL_DOWN_MASK);

        // A bare modifier has no bind either.
        press(Keys.SHIFT_LEFT, SHIFT_DOWN_MASK);
        keys.up(Keys.SHIFT_LEFT, source, hud);
        verify(source).key(KeyEvent.VK_SHIFT, true, SHIFT_DOWN_MASK);
        verify(source).key(KeyEvent.VK_SHIFT, false, SHIFT_DOWN_MASK);
    }

    @Test
    void heldCameraKeysFollowTheCapturedBindsAndShiftOnlyBoostsThem() {
        binds(GpuHudFixtures.preferences());
        press(Keys.W, 0);
        assertEquals(KeyCommandBind.SCROLL_NORTH, keys.held.get(Keys.W));
        keys.up(Keys.W, source, hud);
        assertTrue(keys.held.isEmpty());
        // Shift+W is still the scroll key, so the HUD is asked about W alone and not about a Shift chord.
        press(Keys.W, SHIFT_DOWN_MASK);
        assertEquals(KeyCommandBind.SCROLL_NORTH, keys.held.get(Keys.W));
        verify(hud, times(2)).keyDown(Keys.W, KeyEvent.VK_W, 0);
        keys.up(Keys.W, source, hud);

        // Scrolling north moves to I: I scrolls and W goes to MegaMek like any other key.
        binds(rebound(Map.of(KeyCommandBind.SCROLL_NORTH, KeyEvent.VK_I)));
        press(Keys.I, 0);
        assertEquals(KeyCommandBind.SCROLL_NORTH, keys.held.get(Keys.I));
        press(Keys.W, 0);
        assertEquals(1, keys.held.size());
        verify(source).key(KeyEvent.VK_W, true, 0);
        verify(source, never()).key(KeyEvent.VK_I, true, 0);
    }

    @Test
    void theHudTakesAKeyBeforeTheCameraAndMegaMekUnlessOnlyTheCameraListens() {
        binds(GpuHudFixtures.preferences());
        when(hud.keyDown(anyInt(), anyInt(), anyInt())).thenReturn(true);
        press(Keys.W, 0);
        press(Keys.F, 0);
        assertTrue(keys.held.isEmpty());
        verify(source, never()).key(anyInt(), anyBoolean(), anyInt());

        // While only the camera listens, the HUD is not asked and nothing is forwarded.
        keys.down(Keys.W, 0, source, null, hud, true, false);
        keys.down(Keys.F, 0, source, null, hud, true, false);
        assertEquals(KeyCommandBind.SCROLL_NORTH, keys.held.get(Keys.W));
        verify(hud, times(2)).keyDown(anyInt(), anyInt(), anyInt());
        verify(source, never()).key(anyInt(), anyBoolean(), anyInt());
    }

    @Test
    void losingTheFocusEndsEveryHeldAndForwardedKey() {
        binds(GpuHudFixtures.preferences());
        press(Keys.W, 0);
        press(Keys.F, CTRL_DOWN_MASK);
        keys.cancel(source);
        assertTrue(keys.held.isEmpty());
        verify(source).stopKeys();
        // The keys come up after the focus is back: nothing is left to release.
        keys.up(Keys.F, source, hud);
        verify(source, never()).key(KeyEvent.VK_F, false, CTRL_DOWN_MASK);
    }

    /** MegaMek's default binds with {@code moved} on new keys without modifiers, as Swing captures them. */
    private static BoardSource.UiPreferences rebound(Map<KeyCommandBind, Integer> moved) {
        BoardSource.UiPreferences defaults = GpuHudFixtures.preferences();
        List<BoardSource.Bind> binds = defaults.binds().stream().map(bind -> moved.containsKey(bind.command())
              ? new BoardSource.Bind(bind.command(), moved.get(bind.command()), 0, bind.text()) : bind).toList();
        return GpuHudFixtures.with(defaults, Map.of("binds", binds));
    }

    /** The fullscreen switch takes its keys ahead of the game's bindings, so no default bind on any platform uses one. */
    @Test
    void noDefaultBindUsesAFullscreenKey() {
        int[] masks = { InputEvent.SHIFT_DOWN_MASK, InputEvent.CTRL_DOWN_MASK, InputEvent.ALT_DOWN_MASK,
              InputEvent.META_DOWN_MASK };
        for (boolean mac : new boolean[] { false, true }) {
            for (int key = 0; key <= Keys.MAX_KEYCODE; key++) {
                for (int combination = 0; combination < 1 << masks.length; combination++) {
                    int modifiers = 0;
                    for (int bit = 0; bit < masks.length; bit++) {
                        if ((combination & 1 << bit) != 0) { modifiers |= masks[bit]; }
                    }
                    if (!GpuBoardKeys.isFullscreenSwitch(key, modifiers, mac)) { continue; }
                    for (KeyCommandBind bind : KeyCommandBind.values()) {
                        assertFalse(KeyCommandBind.matches(bind.keyDefault, bind.modifiersDefault,
                              GpuBoardKeys.awtKey(key, true), modifiers), bind.cmd + " uses a fullscreen key");
                    }
                }
            }
        }
    }
}
