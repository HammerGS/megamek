/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.event.InputEvent;

import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Buttons;

/** Camera gestures and held movement shared by the game board and embedded previews. */
final class BoardCameraControls {
    static final float PAN_PIXELS_PER_SECOND = 750;
    static final float TILT_DEGREES_PER_SECOND = 60;
    static final float SPEED_BOOST = 4;
    static final float DRAG_THRESHOLD = 6;
    static final float ORBIT_DEGREES = .3f;
    /** The zoom factor of one ZOOM_IN or ZOOM_OUT bind; the Menu's View zoom items use it as well. */
    static final float ZOOM_STEP = 1.2f;
    private static final float ROTATE_DEGREES_PER_SECOND = 90;
    private static final float FLIGHT_HEXES_PER_SECOND = 1.5f;

    private BoardCameraControls() { }

    static boolean cameraButton(int button) {
        return button == Buttons.RIGHT || button == Buttons.MIDDLE;
    }

    /** Shift at the press swaps right-pan and middle-orbit for the entire gesture. */
    static boolean orbits(int button, int modifiers) {
        return cameraButton(button)
              && (button == Buttons.MIDDLE) != ((modifiers & InputEvent.SHIFT_DOWN_MASK) != 0);
    }

    /** Consume only the click threshold, even when one motion event crosses it by a long way. */
    static float orbitFraction(double dx, double dy, float scale) {
        double travel = Math.abs(dx) + Math.abs(dy);
        float threshold = DRAG_THRESHOLD * scale;
        return travel <= threshold ? 0 : (float) (1 - threshold / travel);
    }

    /** Deltas are in viewport pixels, y down; scale is viewport pixels per layout unit. */
    static void drag(BoardCamera camera, boolean orbit, float dx, float dy, float scale) {
        if (dx == 0 && dy == 0) { return; }
        if (orbit) {
            camera.orbit(dx * ORBIT_DEGREES / scale, dy * ORBIT_DEGREES / scale);
        } else {
            camera.pan(dx, dy);
        }
    }

    static boolean held(KeyCommandBind command) {
        return switch (command) {
            case SCROLL_NORTH, SCROLL_SOUTH, SCROLL_EAST, SCROLL_WEST,
                 CAMERA_ROTATE_LEFT, CAMERA_ROTATE_RIGHT, CAMERA_TILT_UP, CAMERA_TILT_DOWN -> true;
            default -> false;
        };
    }

    static float speed(int modifiers) {
        return (modifiers & InputEvent.SHIFT_DOWN_MASK) != 0 ? SPEED_BOOST : 1;
    }

    /** Combine held axes before normalising movement. Limit stalls before applying the speed boost. */
    static void fly(BoardCamera camera, Iterable<KeyCommandBind> commands, float seconds, float speed) {
        float forward = 0, sideways = 0, vertical = 0, pitch = 0;
        for (KeyCommandBind command : commands) {
            switch (command) {
                case SCROLL_NORTH -> forward += 1;
                case SCROLL_SOUTH -> forward -= 1;
                case SCROLL_EAST -> sideways += 1;
                case SCROLL_WEST -> sideways -= 1;
                case CAMERA_ROTATE_LEFT -> vertical -= 1;
                case CAMERA_ROTATE_RIGHT -> vertical += 1;
                case CAMERA_TILT_UP -> pitch += 1;
                case CAMERA_TILT_DOWN -> pitch -= 1;
                default -> { }
            }
        }
        float elapsed = Math.clamp(seconds, 0, .1f) * speed;
        if (pitch != 0) { camera.look(0, pitch * TILT_DEGREES_PER_SECOND * elapsed); }
        camera.fly(forward, sideways, vertical, BoardGeometry.height() * FLIGHT_HEXES_PER_SECOND * elapsed);
    }

    static void move(BoardCamera camera, Iterable<KeyCommandBind> commands, float elapsed) {
        move(camera, commands, elapsed, 1, 1);
    }

    /** Pan in logical window pixels. Rotation and tilt are angular speeds independent of the framebuffer. */
    static void move(BoardCamera camera, Iterable<KeyCommandBind> commands, float elapsed, float sx, float sy) {
        float dx = PAN_PIXELS_PER_SECOND * elapsed * sx;
        float dy = PAN_PIXELS_PER_SECOND * elapsed * sy;
        float inclination = TILT_DEGREES_PER_SECOND * elapsed;
        float rotation = ROTATE_DEGREES_PER_SECOND * elapsed;
        for (KeyCommandBind command : commands) {
            switch (command) {
                case SCROLL_NORTH -> camera.pan(0, dy);
                case SCROLL_SOUTH -> camera.pan(0, -dy);
                case SCROLL_EAST -> camera.pan(-dx, 0);
                case SCROLL_WEST -> camera.pan(dx, 0);
                case CAMERA_TILT_UP -> camera.tilt(-inclination);
                case CAMERA_TILT_DOWN -> camera.tilt(inclination);
                case CAMERA_ROTATE_LEFT -> camera.orbit(-rotation, 0);
                case CAMERA_ROTATE_RIGHT -> camera.orbit(rotation, 0);
                default -> { }
            }
        }
    }

    /** The camera zoom of {@code notches} of the mouse wheel, on the board and on the minimap. */
    static float wheelZoom(float notches) {
        return (float) Math.pow(1.12, notches);
    }
}
