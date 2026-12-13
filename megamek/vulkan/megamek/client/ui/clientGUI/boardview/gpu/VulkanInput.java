/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.awt.event.InputEvent;
import java.util.ArrayDeque;
import java.util.EnumSet;

import megamek.client.ui.gdx.DisplayScale;
import megamek.client.ui.util.KeyCommandBind;
import org.lwjgl.system.Callback;
import org.megamek.render.vulkan.VulkanWindow;

/** GLFW gestures for the standalone board. The board camera owns the pose, framing and motion. */
final class VulkanInput implements AutoCloseable {
    private final long window;
    private final BoardCamera camera;
    private BoardScene.Unit named;
    private final EnumSet<KeyCommandBind> held = EnumSet.noneOf(KeyCommandBind.class);
    private final ArrayDeque<Integer> presses = new ArrayDeque<>();
    private final Viewport viewport = new Viewport();
    private final double[] x = new double[1], y = new double[1];
    private int button = -1;
    private boolean dragged, orbiting, clicked;
    private double previous, lastX, lastY, panX, panY, orbitX, orbitY, wheel, clickX, clickY;

    /** Size the first camera from the window's framebuffer before terrain detail is chosen. */
    static void prepareCamera(VulkanWindow window, BoardScene scene, BoardCamera camera) {
        new Viewport().resize(window.handle(), window.width(), window.height(), scene, camera);
    }

    /** GLFW reports cursor positions in window coordinates, but the camera works in framebuffer pixels. */
    private static final class Viewport {
        private final int[] width = new int[1], height = new int[1];
        private final float[] dpiX = new float[1], dpiY = new float[1];
        private float sx, sy, scale, logicalScale = 1;

        boolean resize(long window, int framebufferWidth, int framebufferHeight, BoardScene scene, BoardCamera camera) {
            glfwGetWindowSize(window, width, height);
            if (framebufferWidth <= 0 || framebufferHeight <= 0 || width[0] <= 0 || height[0] <= 0) { return false; }
            sx = (float) framebufferWidth / width[0];
            sy = (float) framebufferHeight / height[0];
            glfwGetWindowContentScale(window, dpiX, dpiY);
            logicalScale = DisplayScale.calculate(width[0], height[0], Math.max(dpiX[0], dpiY[0]), sx, 1);
            if (scale != sx * logicalScale || camera.camera.viewportWidth != framebufferWidth
                  || camera.camera.viewportHeight != framebufferHeight) {
                scale = sx * logicalScale;
                camera.resize(framebufferWidth, framebufferHeight, scene, scale);
            }
            return true;
        }
    }

    VulkanInput(long window, BoardCamera camera) {
        this.window = window;
        this.camera = camera;
        previous = glfwGetTime();
        try {
            glfwSetMouseButtonCallback(window, this::button);
            glfwSetCursorPosCallback(window, (handle, x, y) -> drag(x, y));
            glfwSetScrollCallback(window, (handle, horizontal, vertical) -> wheel -= vertical);
            glfwSetKeyCallback(window, this::key);
            glfwSetWindowFocusCallback(window, (handle, focused) -> {
                if (!focused) {
                    release();
                    held.clear();
                    presses.clear();
                    clicked = false;
                    panX = panY = orbitX = orbitY = wheel = 0;
                }
            });
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void button(long window, int pressed, int action, int mods) {
        // GLFW and BoardCameraControls both use 0, 1, 2 for left, right and middle.
        if (action == GLFW_PRESS && button == -1
              && (pressed == GLFW_MOUSE_BUTTON_LEFT || BoardCameraControls.cameraButton(pressed))) {
            glfwGetCursorPos(window, x, y);
            lastX = x[0];
            lastY = y[0];
            button = pressed;
            orbiting = BoardCameraControls.orbits(pressed, (mods & GLFW_MOD_SHIFT) != 0 ? InputEvent.SHIFT_DOWN_MASK : 0);
        } else if (action == GLFW_RELEASE && pressed == button) {
            if (!dragged && button == GLFW_MOUSE_BUTTON_LEFT) {
                glfwGetCursorPos(window, x, y);
                clickX = x[0];
                clickY = y[0];
                clicked = true;
            }
            release();
        }
    }

    private void drag(double x, double y) {
        if (button == -1) { return; }
        double dx = x - lastX, dy = y - lastY;
        if (!dragged && Math.abs(dx) + Math.abs(dy) < BoardCameraControls.DRAG_THRESHOLD * viewport.logicalScale) {
            return;
        }
        boolean capture = !dragged && orbiting;
        dragged = true;
        lastX = x;
        lastY = y;
        if (orbiting) {
            orbitX += dx;
            orbitY += dy;
            if (capture) { glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_DISABLED); }
        } else if (BoardCameraControls.cameraButton(button)) {
            panX += dx;
            panY += dy;
        }
    }

    private void release() {
        button = -1;
        if (dragged && orbiting) { glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_NORMAL); }
        dragged = orbiting = false;
    }

    private void key(long window, int key, int scan, int action, int mods) {
        if (action == GLFW_REPEAT) { return; }
        var command = switch (key) {
            case GLFW_KEY_W -> KeyCommandBind.SCROLL_NORTH;
            case GLFW_KEY_S -> KeyCommandBind.SCROLL_SOUTH;
            case GLFW_KEY_A -> KeyCommandBind.SCROLL_WEST;
            case GLFW_KEY_D -> KeyCommandBind.SCROLL_EAST;
            case GLFW_KEY_Q -> KeyCommandBind.CAMERA_ROTATE_LEFT;
            case GLFW_KEY_E -> KeyCommandBind.CAMERA_ROTATE_RIGHT;
            case GLFW_KEY_PAGE_UP -> KeyCommandBind.CAMERA_TILT_UP;
            case GLFW_KEY_PAGE_DOWN -> KeyCommandBind.CAMERA_TILT_DOWN;
            default -> null;
        };
        if (action == GLFW_RELEASE) {
            if (command != null) { held.remove(command); }
        } else if (key == GLFW_KEY_ESCAPE) {
            glfwSetWindowShouldClose(window, true);
        } else if ((mods & (GLFW_MOD_CONTROL | GLFW_MOD_ALT | GLFW_MOD_SUPER)) == 0) {
            if (command != null) {
                held.add(command);
            } else {
                presses.add(key);
            }
        }
    }

    /**
     * Apply input in framebuffer pixels and return the camera's elapsed time for the board animation clock.
     * Picks use a top-left origin and zoom uses bottom-left.
     */
    float update(int framebufferWidth, int framebufferHeight, VulkanBoardRenderer board) {
        var scene = board.scene();
        if (!viewport.resize(window, framebufferWidth, framebufferHeight, scene, camera)) { return 0; }
        float sx = viewport.sx, sy = viewport.sy, scale = viewport.scale;
        double now = glfwGetTime();
        float elapsed = (float) Math.min(now - previous, .1);
        previous = now;
        camera.advance(elapsed);
        while (!presses.isEmpty()) {
            switch (presses.remove()) {
                case GLFW_KEY_HOME -> camera.reset(scene);
                case GLFW_KEY_END -> camera.fit(scene);
                case GLFW_KEY_Z -> camera.toggleOverview(scene);
                case GLFW_KEY_T -> {
                    board.eid(false);
                    camera.setTactical(!camera.tactical(), scene);
                }
                case GLFW_KEY_F -> board.eid(!board.eid());
                case GLFW_KEY_P -> camera.setFirstPerson(!camera.firstPerson());
                case GLFW_KEY_I -> {
                    camera.setTactical(false, scene);
                    camera.setIsometric(true);
                }
                case GLFW_KEY_EQUAL, GLFW_KEY_KP_ADD -> camera.zoom(1 / GpuBattleView.ZOOM_STEP);
                case GLFW_KEY_MINUS, GLFW_KEY_KP_SUBTRACT -> camera.zoom(GpuBattleView.ZOOM_STEP);
            }
        }
        if (!held.isEmpty()) {
            boolean shift = glfwGetKey(window, GLFW_KEY_LEFT_SHIFT) == GLFW_PRESS
                  || glfwGetKey(window, GLFW_KEY_RIGHT_SHIFT) == GLFW_PRESS;
            float speed = BoardCameraControls.speed(shift ? InputEvent.SHIFT_DOWN_MASK : 0);
            if (camera.firstPerson()) {
                BoardCameraControls.fly(camera, held, elapsed, speed);
            } else {
                BoardCameraControls.move(camera, held, elapsed * speed, sx, sy);
            }
        }
        if (panX != 0 || panY != 0) {
            BoardCameraControls.drag(camera, false, (float) (panX * sx), (float) (panY * sy), scale);
            panX = panY = 0;
        }
        if (orbitX != 0 || orbitY != 0) {
            BoardCameraControls.drag(camera, true, (float) (orbitX * sx), (float) (orbitY * sy), scale);
            orbitX = orbitY = 0;
        }
        if (wheel != 0) {
            float factor = GpuBattleView.wheelZoom((float) wheel);
            if (dragged && orbiting) {
                camera.zoom(factor);
            } else {
                glfwGetCursorPos(window, x, y);
                camera.zoomAt(factor, (float) (x[0] * sx), framebufferHeight - (float) (y[0] * sy));
            }
            wheel = 0;
        }
        return elapsed;
    }

    void clearPick(VulkanWindow host) {
        clicked = false;
        release();
        presses.clear();
        panX = panY = orbitX = orbitY = wheel = 0;
        previous = glfwGetTime();
        named = null;
        host.title("MegaMek");
    }

    /** Resolve input only after recording this publication's poses, including any concealments. */
    void pick(VulkanWindow host, VulkanBoardRenderer board) {
        if (named != null && !board.scene().units().contains(named)) {
            named = null;
            host.title("MegaMek");
        }
        if (!clicked) { return; }
        clicked = false;
        if (clickX < 0 || clickX >= viewport.width[0] || clickY < 0 || clickY >= viewport.height[0]) { return; }
        int x = (int) (clickX * viewport.sx), y = (int) (clickY * viewport.sy);
        named = board.pickUnit(x, y, host.width(), host.height());
        if (named != null) {
            host.title("MegaMek - " + named.name());
        } else {
            var hit = board.pick(x, y, host.width(), host.height());
            host.title(hit == null ? "MegaMek" : "MegaMek - " + hit.coords().getBoardNum());
        }
    }

    private static void free(Callback callback) {
        if (callback != null) { callback.free(); }
    }

    @Override
    public void close() {
        release();
        free(glfwSetWindowFocusCallback(window, null));
        free(glfwSetKeyCallback(window, null));
        free(glfwSetScrollCallback(window, null));
        free(glfwSetCursorPosCallback(window, null));
        free(glfwSetMouseButtonCallback(window, null));
    }
}
