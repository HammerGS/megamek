/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import megamek.client.ui.widgets.Host;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Vector2;
import org.lwjgl.glfw.GLFW;

/**
 * Hides the pointer for a relative drag. Board orbits use unbounded raw motion where available. Value scrubs and
 * the fallback for orbits wrap the hidden cursor inside the window. Release returns it to the press.
 * <p>
 * The drag's owner reads its pointer through {@link #trusted}. Raw motion uses queued drag events up to release.
 * Wrapping reads and moves the live cursor in the same step so its jumps never reach the drag. A synthetic drag
 * moves no real cursor and is read as it comes.
 * <p>
 * Wayland cannot warp the cursor. Without relative motion the pointer stays visible there.
 */
public final class UiCursorCapture {
    /** A host with a desktop window, whose cursor a drag may hide and move. Other hosts leave the cursor alone. */
    public interface Desktop {
        /**
         * The GLFW window whose cursor a drag may take, or zero for none. A host that hears of presses as they happen
         * also answers zero unless one is physically held, as synthetic input holds none.
         */
        long cursorWindow();

        /** The count of frames drawn. */
        long frame();

        /** Whether pointer events wait in a queue for the next frame, which then also remembers the pointer. */
        boolean queuesInput();

        /** Puts the cursor at a point in the pixels of the window's pointer events. */
        void warp(int x, int y);
    }

    /** The one pointer has one capture at a time, across all windows. */
    private static UiCursorCapture holder;
    /** How long after a jump a far reading may still be from before it. */
    private static final long SETTLE_NANOS = 50_000_000;
    private static final int SETTLE_FRAMES = 2;
    /** The wrapping border's distance inside the window, as a share of its size. */
    private static final double BORDER = .1;

    private final double[] cursorX = new double[1], cursorY = new double[1];
    private final int[] width = new int[1], height = new int[1];
    private final Vector2 point = new Vector2();
    /** The window the drag began in, and its cursor when it has one. */
    private Host host;
    private Desktop desktop;
    /** The GLFW window that hid the cursor, 0 without one. */
    private long window;
    /** Whether the cursor can be moved, so it hides, wraps and returns on release. */
    private boolean wraps;
    private boolean raw, enabledRaw;
    private float rawOffsetX, rawOffsetY;
    /** Whether the cursor just jumped, or may have, and its readings are not yet to be believed. */
    private boolean jumped;
    private double startX, startY, lastCursorX, lastCursorY;
    private long captureFrame, settleUntil, settleFrame;
    private float unitsPerPixelX, unitsPerPixelY;

    /** Whether a drag holds the pointer now. */
    public static boolean active() {
        return holder != null;
    }

    /** Whether a drag has hidden the cursor, whose position then points at nothing the user sees. */
    public static boolean pointerHidden() {
        return holder != null && (holder.raw || holder.wraps);
    }

    /** {@link #capture(float, float, float, float, Host)} for coordinates in the stage's units, y up. */
    public void capture(float x, float y, Stage stage) {
        float unitsPerPixel = stage.getWidth() / stage.host().width();
        capture(x, y, unitsPerPixel, -unitsPerPixel, stage.host());
    }

    /**
     * Starts a drag with the pointer at (x, y) and hides the cursor. Does not take over another gesture's capture; the
     * drag's pointer is then read as it comes.
     *
     * @param unitsPerPixelX the caller's x units per window pixel
     * @param unitsPerPixelY the caller's y units per window pixel, negative when its y points up
     * @param host           the window the drag is in
     */
    public void capture(float x, float y, float unitsPerPixelX, float unitsPerPixelY, Host host) {
        point.set(x, y);
        if (holder != null) { return; }
        holder = this;
        this.host = host;
        this.unitsPerPixelX = unitsPerPixelX;
        this.unitsPerPixelY = unitsPerPixelY;
        desktop = host instanceof Desktop found ? found : null;
        window = desktop != null && host.touched() ? desktop.cursorWindow() : 0;
        if (window == 0) { return; }
        // The stage may receive framebuffer pixels, but GLFW reports logical window coordinates.
        GLFW.glfwGetWindowSize(window, width, height);
        this.unitsPerPixelX *= (float) host.width() / Math.max(1, width[0]);
        this.unitsPerPixelY *= (float) host.height() / Math.max(1, height[0]);
        long frame = desktop.frame();
        // Direct events already start at the live cursor, unlike queued ones.
        captureFrame = desktop.queuesInput() ? frame : -1;
        hide(frame);
        startX = lastCursorX;
        startY = lastCursorY;
    }

    /** A board orbit in logical window coordinates, including viewers without a HUD stage. */
    public void captureWindow(long handle, int button, double pressX, double pressY, long frame) {
        if (holder != null) { return; }
        holder = this;
        desktop = null;
        if (GLFW.glfwGetMouseButton(handle, button) != GLFW.GLFW_PRESS) { return; }
        window = handle;
        captureFrame = -1;
        unitsPerPixelX = unitsPerPixelY = 1;
        startX = pressX;
        startY = pressY;
        hide(frame);
        // The first poll may already contain most of a fast drag. Keep that travel before changing input modes.
        point.set((float) lastCursorX, (float) lastCursorY);
        rawOrbit();
    }

    private void baseline() {
        GLFW.glfwGetCursorPos(window, cursorX, cursorY);
        lastCursorX = cursorX[0];
        lastCursorY = cursorY[0];
    }

    private void hide(long frame) {
        baseline();
        wraps = GLFW.glfwGetPlatform() != GLFW.GLFW_PLATFORM_WAYLAND;
        // The return jump of a drag that has just ended may not have landed yet.
        settle(frame);
        if (wraps) { GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_HIDDEN); }
    }

    /** Start a board orbit past the drag threshold and return to the original press on release. */
    public void beginOrbitAt(float x, float y) {
        if (holder != this || window == 0) { return; }
        startX += (x - point.x) / unitsPerPixelX;
        startY += (y - point.y) / unitsPerPixelY;
        double xBefore = lastCursorX, yBefore = lastCursorY;
        rawOrbit();
        // LWJGL3 events after this frame are relative to the new virtual cursor origin.
        rawOffsetX = (float) (xBefore - lastCursorX) * unitsPerPixelX;
        rawOffsetY = (float) (yBefore - lastCursorY) * unitsPerPixelY;
    }

    private void rawOrbit() {
        if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) != GLFW.GLFW_TRUE
              || !GLFW.glfwRawMouseMotionSupported()) { return; }
        // Enable raw input first. Otherwise Windows can deliver the cursor's recentering as a mouse delta.
        enabledRaw = GLFW.glfwGetInputMode(window, GLFW.GLFW_RAW_MOUSE_MOTION) == GLFW.GLFW_FALSE;
        if (enabledRaw) { GLFW.glfwSetInputMode(window, GLFW.GLFW_RAW_MOUSE_MOTION, GLFW.GLFW_TRUE); }
        GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_DISABLED);
        raw = true;
        baseline();
    }

    /** The pointer in the caller's coordinates, unbounded by the window; (x, y) is the event's own position. */
    public Vector2 trusted(float x, float y) {
        // A capture a window began reads through trustedWindow; here its pointer is the event's.
        if (holder != this || window == 0 || desktop == null) { return point.set(x, y); }
        long frame = desktop.frame();
        // A queued drag still precedes its release even when the live button is already up.
        if (raw && frame != captureFrame) { return point.set(x + rawOffsetX, y + rawOffsetY); }
        if (!host.touched()) { return point; }
        // Polled before the capture read the cursor: real motion, from a press that lies behind that reading by as much.
        if (frame == captureFrame) {
            startX -= (x - point.x) / unitsPerPixelX;
            startY -= (y - point.y) / unitsPerPixelY;
            return point.set(x, y);
        }
        return read(frame);
    }

    /** Direct GLFW callbacks are synchronous with the press and release. */
    public Vector2 trustedWindow(double x, double y, long frame) {
        return holder == this && window != 0 ? read(frame) : point.set((float) x, (float) y);
    }

    private Vector2 read(long frame) {
        GLFW.glfwGetCursorPos(window, cursorX, cursorY);
        double dx = cursorX[0] - lastCursorX, dy = cursorY[0] - lastCursorY;
        if (raw) {
            lastCursorX = cursorX[0];
            lastCursorY = cursorY[0];
            return point.add((float) dx * unitsPerPixelX, (float) dy * unitsPerPixelY);
        }
        GLFW.glfwGetWindowSize(window, width, height);
        if (jumped) {
            // Without this rule jumps leaked into the drag under simulated input on Windows: the cursor can still read
            // from before a jump. A reading that stays far is a lost jump or an extreme flick; the drag loses that
            // motion rather than take a step that may not be real.
            long now = System.nanoTime();
            boolean settling = now < settleUntil || frame < settleFrame;
            if (Math.abs(dx) > width[0] * (.5 - BORDER) || Math.abs(dy) > height[0] * (.5 - BORDER)) {
                if (settling) { return point; }
                dx = 0;
                dy = 0;
            }
            jumped = settling;
        }
        point.add((float) dx * unitsPerPixelX, (float) dy * unitsPerPixelY);
        lastCursorX = wraps ? wrapped(cursorX[0], width[0]) : cursorX[0];
        lastCursorY = wraps ? wrapped(cursorY[0], height[0]) : cursorY[0];
        if (lastCursorX != cursorX[0] || lastCursorY != cursorY[0]) {
            GLFW.glfwSetCursorPos(window, lastCursorX, lastCursorY);
            settle(frame);
        }
        return point;
    }

    private void settle(long frame) {
        jumped = wraps;
        settleUntil = System.nanoTime() + SETTLE_NANOS;
        settleFrame = frame + SETTLE_FRAMES;
    }

    /** Where the cursor goes from {@code at}: past one border it comes in at the other by as much, however far past. */
    static double wrapped(double at, int size) {
        double border = size * BORDER, span = size - 2 * border;
        if (at >= border && at <= size - border) { return at; }
        double within = (at - border) % span;
        return border + (within < 0 ? within + span : within);
    }

    /** Shows the cursor again where the capture began; every exit of the gesture may call it. */
    public void release() {
        if (holder != this) { return; }
        holder = null;
        if (window == 0) { return; }
        if (raw) {
            int mode = wraps ? GLFW.GLFW_CURSOR_HIDDEN : GLFW.GLFW_CURSOR_NORMAL;
            GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, mode);
            if (enabledRaw) { GLFW.glfwSetInputMode(window, GLFW.GLFW_RAW_MOUSE_MOTION, GLFW.GLFW_FALSE); }
            raw = false;
        }
        if (wraps) {
            if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE) { returnToPress(); }
            GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);
        }
        window = 0;
        wraps = false;
    }

    private void returnToPress() {
        // A queueing window learns of the move before a wheel event in this same queue can read its pointer.
        if (captureFrame != -1 && desktop.cursorWindow() == window) {
            int x = (int) Math.round(startX * host.width() / Math.max(1, width[0]));
            int y = (int) Math.round(startY * host.height() / Math.max(1, height[0]));
            desktop.warp(x, y);
        } else {
            GLFW.glfwSetCursorPos(window, startX, startY);
        }
    }
}
