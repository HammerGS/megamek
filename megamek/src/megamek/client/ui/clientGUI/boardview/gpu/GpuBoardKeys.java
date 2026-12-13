/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.HashMap;
import java.util.Map;

import megamek.client.ui.util.KeyCommandBind;

/** Board key routing on the window thread. Only the client controller dispatches phase commands. */
final class GpuBoardKeys {
    private record Press(int code, int modifiers) { }

    private final BoardCamera camera;
    private final Map<Integer, Press> forwarded = new HashMap<>();
    final Map<Integer, KeyCommandBind> held = new HashMap<>();

    GpuBoardKeys(BoardCamera camera) { this.camera = camera; }

    boolean down(int key, int modifiers, BoardSource source, BoardScene scene, GpuBoardHud ui,
          boolean cameraOnly, boolean reloading) {
        if (forwarded.containsKey(key) || held.containsKey(key)) { return true; }
        int awt = GpuBattleView.awtKey(key);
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
        boolean handled = ui.keyUp(key, GpuBattleView.awtKey(key));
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
            case ZOOM_IN -> camera.zoom(1 / GpuBattleView.ZOOM_STEP);
            case ZOOM_OUT -> camera.zoom(GpuBattleView.ZOOM_STEP);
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
