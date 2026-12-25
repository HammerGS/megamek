/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.awt.event.InputEvent;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.Objects;
import java.util.function.Consumer;

import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.toolkit.UiCursorCapture;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Cursor;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import org.lwjgl.system.Callback;
import org.lwjgl.system.Platform;
import org.megamek.render.WindowMetrics;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanWindow;

/** GLFW gestures for battles, map previews and the standalone viewer. The board camera owns the pose, framing and motion. */
final class VulkanInput implements AutoCloseable {
    private final long window;
    private final BoardCamera camera;
    private final VulkanHudServices.Events events = new VulkanHudServices.Events();
    private final UiCursorCapture orbitCursor = new UiCursorCapture();
    private long inputFrame;
    private VulkanBattleHud battle;
    // Resolve a new drag against the last presented board.
    private VulkanBoardRenderer shown;
    private BoardSource.Frame publication;
    private BoardSource editor;
    private WindowMetrics editorSize;
    private VulkanScene.Picking editorPicking;
    private VulkanEditorStroke stroke;
    private final GpuEditorGestures gestures = new GpuEditorGestures();
    private int startX, startY;
    private GpuBots.Waypoint waypoint;
    private Vector3 carried;
    private GpuBoardClicks.Pick destination = GpuBoardClicks.Pick.NONE;
    private boolean widget, minimap, blocked, measuring, sampling;
    // GLFW can deliver several releases in one poll. Pair them by release time, independent of presentation latency.
    private record Click(double x, double y, int button, int modifiers, long releasedAt, boolean measuring,
          boolean sampling, GpuBots.Waypoint waypoint, Coords to) { }
    private final ArrayDeque<Click> pending = new ArrayDeque<>();
    private final EnumSet<KeyCommandBind> held = EnumSet.noneOf(KeyCommandBind.class);
    private final ArrayDeque<Integer> presses = new ArrayDeque<>();
    private float logicalScale = 1, scale;
    private final double[] x = new double[1], y = new double[1];
    private GpuBoardClicks.Pick hover;
    private int button = -1, fullscreenKey = -1;
    private boolean dragged, orbiting, escape, standalone, hoverHeld;
    private int pressModifiers;
    // Coalesce consecutive motion, but keep the order and the wheel's anchor across gesture boundaries.
    private final ArrayDeque<Consumer<WindowMetrics>> navigation = new ArrayDeque<>();
    private double previous, lastX, lastY, dragX, dragY;

    VulkanInput(VulkanWindow host, BoardCamera camera) {
        window = host.handle();
        this.camera = camera;
        previous = glfwGetTime();
        try {
            // Capture the event's position before another callback moves it. Hover queries use separate storage.
            double[] cursorX = new double[1], cursorY = new double[1];
            glfwSetMouseButtonCallback(window, (handle, code, action, mods) -> {
                glfwGetCursorPos(handle, cursorX, cursorY);
                button(cursorX[0], cursorY[0], code, action, mods);
            });
            glfwSetCursorPosCallback(window, (handle, x, y) -> events.dispatch(() -> move(x, y)));
            glfwSetScrollCallback(window, (handle, horizontal, vertical) -> {
                glfwGetCursorPos(handle, cursorX, cursorY);
                double sx = cursorX[0], sy = cursorY[0];
                events.dispatch(() -> scroll(sx, sy, horizontal, vertical));
            });
            glfwSetKeyCallback(window, (handle, key, scan, action, mods) ->
                  events.dispatch(() -> key(host, key, action, mods)));
            glfwSetCharCallback(window, (handle, codepoint) -> events.dispatch(() -> {
                if (!blocked && battle != null) {
                    for (char c : Character.toChars(codepoint)) { battle.ui.keyTyped(c); }
                }
            }));
            glfwSetWindowFocusCallback(window, (handle, focused) -> {
                if (!focused) { events.dispatch(this::focusLost); }
            });
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Run callbacks delivered by AppKit before updating the board, including during loading. */
    void drainEvents() { events.drain(); }

    void standalone(boolean value) { standalone = value; }

    boolean control() {
        return battle != null && (GpuBoardKeys.modifiers() & InputEvent.CTRL_DOWN_MASK) != 0;
    }

    void block(boolean value) {
        if (value && !blocked) { focusLost(); }
        blocked = value;
    }

    private void focusLost() {
        if (battle != null) { battle.focusLost(); }
        cancelGestures();
    }

    void scroll(double x, double y, double horizontal, double vertical) {
        if (blocked) { return; }
        if (widget && UiCursorCapture.pointerHidden()) {
            if (minimap && !battle.ui.isModal()) { camera.zoom(BoardCameraControls.wheelZoom((float) -vertical)); }
            return;
        }
        boolean centered = dragged && orbiting;
        if (battle != null && !centered) {
            var size = battle.services.metrics();
            int px = size.pixelX(x), py = size.pixelY(y);
            battle.services.pointer(px, py);
            UiKit.focusScrollAt(battle.stage(), px, py);
            boolean overHud = battle.hit(px, py);
            if (editor != null && !overHud) { battle.stage().setKeyboardFocus(null); }
            if (battle.stage().scrolled((float) horizontal, (float) -vertical) || overHud) { return; }
            if (editor != null && GpuBoardKeys.modifiers() == InputEvent.CTRL_DOWN_MASK) {
                if (button == -1 && !battle.ui.isTextEditing() && !modal(editor) && px >= 0 && py >= 0 && shown != null) {
                    var at = shown.selection(px, py, size.pixelWidth(), size.pixelHeight()).coords();
                    gestures.elevate(editor, at, (float) vertical, publication.boardGeneration());
                }
                return;
            }
            if (battle.hud != null && GpuBoardKeys.modifiers() == InputEvent.CTRL_DOWN_MASK
                  && battle.hud.wheelHeight((float) -vertical)) {
                return;
            }
        }
        if (vertical == 0) { return; }
        gestures.finishElevation(editor);
        queueDrag();
        float factor = BoardCameraControls.wheelZoom((float) -vertical);
        if (centered) {
            navigation.add(size -> camera.zoom(factor));
        } else {
            navigation.add(size -> camera.zoomAt(factor, (float) (x * size.ratioX()),
                  size.pixelHeight() - (float) (y * size.ratioY())));
        }
    }

    void move(double x, double y) {
        if (blocked) { return; }
        if (battle != null && !(dragged && orbiting)) {
            var size = battle.services.metrics();
            // Captured controls need signed coordinates beyond every edge, unlike a board pick.
            int px = (int) Math.floor(x * size.ratioX()), py = (int) Math.floor(y * size.ratioY());
            battle.movePointer(px, py);
            if (widget) { battle.stage().touchDragged(px, py, 0); }
            else if (button == -1) { battle.stage().mouseMoved(px, py); }
        }
        if (!widget) { drag(x, y); }
    }

    void button(double px, double py, int pressed, int action, int mods) {
        long releasedAt = action == GLFW_RELEASE ? System.currentTimeMillis() : 0;
        events.dispatch(() -> button(px, py, pressed, action, mods, releasedAt));
    }

    private void button(double px, double py, int pressed, int action, int mods, long releasedAt) {
        if (blocked) { return; }
        if (pressed == GLFW_MOUSE_BUTTON_RIGHT && action == GLFW_PRESS && canInterrupt()) {
            cancelPointer();
            return;
        }
        // GLFW and BoardCameraControls both use 0, 1, 2 for left, right and middle.
        if (action == GLFW_PRESS && button == -1
              && (pressed == GLFW_MOUSE_BUTTON_LEFT || BoardCameraControls.cameraButton(pressed))) {
            gestures.finishElevation(editor);
            lastX = px;
            lastY = py;
            button = pressed;
            pressModifiers = modifiers(mods);
            widget = press(lastX, lastY, pressed);
            if (widget) { return; }
            if (editor != null && pressed == GLFW_MOUSE_BUTTON_LEFT && !measuring && !modal(editor)
                  && !GpuBoardSource.isMeasurement(GpuBoardClicks.clickModifiers(publication, pressModifiers))) {
                sampling = battle != null && GpuEditorGestures.sampling(pressModifiers);
                if (sampling) { return; }
                startX = editorSize.pixelX(px);
                startY = editorSize.pixelY(py);
                stroke = VulkanEditorStroke.begin(editor, publication, pressModifiers);
                if (stroke != null) {
                    if (battle != null && battle.editor != null && battle.editor.onHandle(startX, startY)) {
                        stroke.grab(battle.editor.handle, VulkanCamera.ray(camera, startX, startY,
                              editorSize.pixelWidth(), editorSize.pixelHeight()));
                    }
                    sample(px, py);
                }
            }
            orbiting = BoardCameraControls.orbits(pressed, pressModifiers);
        } else if (action == GLFW_RELEASE && pressed == button) {
            if (stroke != null && (lastX != px || lastY != py)) { drag(px, py); }
            up(px, py, pressed, releasedAt);
            release();
        }
    }

    private boolean press(double x, double y, int code) {
        if (battle == null) { return false; }
        var size = battle.services.metrics();
        int px = size.pixelX(x), py = size.pixelY(y);
        if (battle.press(px, py, code)) {
            minimap = !battle.ui.isModal() && battle.ui.dragsCamera(px, py);
            discardClick();
            return true;
        }
        // The pending second point belongs to the ruler shown on press, even if Alt is released.
        measuring = code == GLFW_MOUSE_BUTTON_LEFT && battle.ui instanceof GpuMapHud map
              && (GpuBoardSource.isMeasurement(pressModifiers) || map.measuring());
        battle.ui.boardPress();
        if (battle.hud == null) { return false; }
        if (code == GLFW_MOUSE_BUTTON_LEFT && shown != null && px >= 0 && py >= 0 && publication != null
              && !battle.hud.picking()
              && !GpuBoardSource.isMeasurement(GpuBoardClicks.clickModifiers(publication, pressModifiers))) {
            var status = publication.status();
            boolean facing = status.myTurn() && (status.phase().isMovement() || status.phase().isDeployment());
            var bots = publication.panels().bots();
            if (!facing && (bots == null || bots.bots().isEmpty())) { return false; }
            startX = px;
            startY = py;
            var pick = shown.selection(px, py, size.pixelWidth(), size.pixelHeight());
            boolean turning = facing && battle.hud.facing.begin(pick.coords(),
                  shown.pickGhost(px, py, size.pixelWidth(), size.pixelHeight()), battle.placingHex(), pressModifiers);
            if (!turning && pick.entityId() == Entity.NONE) {
                waypoint = battle.hud.waypointFlag(pick.coords());
                if (waypoint != null && !current(waypoint)) { cancelPointer(); }
            }
        }
        return false;
    }

    /** The HUD owns route editing. Only a flag still present on the displayed board may be moved. */
    private boolean current(GpuBots.Waypoint flag) {
        return !battle.hud.state.playbackBusy() && !battle.ui.isModal() && publication.panels().los().pending() == 0
              && flag.equals(battle.hud.waypointFlag(flag.hex()))
              && shown.scene().markers().stream().anyMatch(flag::flaggedBy);
    }

    private void carry(WindowMetrics size, double x, double y) {
        int px = size.pixelX(x), py = size.pixelY(y);
        var point = px < 0 || py < 0 || battle.hit(px, py) ? null
              : shown.boardPoint(px, py, size.pixelWidth(), size.pixelHeight());
        // Exclude the moving coin before selecting the destination beneath it.
        if (!Objects.equals(point, carried)) {
            shown.carry(waypoint, point);
            carried = point;
        }
        destination = GpuBoardClicks.Pick.NONE;
        if (point != null) {
            var at = shown.selection(px, py, size.pixelWidth(), size.pixelHeight());
            destination = new GpuBoardClicks.Pick(at.coords(), Entity.NONE, at.floorZ(), false);
        }
    }

    private void up(double x, double y, int code, long releasedAt) {
        if (battle != null) {
            var size = battle.services.metrics();
            int px = (int) Math.floor(x * size.ratioX()), py = (int) Math.floor(y * size.ratioY());
            battle.release(px, py, code);
            if (widget) { return; }
            if (dragged && waypoint != null) {
                // A complete drag may arrive in one poll. Save its destination, then revalidate on presentation.
                carry(size, x, y);
                battle.hud.clicks.cancelClick();
                if (destination.coords() != null) {
                    pending.addLast(new Click(x, y, code, pressModifiers, releasedAt,
                          false, false, waypoint, destination.coords()));
                }
                return;
            }
            if (dragged && aiming()) { battle.hud.facing.place(pressModifiers, startX, startY); }
            if (battle.hud != null) { battle.hud.facing.interrupt(); }
        }
        if (stroke != null) {
            boolean interrupted = modal(editor);
            if (!interrupted && dragged && stroke.marquee() != null) {
                stroke.marquee().box(editorPicking, camera, editorSize.pixelWidth(), editorSize.pixelHeight(),
                      startX, startY, (int) (x * editorSize.ratioX()), (int) (y * editorSize.ratioY()));
            }
            finishStroke(interrupted);
            return;
        }
        if (dragged || code != GLFW_MOUSE_BUTTON_LEFT && (battle == null || code != GLFW_MOUSE_BUTTON_RIGHT)) { return; }
        pending.addLast(new Click(x, y, code, pressModifiers, releasedAt, measuring, sampling, waypoint, null));
    }

    private boolean inGame() { return battle != null && battle.hud != null; }

    VulkanBattleHud battle() { return battle; }

    void battle(VulkanBattleHud hud) {
        if (battle == hud) { return; }
        if (battle != null) { battle.services.reset(); }
        cancelGestures();
        battle = hud;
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
        if (!dragged && Math.abs(x - lastX) + Math.abs(y - lastY) < BoardCameraControls.DRAG_THRESHOLD * logicalScale) {
            return;
        }
        if (orbiting) {
            if (!dragged) { orbitCursor.captureWindow(window, button, lastX, lastY, inputFrame); }
            var at = orbitCursor.trustedWindow(x, y, inputFrame);
            x = at.x;
            y = at.y;
        }
        double dx = x - lastX, dy = y - lastY;
        if (orbiting && !dragged) {
            float fraction = BoardCameraControls.orbitFraction(dx, dy, logicalScale);
            dx *= fraction;
            dy *= fraction;
        }
        dragged = true;
        lastX = x;
        lastY = y;
        if (stroke != null) {
            sample(x, y);
        } else if (inGame() && shown != null && battle.hud.facing.active()) {
            var size = battle.services.metrics();
            int px = size.pixelX(x), py = size.pixelY(y);
            if (px >= 0 && py >= 0 && !battle.hit(px, py)) {
                battle.hud.facing.drag(VulkanCamera.ray(camera, px, py, size.pixelWidth(), size.pixelHeight()),
                      shown::turnPivot, () -> shown.selection(px, py, size.pixelWidth(), size.pixelHeight()).coords());
            }
        } else if (BoardCameraControls.cameraButton(button)) {
            // Let a reversal move away from a tilt limit immediately, even in the same poll.
            if (orbiting && dragY * dy < 0) { queueDrag(); }
            dragX += dx;
            dragY += dy;
        }
    }

    VulkanEditorStroke stroke() { return stroke; }

    void marquee(VulkanEditorOverlay overlay) {
        if (dragged && stroke != null && stroke.marquee() != null) {
            overlay.rectangle(startX, startY, (float) (lastX * editorSize.ratioX()), (float) (lastY * editorSize.ratioY()),
                  (pressModifiers & InputEvent.CTRL_DOWN_MASK) != 0);
        }
    }

    private void sample(double x, double y) {
        int px = editorSize.pixelX(x), py = editorSize.pixelY(y);
        if (px < 0 || py < 0 || modal(editor) || battle != null && battle.hit(px, py)) { return; }
        stroke.sample(editorPicking, VulkanCamera.ray(camera, px, py, editorSize.pixelWidth(), editorSize.pixelHeight()));
    }

    private void finishStroke(boolean interrupted) {
        if (stroke != null) {
            stroke.finish(interrupted);
            stroke = null;
            hover = null;
        }
    }

    private void queueDrag() {
        if (dragX == 0 && dragY == 0) { return; }
        boolean orbit = orbiting;
        double dx = dragX, dy = dragY;
        navigation.add(size -> applyDrag(size, orbit, dx, dy));
        dragX = dragY = 0;
    }

    private void applyDrag(WindowMetrics size, boolean orbit, double dx, double dy) {
        BoardCameraControls.drag(camera, orbit, (float) (dx * size.ratioX()), (float) (dy * size.ratioY()), scale);
    }

    private boolean canInterrupt() {
        return aiming() || waypoint != null || stroke != null && stroke.drawingRoute();
    }

    private boolean aiming() {
        return inGame() && button == GLFW_MOUSE_BUTTON_LEFT && battle.hud.facing.placing();
    }

    private void cancelPointer() {
        finishStroke(true);
        if (battle != null && button != -1) {
            if (battle.hud != null) { battle.hud.facing.interrupt(); }
            battle.services.button(button, false);
            if (battle.print != null) { battle.print.pointer.cancel(); }
            battle.stage().cancelTouchFocus();
            battle.stage().touchUp(-1, -1, 0, button);
        }
        release();
        discardClick();
    }

    private void release() {
        queueDrag();
        if (waypoint != null) {
            shown.carry(null, null);
            waypoint = null;
            carried = null;
            destination = GpuBoardClicks.Pick.NONE;
        }
        button = -1;
        widget = minimap = measuring = sampling = false;
        orbitCursor.release();
        dragged = orbiting = false;
    }

    void key(VulkanWindow host, int key, int action, int mods) {
        if (blocked) { return; }
        if (action == GLFW_PRESS || action == GLFW_RELEASE && (key == GLFW_KEY_LEFT_CONTROL || key == GLFW_KEY_RIGHT_CONTROL)) {
            gestures.finishElevation(editor);
        }
        if (key == GLFW_KEY_ESCAPE && action == GLFW_PRESS && !widget && button == GLFW_MOUSE_BUTTON_LEFT && editor != null) {
            // Paint and transforms already changed the document. Leave those strokes to the release.
            if (sampling || measuring || stroke == null || stroke.marquee() != null || stroke.drawingRoute()) { cancelPointer(); }
            return;
        }
        if (key == GLFW_KEY_ESCAPE && action == GLFW_PRESS && canInterrupt()) {
            cancelPointer();
            return;
        }
        int mask = modifiers(mods);
        if (action == GLFW_PRESS && GpuBoardKeys.isFullscreenSwitch(VulkanHudServices.keyCode(key), mask,
              Platform.get() == Platform.MACOSX)) {
            fullscreenKey = key;
            host.fullscreen(!host.fullscreen());
            return;
        }
        if (key != GLFW_KEY_UNKNOWN && key == fullscreenKey) {
            if (action == GLFW_RELEASE) { fullscreenKey = -1; }
            return;
        }
        if (battle != null) {
            battle.services.key(battle, key, action, mask, stroke != null && stroke.drawingRoute());
            if (battle.ui.isModal()) { discardClick(); }
            return;
        }
        if (!standalone) { return; }
        // The standalone map viewer has no client bindings.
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
        inputFrame++;
        var scene = board.scene();
        float sx = viewport.ratioX(), sy = viewport.ratioY();
        logicalScale = viewport.uiScale(preference);
        if (scale != sx * logicalScale || camera.camera.viewportWidth != viewport.pixelWidth()
              || camera.camera.viewportHeight != viewport.pixelHeight()) {
            // A queued release still belongs to the old projection. Leave ordinary HUD drags with the stage.
            if (button != -1 && (!widget || minimap)) { cancelPointer(); }
            else { discardClick(); }
            scale = sx * logicalScale;
            camera.resize(viewport.pixelWidth(), viewport.pixelHeight(), scene, scale);
        }
        double now = glfwGetTime();
        float elapsed = (float) Math.min(now - previous, .1);
        previous = now;
        // Even behind a modal, playback waits for its camera framing to finish.
        camera.advance(elapsed);
        if (battle != null && battle.ui.isModal()) {
            if ((!widget || minimap) && button != -1) { cancelPointer(); }
            battle.ui.cameraGesture(false);
            held.clear();
            presses.clear();
            navigation.clear();
            return elapsed;
        }
        if (battle != null && battle.ui.isTextEditing()) { battle.keys.held.clear(); }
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
                case GLFW_KEY_EQUAL, GLFW_KEY_KP_ADD -> camera.zoom(1 / BoardCameraControls.ZOOM_STEP);
                case GLFW_KEY_MINUS, GLFW_KEY_KP_SUBTRACT -> camera.zoom(BoardCameraControls.ZOOM_STEP);
            }
        }
        var commands = battle == null ? held : battle.keys.held.values();
        if (battle != null) { battle.ui.cameraGesture(!commands.isEmpty() || dragged && BoardCameraControls.cameraButton(button)); }
        if (!commands.isEmpty()) {
            boolean shift = glfwGetKey(window, GLFW_KEY_LEFT_SHIFT) == GLFW_PRESS
                  || glfwGetKey(window, GLFW_KEY_RIGHT_SHIFT) == GLFW_PRESS;
            float speed = BoardCameraControls.speed(shift ? InputEvent.SHIFT_DOWN_MASK : 0);
            if (camera.firstPerson()) {
                BoardCameraControls.fly(camera, commands, elapsed, speed);
            } else {
                BoardCameraControls.move(camera, commands, elapsed * speed, sx, sy);
            }
        }
        while (!navigation.isEmpty()) { navigation.removeFirst().accept(viewport); }
        applyDrag(viewport, orbiting, dragX, dragY);
        dragX = dragY = 0;
        if (dragged && stroke != null && stroke.drawingRoute() && battle != null
              && GpuEditorGestures.autoPan(camera, battle.ui, (int) (lastX * sx), (int) (lastY * sy), scale, elapsed * sx)) {
            sample(lastX, lastY);
        }
        if (dragged && waypoint != null) { carry(viewport, lastX, lastY); }
        return elapsed;
    }

    /** Query only poses actually presented. Moving the camera or replacing units can change a stationary pick. */
    GpuBoardClicks.Pick hover(BoardSource source, WindowMetrics size, VulkanBoardRenderer board, boolean moving) {
        if (stroke != null) {
            if (battle != null && stroke.rotating() != null) { battle.services.boardCursor(Cursor.HAND); }
            return stroke.hover();
        }
        if (dragged && orbiting) { return hovered(); }
        int px = -1, py = -1;
        Cursor cursor = Cursor.ARROW;
        if (!blocked && !widget && (!dragged || BoardCameraControls.cameraButton(button))
              && glfwGetWindowAttrib(window, GLFW_FOCUSED) == GLFW_TRUE
              && glfwGetWindowAttrib(window, GLFW_HOVERED) == GLFW_TRUE) {
            glfwGetCursorPos(window, x, y);
            px = size.pixelX(x[0]);
            py = size.pixelY(y[0]);
            if (battle != null && (battle.ui.isModal() || battle.hit(px, py))) {
                cursor = !battle.ui.isModal() && battle.ui.dragsCamera(px, py) ? Cursor.MOVE : null;
                px = -1;
            } else if (source instanceof GpuBoardSource game && game.dialog() != null) {
                px = -1;
            }
        }
        if (editor != null) {
            var ray = px < 0 || py < 0 ? null
                  : VulkanCamera.ray(camera, px, py, size.pixelWidth(), size.pixelHeight());
            VulkanEditorStroke.preview(editor, editorPicking, ray);
            if (battle != null && battle.ui instanceof GpuMapHud map) {
                var state = editor.editorState();
                var object = ray == null || state == null || state.selected() == null ? null : editorPicking.decoration(ray);
                map.editorBoardHover(object == null || !object.owner().equals(state.selected()) ? "" : object.object().id());
            }
        }
        var next = px < 0 || py < 0 ? GpuBoardClicks.Pick.NONE
              : board.selection(px, py, size.pixelWidth(), size.pixelHeight());
        if (dragged && waypoint != null) {
            next = destination;
            battle.services.boardCursor(Cursor.HAND);
        } else if (battle != null && !widget && !dragged) {
            // A unit standing on a reachable destination can be a move click, even under a stationary pointer.
            if (battle.editor != null && px >= 0 && py >= 0 && battle.editor.onHandle(px, py)
                  || battle.hud != null && next.coords() != null
                  && (battle.hud.boardUnit(next.coords(), next.entityId()) != Entity.NONE
                        || battle.hud.waypointFlag(next.coords()) != null)) {
                cursor = Cursor.HAND;
            }
            battle.services.boardCursor(cursor);
        }
        return publishHover(source, next, moving);
    }

    GpuBoardClicks.Pick publishHover(BoardSource source, GpuBoardClicks.Pick next, boolean moving) {
        if (!next.equals(hover) || moving != hoverHeld) {
            hover = next;
            hoverHeld = moving;
            source.setHover(moving ? null : hover.coords(), hover.pointedZ());
        }
        return hover;
    }

    GpuBoardClicks.Pick hovered() {
        return blocked || hover == null || battle != null && battle.ui.isModal() ? GpuBoardClicks.Pick.NONE : hover;
    }

    void discardClick() {
        pending.clear();
        if (inGame()) { battle.hud.clicks.cancelClick(); }
    }

    private void cancelGestures() {
        fullscreenKey = -1;
        gestures.finishElevation(editor);
        cancelPointer();
        escape = false;
        held.clear();
        presses.clear();
        navigation.clear();
    }

    /** Between editor installs the visible terrain is still the right CPU pick target. Drop the GPU owner. */
    void retireBoard() {
        if (editor == null) { clearPick(); }
        else { shown = null; }
    }

    void clearPick() {
        cancelGestures();
        editor = null;
        editorPicking = null;
        editorSize = null;
        shown = null;
        publication = null;
        hover = null;
        previous = glfwGetTime();
    }

    /** Resolve input only after recording this publication's poses, including any concealments. */
    void pick(VulkanWindow host, VulkanBoardRenderer board, BoardSource source, BoardSource.Frame frame) {
        boolean continuing = editor != null && editor == source && GpuBoardClicks.sameTurn(publication, frame);
        if (!continuing) { gestures.finishElevation(editor); }
        if ((!pending.isEmpty() || !widget && button != -1) && !continuing
              && (editor != null || board != shown || battle != null && !GpuBoardClicks.sameTurn(publication, frame))) {
            cancelPointer();
        }
        publication = frame;
        shown = board;
        editor = source != null && source.isEditor() && board != null && frame != null ? source : null;
        editorSize = editor == null ? null : host.metrics();
        editorPicking = editor == null ? null : board.picking();
        if (blocked || modal(source)) {
            if ((!widget || minimap) && button != -1) { cancelPointer(); }
            // A modal button may still own the pointer when its press spans multiple frames.
            discardClick();
            escape = false;
            return;
        }
        if (escape) {
            discardClick();
            escape = false;
            if (frame != null && frame.panels().los().open()) {
                source.changeRuler(frame.boardGeneration(), RulerModel::clear);
            } else if (battle == null) {
                glfwSetWindowShouldClose(window, true);
            }
            return;
        }
        if (board == null || frame == null) {
            discardClick();
            return;
        }
        if (waypoint != null && !current(waypoint)) { cancelPointer(); }
        while (!pending.isEmpty()) {
            click(host, board, source, frame, pending.removeFirst());
            // The first click may open a prompt before the next one is dispatched.
            if (!pending.isEmpty() && modal(source)) { discardClick(); }
        }
    }

    private boolean modal(BoardSource source) {
        return battle != null && battle.ui.isModal() || source instanceof GpuBoardSource game && game.dialog() != null
              || source != null && source.isEditor() && source.editorFilePrompt() != null;
    }

    private void click(VulkanWindow host, VulkanBoardRenderer board, BoardSource source, BoardSource.Frame frame,
          Click click) {
        int x = host.metrics().pixelX(click.x()), y = host.metrics().pixelY(click.y());
        if (x < 0 || y < 0 || battle != null && battle.hit(x, y)) {
            if (inGame()) { battle.hud.clicks.cancelClick(); }
            return;
        }
        if (inGame()) {
            if (click.waypoint() != null && !current(click.waypoint())) {
                battle.hud.clicks.cancelClick();
                return;
            }
            if (click.to() != null) {
                battle.hud.clicks.cancelClick();
                battle.hud.moveWaypoint(click.waypoint(), click.to());
                return;
            }
            var picked = board.selection(x, y, host.width(), host.height());
            boolean plain = click.button() == GLFW_MOUSE_BUTTON_LEFT
                  && GpuBoardClicks.clickModifiers(frame, click.modifiers()) == 0;
            boolean twice = battle.hud.clicks.doubleClick(picked.coords(), plain, frame.boardGeneration(),
                  click.releasedAt());
            if (picked.coords() != null) {
                battle.hud.boardClick(picked.coords(), picked.entityId(), click.button(), click.modifiers(), x, y,
                      picked.pointedZ(), twice);
            }
        } else if (click.sampling()) {
            var at = board.selection(x, y, host.width(), host.height()).coords();
            GpuEditorGestures.sample(source, at, frame.boardGeneration());
        } else if (source.isEditor() && click.button() == GLFW_MOUSE_BUTTON_LEFT && !click.measuring()
              && !GpuBoardSource.isMeasurement(GpuBoardClicks.clickModifiers(frame, click.modifiers()))) {
            editGround(source, frame, board, VulkanCamera.ray(camera, x, y, host.width(), host.height()), click.modifiers());
        } else if (battle != null && battle.ui instanceof GpuMapHud map) {
            var picked = board.selection(x, y, host.width(), host.height());
            if (click.button() == GLFW_MOUSE_BUTTON_RIGHT) {
                map.boardMenu(picked.coords(), picked.pointedZ(), x, y);
            } else if (click.measuring()) {
                source.measure(picked.coords(), click.modifiers(), picked.pointedZ());
            } else {
                source.setHover(picked.coords());
            }
        } else {
            var unit = board.pickUnit(x, y, host.width(), host.height());
            var ray = VulkanCamera.ray(camera, x, y, host.width(), host.height());
            measure(source, frame, board, unit, click.modifiers(), ray);
        }
    }

    /** Selection and single-click callers use the same hit and document path as a continuous stroke. */
    static void editGround(BoardSource source, BoardSource.Frame frame, VulkanBoardRenderer board, Ray ray, int modifiers) {
        var gesture = VulkanEditorStroke.begin(source, frame, modifiers);
        if (gesture != null) {
            gesture.sample(board.picking(), ray);
            gesture.finish(false);
        }
    }

    /** The standalone viewer has no HUD to route ruler gestures. */
    static boolean measure(BoardSource source, BoardSource.Frame frame, VulkanBoardRenderer board, BoardScene.Unit unit,
          int modifiers, Ray ray) {
        int gesture = GpuBoardClicks.clickModifiers(frame, modifiers);
        if (!GpuBoardSource.isMeasurement(gesture)) { return false; }
        var pick = board.selection(ray, unit);
        if (pick.coords() != null) { source.measure(pick.coords(), gesture, pick.pointedZ()); }
        return true;
    }

    private static void free(Callback callback) {
        if (callback != null) { callback.free(); }
    }

    @Override
    public void close() {
        clearPick();
        free(glfwSetWindowFocusCallback(window, null));
        free(glfwSetCharCallback(window, null));
        free(glfwSetKeyCallback(window, null));
        free(glfwSetScrollCallback(window, null));
        free(glfwSetCursorPosCallback(window, null));
        free(glfwSetMouseButtonCallback(window, null));
    }
}
