/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.awt.event.InputEvent;
import java.util.ArrayDeque;
import java.util.EnumSet;

import com.badlogic.gdx.math.collision.Ray;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.util.KeyCommandBind;
import org.lwjgl.system.Callback;
import org.megamek.render.WindowMetrics;
import org.megamek.render.vulkan.VulkanWindow;

/** GLFW gestures for the standalone board. The board camera owns the pose, framing and motion. */
final class VulkanInput implements AutoCloseable {
    private final long window;
    private final BoardCamera camera;
    private BoardScene.Unit named;
    private VulkanPrompt prompt;
    private VulkanTurnStrip turn;
    private WindowMetrics turnSize;
    private int pressedControl, clickedControl;
    private final EnumSet<KeyCommandBind> held = EnumSet.noneOf(KeyCommandBind.class);
    private final ArrayDeque<Integer> presses = new ArrayDeque<>();
    // Keep key commands and translated characters in event order, isolated from camera shortcuts.
    private final ArrayDeque<Runnable> promptEvents = new ArrayDeque<>();
    private float logicalScale = 1, scale;
    private final double[] x = new double[1], y = new double[1];
    private GpuBoardClicks.Pick hover;
    private boolean resetClick;
    private int button = -1;
    private boolean dragged, orbiting, clicked, escape;
    private int pressModifiers, clickModifiers;
    private double previous, lastX, lastY, panX, panY, orbitX, orbitY, wheel, clickX, clickY;

    VulkanInput(long window, BoardCamera camera) {
        this.window = window;
        this.camera = camera;
        previous = glfwGetTime();
        try {
            glfwSetMouseButtonCallback(window, this::button);
            glfwSetCursorPosCallback(window, (handle, x, y) -> drag(x, y));
            glfwSetScrollCallback(window, (handle, horizontal, vertical) -> wheel -= vertical);
            glfwSetKeyCallback(window, this::key);
            glfwSetCharCallback(window, (handle, codepoint) -> {
                var active = prompt;
                if (active != null && active.editing()) {
                    promptEvents.add(() -> active.type(Character.toString(codepoint)));
                }
            });
            glfwSetWindowFocusCallback(window, (handle, focused) -> {
                if (!focused) {
                    release();
                    held.clear();
                    presses.clear();
                    promptEvents.clear();
                    discardClick();
                    escape = false;
                    panX = panY = orbitX = orbitY = wheel = 0;
                }
            });
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void button(long window, int pressed, int action, int mods) {
        if (prompt != null && pressed != GLFW_MOUSE_BUTTON_LEFT) { return; }
        // GLFW and BoardCameraControls both use 0, 1, 2 for left, right and middle.
        if (action == GLFW_PRESS && button == -1
              && (pressed == GLFW_MOUSE_BUTTON_LEFT || BoardCameraControls.cameraButton(pressed))) {
            glfwGetCursorPos(window, x, y);
            lastX = x[0];
            lastY = y[0];
            button = pressed;
            pressModifiers = modifiers(mods);
            pressedControl = control(lastX, lastY);
            orbiting = BoardCameraControls.orbits(pressed, pressModifiers);
        } else if (action == GLFW_RELEASE && pressed == button) {
            if (!dragged && button == GLFW_MOUSE_BUTTON_LEFT) {
                glfwGetCursorPos(window, x, y);
                click(x[0], y[0], pressModifiers);
            }
            release();
        }
    }

    /** Logical window coordinates. Resolve the hit against the frame that actually gets presented. */
    void click(double x, double y, int modifiers) {
        clickedControl = button == GLFW_MOUSE_BUTTON_LEFT ? pressedControl : control(x, y);
        clickX = x;
        clickY = y;
        clicked = true;
        clickModifiers = modifiers;
    }

    VulkanTurnStrip turn() { return turn; }

    void turn(VulkanTurnStrip strip, WindowMetrics size) {
        turn = strip;
        turnSize = size;
    }

    private int control(double x, double y) {
        return turn == null || prompt != null ? VulkanTurnStrip.BOARD : turn.hit(turnSize.pixelX(x), turnSize.pixelY(y));
    }

    private static int modifiers(int mods) {
        int mask = 0;
        if ((mods & GLFW_MOD_SHIFT) != 0) { mask |= InputEvent.SHIFT_DOWN_MASK; }
        if ((mods & GLFW_MOD_CONTROL) != 0) { mask |= InputEvent.CTRL_DOWN_MASK; }
        if ((mods & GLFW_MOD_ALT) != 0) { mask |= InputEvent.ALT_DOWN_MASK; }
        if ((mods & GLFW_MOD_SUPER) != 0) { mask |= InputEvent.META_DOWN_MASK; }
        return mask;
    }

    private void drag(double x, double y) {
        if (button == -1) { return; }
        double dx = x - lastX, dy = y - lastY;
        if (!dragged && Math.abs(dx) + Math.abs(dy) < BoardCameraControls.DRAG_THRESHOLD * logicalScale) {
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
        var active = prompt;
        if (active != null) {
            boolean edit = active.editing() && (key == GLFW_KEY_BACKSPACE || key == GLFW_KEY_DELETE
                  || key == GLFW_KEY_LEFT || key == GLFW_KEY_RIGHT);
            if (action == GLFW_PRESS || action == GLFW_REPEAT && edit) {
                promptEvents.add(() -> active.key(key, mods, window));
            }
            return;
        }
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
            escape = true;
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
    float update(WindowMetrics viewport, float preference, VulkanBoardRenderer board) {
        var scene = board.scene();
        float sx = viewport.ratioX(), sy = viewport.ratioY();
        logicalScale = viewport.uiScale(preference);
        if (scale != sx * logicalScale || camera.camera.viewportWidth != viewport.pixelWidth()
              || camera.camera.viewportHeight != viewport.pixelHeight()) {
            scale = sx * logicalScale;
            camera.resize(viewport.pixelWidth(), viewport.pixelHeight(), scene, scale);
        }
        double now = glfwGetTime();
        float elapsed = (float) Math.min(now - previous, .1);
        previous = now;
        if (prompt != null) { return elapsed; }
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
        if (wheel != 0 && turn != null && !dragged) {
            glfwGetCursorPos(window, x, y);
            if (control(x[0], y[0]) != VulkanTurnStrip.BOARD) { wheel = 0; }
        }
        if (wheel != 0) {
            float factor = GpuBattleView.wheelZoom((float) wheel);
            if (dragged && orbiting) {
                camera.zoom(factor);
            } else {
                glfwGetCursorPos(window, x, y);
                camera.zoomAt(factor, (float) (x[0] * sx), viewport.pixelHeight() - (float) (y[0] * sy));
            }
            wheel = 0;
        }
        return elapsed;
    }

    /** Query only poses actually presented. Moving the camera or replacing units can change a stationary pick. */
    GpuBoardClicks.Pick hover(BoardSource source, WindowMetrics size, VulkanBoardRenderer board, boolean moving) {
        int px = -1, py = -1;
        if (prompt == null && !moving && !dragged && !camera.firstPerson() && glfwGetWindowAttrib(window, GLFW_FOCUSED) == GLFW_TRUE
              && glfwGetWindowAttrib(window, GLFW_HOVERED) == GLFW_TRUE
              && (!(source instanceof GpuBoardSource game) || game.dialog() == null)) {
            glfwGetCursorPos(window, x, y);
            px = size.pixelX(x[0]);
            py = size.pixelY(y[0]);
            if (turn != null && turn.hit(px, py) != VulkanTurnStrip.BOARD) { px = -1; }
        }
        var next = px < 0 || py < 0 ? GpuBoardClicks.Pick.NONE : board.selection(px, py, size.pixelWidth(), size.pixelHeight());
        if (!next.equals(hover)) {
            hover = next;
            source.setHover(hover.coords(), hover.pointedZ());
        }
        return hover;
    }

    GpuBoardClicks.Pick hovered() { return hover == null || prompt != null ? GpuBoardClicks.Pick.NONE : hover; }

    void discardClick() {
        clicked = false;
        resetClick = true;
    }

    void prompt(VulkanWindow host, VulkanPrompt next) {
        if (next == prompt) { return; }
        clearPick(host);
        prompt = next;
    }

    void clearPick(VulkanWindow host) {
        hover = null;
        discardClick();
        escape = false;
        release();
        held.clear();
        presses.clear();
        promptEvents.clear();
        panX = panY = orbitX = orbitY = wheel = 0;
        previous = glfwGetTime();
        if (named != null) {
            named = null;
            host.title("MegaMek");
        }
    }

    /** Resolve input only after recording this publication's poses, including any concealments. */
    void pick(VulkanWindow host, VulkanBoardRenderer board, BoardSource source, BoardSource.Frame frame,
          GpuBoardClicks clicks) {
        if ((resetClick || escape) && clicks != null) { clicks.cancelClick(); }
        resetClick = false;
        if (prompt != null) {
            while (!promptEvents.isEmpty()) { promptEvents.remove().run(); }
            if (wheel != 0) { prompt.scroll((int) Math.copySign(Math.ceil(Math.abs(wheel) * 3), wheel)); }
            if (clicked) { prompt.click(host.metrics().pixelX(clickX), host.metrics().pixelY(clickY)); }
            wheel = 0;
            clicked = false;
            return;
        }
        if (source instanceof GpuBoardSource game && game.dialog() != null) {
            clearPick(host);
            return;
        }
        if (escape) {
            clicked = escape = false;
            if (frame != null && frame.panels().los().open()) {
                source.changeRuler(frame.boardGeneration(), RulerModel::clear);
            } else if (turn == null || !turn.dock().cancel()) {
                glfwSetWindowShouldClose(window, true);
            }
            return;
        }
        if (board == null) { return; }
        if (named != null && !board.scene().units().contains(named)) {
            named = null;
            host.title("MegaMek");
        }
        if (!clicked) { return; }
        clicked = false;
        int x = host.metrics().pixelX(clickX), y = host.metrics().pixelY(clickY);
        if (x < 0 || y < 0 || turn != null && turn.click(clickedControl, x, y)) {
            if (clicks != null) { clicks.cancelClick(); }
            return;
        }
        named = board.pickUnit(x, y, host.width(), host.height());
        if (frame != null && route(source, clicks, frame, board, named, clickModifiers,
              VulkanCamera.ray(camera, x, y, host.width(), host.height()))) {
            named = null;
            host.title("MegaMek");
            return;
        }
        if (named != null) {
            host.title("MegaMek - " + named.name());
        } else {
            var hit = board.pick(x, y, host.width(), host.height());
            host.title(hit == null ? "MegaMek" : "MegaMek - " + hit.coords().getBoardNum());
        }
    }

    /** Ruler points take precedence over phase commands. A unit supplies its own height. */
    static boolean route(BoardSource source, GpuBoardClicks clicks, BoardSource.Frame frame, VulkanBoardRenderer board,
          BoardScene.Unit unit, int modifiers, Ray ray) {
        int gesture = GpuBoardClicks.clickModifiers(frame, modifiers);
        boolean measure = GpuBoardSource.isMeasurement(gesture);
        if (!measure && clicks == null) { return false; }
        if (source instanceof GpuBoardSource game && game.dialog() != null) {
            if (clicks != null) { clicks.cancelClick(); }
            return true;
        }
        var pick = board.selection(ray, unit);
        if (clicks != null && (measure || pick.coords() == null)) { clicks.cancelClick(); }
        if (pick.coords() == null) { return measure; }
        if (measure) {
            source.measure(pick.coords(), gesture, pick.pointedZ());
        } else {
            clicks.primary(frame.withScene(board.scene()), pick.coords(), pick.entityId(), modifiers, pick.pointedZ());
        }
        return measure;
    }

    private static void free(Callback callback) {
        if (callback != null) { callback.free(); }
    }

    @Override
    public void close() {
        release();
        free(glfwSetWindowFocusCallback(window, null));
        free(glfwSetCharCallback(window, null));
        free(glfwSetKeyCallback(window, null));
        free(glfwSetScrollCallback(window, null));
        free(glfwSetCursorPosCallback(window, null));
        free(glfwSetMouseButtonCallback(window, null));
    }
}
