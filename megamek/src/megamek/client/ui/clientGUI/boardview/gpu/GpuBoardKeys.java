/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.HashMap;
import java.util.Map;

import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Host;
import megamek.client.ui.widgets.Keys;

/** Board key routing on the window thread. Only the client controller dispatches phase commands. */
final class GpuBoardKeys {
    private record Press(int code, int modifiers) { }

    private final BoardCamera camera;
    private final Map<Integer, Press> forwarded = new HashMap<>();
    final Map<Integer, KeyCommandBind> held = new HashMap<>();

    GpuBoardKeys(BoardCamera camera) { this.camera = camera; }

    static int awtKey(int key) {
        boolean numLock = true;
        if (key >= Keys.NUMPAD_0 && key <= Keys.NUMPAD_DOT) {
            try {
                numLock = Toolkit.getDefaultToolkit().getLockingKeyState(KeyEvent.VK_NUM_LOCK);
            } catch (UnsupportedOperationException ignored) {
                // Some window systems do not expose lock state; keep the numeric keypad usable there.
            }
        }
        return awtKey(key, numLock);
    }

    static int awtKey(int key, boolean numLock) {
        if (!numLock) {
            int navigation = switch (key) {
                case Keys.NUMPAD_0 -> KeyEvent.VK_INSERT;
                case Keys.NUMPAD_1 -> KeyEvent.VK_END;
                case Keys.NUMPAD_2 -> KeyEvent.VK_KP_DOWN;
                case Keys.NUMPAD_3 -> KeyEvent.VK_PAGE_DOWN;
                case Keys.NUMPAD_4 -> KeyEvent.VK_KP_LEFT;
                case Keys.NUMPAD_5 -> KeyEvent.VK_CLEAR;
                case Keys.NUMPAD_6 -> KeyEvent.VK_KP_RIGHT;
                case Keys.NUMPAD_7 -> KeyEvent.VK_HOME;
                case Keys.NUMPAD_8 -> KeyEvent.VK_KP_UP;
                case Keys.NUMPAD_9 -> KeyEvent.VK_PAGE_UP;
                case Keys.NUMPAD_DOT -> KeyEvent.VK_DELETE;
                default -> KeyEvent.VK_UNDEFINED;
            };
            if (navigation != KeyEvent.VK_UNDEFINED) {
                return navigation;
            }
        }
        if (key >= Keys.A && key <= Keys.Z) {
            return KeyEvent.VK_A + key - Keys.A;
        }
        if (key >= Keys.NUM_0 && key <= Keys.NUM_9) {
            return KeyEvent.VK_0 + key - Keys.NUM_0;
        }
        if (key >= Keys.F1 && key <= Keys.F12) {
            return KeyEvent.VK_F1 + key - Keys.F1;
        }
        if (key >= Keys.F13 && key <= Keys.F24) {
            return KeyEvent.VK_F13 + key - Keys.F13;
        }
        if (key >= Keys.NUMPAD_0 && key <= Keys.NUMPAD_9) {
            return KeyEvent.VK_NUMPAD0 + key - Keys.NUMPAD_0;
        }
        return switch (key) {
            case Keys.UP -> KeyEvent.VK_UP;
            case Keys.DOWN -> KeyEvent.VK_DOWN;
            case Keys.LEFT -> KeyEvent.VK_LEFT;
            case Keys.RIGHT -> KeyEvent.VK_RIGHT;
            case Keys.ENTER, Keys.NUMPAD_ENTER -> KeyEvent.VK_ENTER;
            case Keys.TAB -> KeyEvent.VK_TAB;
            case Keys.ESCAPE -> KeyEvent.VK_ESCAPE;
            case Keys.SPACE -> KeyEvent.VK_SPACE;
            case Keys.BACKSPACE -> KeyEvent.VK_BACK_SPACE;
            case Keys.FORWARD_DEL -> KeyEvent.VK_DELETE;
            case Keys.INSERT -> KeyEvent.VK_INSERT;
            case Keys.HOME -> KeyEvent.VK_HOME;
            case Keys.END -> KeyEvent.VK_END;
            case Keys.PAGE_UP -> KeyEvent.VK_PAGE_UP;
            case Keys.PAGE_DOWN -> KeyEvent.VK_PAGE_DOWN;
            case Keys.MINUS -> KeyEvent.VK_MINUS;
            case Keys.EQUALS, Keys.NUMPAD_EQUALS -> KeyEvent.VK_EQUALS;
            case Keys.COMMA -> KeyEvent.VK_COMMA;
            case Keys.PERIOD -> KeyEvent.VK_PERIOD;
            case Keys.SLASH -> KeyEvent.VK_SLASH;
            case Keys.BACKSLASH -> KeyEvent.VK_BACK_SLASH;
            case Keys.SEMICOLON -> KeyEvent.VK_SEMICOLON;
            case Keys.APOSTROPHE -> KeyEvent.VK_QUOTE;
            case Keys.GRAVE -> KeyEvent.VK_BACK_QUOTE;
            case Keys.LEFT_BRACKET -> KeyEvent.VK_OPEN_BRACKET;
            case Keys.RIGHT_BRACKET -> KeyEvent.VK_CLOSE_BRACKET;
            case Keys.PLUS -> KeyEvent.VK_PLUS;
            case Keys.NUMPAD_ADD -> KeyEvent.VK_ADD;
            case Keys.NUMPAD_SUBTRACT -> KeyEvent.VK_SUBTRACT;
            case Keys.NUMPAD_MULTIPLY -> KeyEvent.VK_MULTIPLY;
            case Keys.NUMPAD_DIVIDE -> KeyEvent.VK_DIVIDE;
            case Keys.NUMPAD_DOT -> KeyEvent.VK_DECIMAL;
            case Keys.NUMPAD_COMMA -> KeyEvent.VK_SEPARATOR;
            case Keys.SHIFT_LEFT, Keys.SHIFT_RIGHT -> KeyEvent.VK_SHIFT;
            case Keys.CONTROL_LEFT, Keys.CONTROL_RIGHT -> KeyEvent.VK_CONTROL;
            case Keys.ALT_LEFT, Keys.ALT_RIGHT -> KeyEvent.VK_ALT;
            case Keys.SYM -> KeyEvent.VK_META;
            case Keys.CAPS_LOCK -> KeyEvent.VK_CAPS_LOCK;
            case Keys.NUM_LOCK -> KeyEvent.VK_NUM_LOCK;
            case Keys.SCROLL_LOCK -> KeyEvent.VK_SCROLL_LOCK;
            case Keys.PAUSE -> KeyEvent.VK_PAUSE;
            case Keys.PRINT_SCREEN -> KeyEvent.VK_PRINTSCREEN;
            case Keys.MENU -> KeyEvent.VK_CONTEXT_MENU;
            default -> KeyEvent.VK_UNDEFINED;
        };
    }

    /**
     * The fullscreen switch: Alt+Enter (either Alt, Enter or numpad Enter) everywhere, and the platform's own key, which
     * no default bind uses: Control+Command+F on macOS, whose F11 shows the desktop, and F11 elsewhere.
     */
    static boolean isFullscreenSwitch(int key, int modifiers, boolean mac) {
        return switch (key) {
            case Keys.ENTER, Keys.NUMPAD_ENTER -> (modifiers & InputEvent.ALT_DOWN_MASK) != 0;
            case Keys.F -> mac && modifiers == (InputEvent.CTRL_DOWN_MASK | InputEvent.META_DOWN_MASK);
            case Keys.F11 -> !mac && modifiers == 0;
            default -> false;
        };
    }

    /** The modifier keys held in the window of either renderer, as AWT's masks. */
    static int modifiers() {
        Host window = GpuHost.host();
        if (window == null) { return 0; }
        int result = 0;
        if (window.keyPressed(Keys.SHIFT_LEFT) || window.keyPressed(Keys.SHIFT_RIGHT)) {
            result |= InputEvent.SHIFT_DOWN_MASK;
        }
        if (window.keyPressed(Keys.CONTROL_LEFT) || window.keyPressed(Keys.CONTROL_RIGHT)) {
            result |= InputEvent.CTRL_DOWN_MASK;
        }
        if (window.keyPressed(Keys.ALT_LEFT) || window.keyPressed(Keys.ALT_RIGHT)) {
            result |= InputEvent.ALT_DOWN_MASK;
        }
        if (window.keyPressed(Keys.SYM)) {
            result |= InputEvent.META_DOWN_MASK;
        }
        return result;
    }

    boolean down(int key, int modifiers, BoardSource source, BoardScene scene, GpuBoardHud ui,
          boolean cameraOnly, boolean reloading) {
        if (forwarded.containsKey(key) || held.containsKey(key)) { return true; }
        int awt = awtKey(key);
        var captured = source.uiPreferences().binds();
        // Shift accelerates camera movement before Shift+A/D can turn or twist a unit.
        int mask = modifiers;
        if (modifiers == InputEvent.SHIFT_DOWN_MASK
              && GpuHud.binds(captured, awt, 0).stream().anyMatch(BoardCameraControls::held)) {
            mask = 0;
        }
        if (!cameraOnly && ui.keyDown(key, awt, mask)) { return true; }
        if (reloading) { return true; }
        var binds = GpuHud.binds(captured, awt, mask);
        // Window scale belongs to the native HUD.
        if (binds.contains(KeyCommandBind.INC_GUI_SCALE) || binds.contains(KeyCommandBind.DEC_GUI_SCALE)) {
            return true;
        }
        for (var command : binds) {
            if (cameraCommand(key, command, scene, ui)) { return true; }
        }
        if (cameraOnly) { return true; }
        if (awt == KeyEvent.VK_UNDEFINED) { return false; }
        forwarded.put(key, new Press(awt, modifiers));
        source.key(awt, true, modifiers);
        return true;
    }

    boolean up(int key, BoardSource source, GpuBoardHud ui) {
        boolean handled = ui.keyUp(key, awtKey(key));
        if (held.remove(key) != null) { return true; }
        // A modifier or focus may have changed since the press. End the original command.
        Press press = forwarded.remove(key);
        if (press == null) { return handled; }
        source.key(press.code(), false, press.modifiers());
        return true;
    }

    void clear() {
        held.clear();
        forwarded.clear();
    }

    void cancel(BoardSource source) {
        held.clear();
        if (!forwarded.isEmpty()) {
            forwarded.clear();
            source.stopKeys();
        }
    }

    boolean cameraCommand(int key, KeyCommandBind command, BoardScene scene, GpuBoardHud ui) {
        if (BoardCameraControls.held(command)) {
            held.put(key, command);
            return true;
        }
        switch (command) {
            case TOGGLE_ISO -> camera.setTactical(!camera.tactical(), scene);
            case ZOOM_IN -> camera.zoom(1 / BoardCameraControls.ZOOM_STEP);
            case ZOOM_OUT -> camera.zoom(BoardCameraControls.ZOOM_STEP);
            case CAMERA_RESET -> { if (scene != null) { camera.reset(scene); } }
            case ZOOM_OVERVIEW_TOGGLE -> { if (scene != null) { camera.toggleOverview(scene); } }
            case CAMERA_FIT_BOARD -> {
                if (scene == null) { return true; }
                if (ui == null) { camera.fit(scene); }
                else { camera.fit(scene, ui.framingLeft(), ui.framingWidth(), ui.framingBottom(), ui.framingTop()); }
            }
            default -> { return false; }
        }
        return true;
    }
}
