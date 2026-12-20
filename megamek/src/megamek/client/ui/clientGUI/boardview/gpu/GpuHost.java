/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ServiceLoader;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.util.LauncherReadySignal;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Host;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Texture;
import megamek.logging.MMLogger;
import org.lwjgl.glfw.GLFW;

/**
 * The start screen, lobby, board, editor and UI library share one Vulkan window and device. Other programs
 * in the suite can also show a {@link Scene} and hand work to its GPU thread through {@link #post}. A game
 * started from another program opens and closes the window with the game. MegaMek keeps it until Quit.
 *
 * <p>Scenes are requested from any thread. The GPU thread switches them between frames. Each screen draws
 * snapshots from the Swing thread and releases its resources before the next scene starts.</p>
 */
public final class GpuHost {
    private static final MMLogger LOGGER = MMLogger.create(GpuHost.class);
    /** Frames between saves of the window's bounds. */
    private static final int BOUNDS_SAVE_FRAMES = 15;

    /** What runs in the window. The callbacks other than {@link #ended} run on the GPU thread. */
    public interface Scene {
        /** A desktop scene supplies a screen. A board runs its own loop through {@link #standalone()}. */
        default Screen screen() { throw new IllegalStateException("Missing desktop screen"); }

        /** The optional loop must observe cancellation via {@link GpuHost#isShowing}. */
        default Runnable standalone() { return null; }

        /** An automated capture can render into the hidden desktop without taking focus. */
        default boolean hidden() { return false; }

        /** The window's title while the scene shows. */
        String title();

        /** GPU thread, before the screen is created: the window the scene shows in. */
        default void started(long windowHandle) { }

        /** GPU thread: the window's close box was clicked. The window never closes by itself. */
        void closeRequested();

        /** GPU thread: the window took the focus. */
        default void focusGained() { }

        /** GPU thread: the window lost the focus. */
        default void focusLost() { }

        /** Called once after the scene ends, including when the renderer could not start. */
        void ended(Throwable failure);
    }

    /** What draws a scene. Every call comes on the GPU thread, {@link #create} first and {@link #dispose} last. */
    public interface Screen {
        /** The window is open and shows what the screen draws from now on. */
        void create();

        /** The window's size, as its {@link Host} measures it: after {@link #create}, then as it changes. Never empty. */
        void resize(int width, int height);

        /** Draws one frame. */
        void render();

        /** The screen is about to be disposed, or its window was minimized. */
        default void pause() { }

        void dispose();
    }

    private static final Object LOCK = new Object();
    /** Guarded by {@link #LOCK}: the scene asked for, which the GPU thread shows next; null for none. */
    private static Scene requested;
    /** Guarded by {@link #LOCK}: the GPU thread, or null while the window is closed. */
    private static Thread thread;
    private static volatile boolean keepOpen;
    private static volatile Runnable idle;
    /** The open window's task queue; null while it is closed. */
    private static volatile Executor tasks;
    /** Owns native resources across desktop and board scenes for the lifetime of this GPU thread. */
    interface DesktopRenderer extends AutoCloseable {
        void render(Root root);
        void play(GpuBoardWindow game);
        @Override void close();
    }

    static volatile DesktopRenderer desktopRenderer;
    static Desktop desktop;
    static Host window;

    /** The active stage host, absent during headless work and between scenes. */
    public static Host host() { return window; }

    static boolean hosted() { return window != null; }

    /** Load the provider on the GPU thread only when a native scene needs it. Suite hosts can open a
     * battle without running MegaMek's launcher. Server and data-only processes never open the device. */
    static DesktopRenderer renderer() {
        if (desktopRenderer == null) {
            GpuGraphicsCard.prepare();
            desktopRenderer = ServiceLoader.load(DesktopRenderer.class, GpuHost.class.getClassLoader()).findFirst()
                  .orElseThrow(() -> new IllegalStateException("The Vulkan desktop renderer is missing"));
        }
        return desktopRenderer;
    }

    interface Desktop {
        Batch batch();
        long gpuNanos();
        void clear(float r, float g, float b);
        /** Saves the frame being drawn once it is presented, then runs {@code then} on the GPU thread. */
        void capture(File destination, Runnable then);
        void stars(float[] data, float[] view, float[] projection, float near, float far, float build, float fade);
        void hologram(Texture art, int width, int height, float time, float reveal, float[] tint);
        void ambience(Texture mask, int width, int height, float time, float strength, float lightU, float lightV,
              float cell);
        void battle(Texture art, Texture mask, Texture blasts, float time, float strength, int count, float[] ends,
              float[] colours);
        LobbyBoardPreview.Inset preview(BoardCamera camera, BoardSource.Frame frame, BoardSource.UiPreferences preferences);
    }

    /** Shared window theme. Scenes on the GPU thread borrow its fonts and skin until the scene ends. */
    public static UiTheme theme() { return skin().uiTheme(); }

    /** Clear the scene behind the stage on this frame. */
    public static void clear(float r, float g, float b) { desktop.clear(r, g, b); }

    /** Request timing for this frame and return the last completed draw in nanoseconds, or zero if unavailable. */
    public static long gpuNanos() { return desktop.gpuNanos(); }

    /** Save the frame being drawn. The callback runs on the render thread after the request completes. */
    public static void capture(File destination, Runnable then) { desktop.capture(destination, then); }

    /** Make a scene stage on the GPU thread using the window's batch and input services. */
    public static Stage stage(boolean focusScroll) {
        if (!focusScroll) { return new Stage(desktop.batch(), host()); }
        return new Stage(desktop.batch(), host()) {
            @Override
            public boolean scrolled(float amountX, float amountY) {
                UiKit.focusScrollAt(this, host().pointerX(), host().pointerY());
                return super.scrolled(amountX, amountY);
            }
        };
    }

    /** Write the top-to-bottom RGBA readback directly into the PNG raster. */
    static void savePixels(File shot, int width, int height, ByteBuffer rgba) {
        try {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            var source = rgba.duplicate().order(java.nio.ByteOrder.BIG_ENDIAN).asIntBuffer();
            for (int i = 0; i < pixels.length; i++) { pixels[i] = source.get(i) >>> 8; }
            File file = shot.getAbsoluteFile();
            if (file.getParentFile() != null) {
                file.getParentFile().mkdirs();
            }
            ImageIO.write(image, "png", file);
            LOGGER.info("Shot saved to {}", file);
        } catch (IOException failure) {
            LOGGER.error(failure, "Could not save the shot to {}", shot);
        }
    }

    private static volatile long windowHandle;
    /** A request belongs to one window. Its owner can restore it even while rendering is suspended. */
    private static volatile AtomicBoolean standaloneFocus;
    /** Whether a window ever presented a frame in this run. */
    private static volatile boolean everOpened;
    /** The window's client area in GLFW screen coordinates, followed every frame; null while it is closed. */
    private static volatile Rectangle clientBounds;

    /** Written under {@link #LOCK} by the GPU thread: the scene shown now. */
    private static volatile Scene current;
    // GPU thread only
    private static Screen screen;
    /** The board skin every scene of the window shares ({@link #skin}); disposed with the window. */
    private static GpuBoardSkin skin;
    private static boolean standaloneFocused;
    private static final int[] WINDOW_X = new int[1], WINDOW_Y = new int[1];
    private static final int[] WINDOW_WIDTH = new int[1], WINDOW_HEIGHT = new int[1];
    private static GpuWindowBounds normalBounds;
    private static GpuWindowBounds publishedBounds;
    private static int framesSinceSave;
    private static volatile boolean boundsKept;

    private GpuHost() {
    }

    /**
     * Any time: stops saving the window's bounds for the rest of the run, so a developer probe that sizes the window
     * leaves the size saved for the next start as it was.
     */
    public static void keepSavedBounds() {
        boundsKept = true;
    }

    /**
     * The window's board skin, which its start screen, lobby and board views share, so glyphs one of them rasterised
     * stay for the next; made at first use and after a palette change. Null off the window's GPU thread (a test's own
     * application), where a scene makes and owns its own ({@link GpuBoardSkin#forScene}).
     */
    static GpuBoardSkin skin() {
        synchronized (LOCK) {
            if (Thread.currentThread() != thread || desktop == null) {
                return null;
            }
        }
        // The palette changed since the last scene (Settings, the UI library): a new skin, as refreshing this one's
        // tokens would leave the textures it replaces undisposed
        if (skin != null && !skin.inPalette()) {
            skin.dispose();
            skin = null;
        }
        if (skin == null) { skin = new GpuBoardSkin(true); }
        return skin;
    }

    /**
     * Any time: whether the window stays open between scenes. MegaMek's own start screen sets it, so the window shows
     * from the greeting to Quit; a game started by MekHQ leaves it off, so its window closes with the game.
     */
    public static void keepOpen(boolean open) {
        keepOpen = open;
    }

    /** Whether the window stays open between scenes. */
    static boolean keepsOpen() {
        return keepOpen;
    }

    /**
     * Any time: what the open window shows when a scene ends and none takes its place, run on the Swing thread after
     * the scene's {@link Scene#ended}; the start screen reopens itself this way. Null leaves the window empty.
     */
    public static void whenIdle(Runnable then) {
        idle = then;
    }

    /**
     * Any thread: shows {@code scene} in the window, opening the window when it is closed, and ends the scene shown
     * now. A scene asked for but not shown yet ends without starting.
     */
    public static void show(Scene scene) {
        Scene replaced;
        synchronized (LOCK) {
            replaced = requested;
            requested = scene;
            if (thread == null) {
                startThread();
            }
            if (replaced == scene || current == replaced) {
                // The GPU thread ends the shown one as it switches
                replaced = null;
            }
        }
        if (replaced != null) {
            replaced.ended(null);
        }
    }

    /**
     * Any thread: ends {@code scene} if it shows or is about to. The window then waits for the next scene, or closes
     * when it doesn't stay open. Nothing when another scene has taken its place.
     */
    public static void end(Scene scene) {
        boolean pending;
        boolean empty;
        synchronized (LOCK) {
            if (requested != scene) {
                return;
            }
            requested = null;
            pending = current != scene;
            empty = current == null;
        }
        if (pending) {
            scene.ended(null);
            if (empty) {
                // No shown scene stops in its place, which would bring the idle scene back
                SwingUtilities.invokeLater(GpuHost::idled);
            }
        }
        // Wakes the loop when it renders on demand
        post(() -> { });
    }

    /** Any thread: whether {@code scene} is the one asked for, shown or about to be. */
    public static boolean isShowing(Scene scene) {
        return wanted() == scene;
    }

    private static Scene wanted() {
        synchronized (LOCK) {
            return requested;
        }
    }

    /** Any thread: whether the window is open or opening. */
    public static boolean isOpen() {
        synchronized (LOCK) {
            return thread != null;
        }
    }

    /** GPU thread, after GLFW events have been dispatched. */
    static boolean focused() { return standaloneFocused; }

    /** Whether a window ever opened in this run. */
    static boolean everOpened() {
        return everOpened;
    }

    /** A direct connection can present a board before any desktop scene. */
    static void windowOpened() {
        everOpened = true;
        LauncherReadySignal.nativeWindowOpened();
    }

    /** Publish the standalone window's task queue only while it owns this host's GPU thread. */
    static void standaloneTasks(Executor queue) {
        synchronized (LOCK) {
            if (Thread.currentThread() == thread && current != null) {
                tasks = queue;
            }
        }
    }

    /** Any thread: runs {@code work} on the GPU thread before the next frame, or drops it while closed. */
    public static void post(Runnable work) {
        Executor queue = tasks;
        if (queue != null) {
            queue.execute(work);
        }
    }

    /** The open window's client area in GLFW screen coordinates, or null while it is closed. */
    static Rectangle clientBounds() {
        return clientBounds;
    }

    /**
     * The open window's client area in Swing's coordinates, or null while it is closed: the area a dialog of a hidden
     * Swing frame should size and centre itself by while the window shows in its place.
     */
    public static Rectangle swingClientBounds() {
        Rectangle bounds = clientBounds;
        return bounds == null ? null : GpuStartWindow.toSwing(bounds);
    }

    /** Any thread: brings the window to the front and gives it the keyboard. */
    public static void focus() {
        AtomicBoolean request = standaloneFocus;
        if (request != null) { request.set(true); }
    }

    /** GPU thread. Only the live client registers a window, so an offscreen check stays hidden. */
    static void beginStandaloneWindow(long handle, GpuWindowBounds bounds) {
        windowHandle = handle;
        normalBounds = publishedBounds = bounds;
        framesSinceSave = 0;
        standaloneFocused = false;
        standaloneFocus = new AtomicBoolean();
    }

    /** Pump after native events, before waiting for a drawable frame or servicing the HUD queue. */
    static void standaloneEvents() {
        AtomicBoolean request = standaloneFocus;
        if (request == null) { return; }
        long handle = windowHandle;
        boolean minimized = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_TRUE;
        if (!minimized && GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_VISIBLE) != GLFW.GLFW_TRUE) { return; }
        boolean focused = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
        if (focused != standaloneFocused) {
            standaloneFocused = focused;
            Scene scene = current;
            if (scene != null) {
                if (focused) { scene.focusGained(); }
                else { scene.focusLost(); }
            }
        }
        if (request.get() && request.getAndSet(false) && (minimized || !focused)) {
            if (GLFW.glfwGetPlatform() == GLFW.GLFW_PLATFORM_WAYLAND) {
                GLFW.glfwRequestWindowAttention(handle);
            } else {
                if (minimized) { GLFW.glfwRestoreWindow(handle); }
                GLFW.glfwFocusWindow(handle);
            }
        }
        if (!minimized) { sampleBounds(handle); }
        saveBounds(false);
    }

    static void endStandaloneWindow() {
        standaloneFocus = null;
        try {
            trackBounds(true);
        } finally {
            windowHandle = 0;
            clientBounds = null;
        }
    }

    private static void startThread() {
        Thread started = new Thread(GpuHost::run, "MegaMek-GPU");
        started.setDaemon(true);
        thread = started;
        started.start();
    }

    private static void run() {
        Throwable failure = null;
        try {
            while (true) {
                Scene next = wanted();
                if (next == null && !keepOpen) { return; }
                Runnable loop = next == null ? null : next.standalone();
                if (loop != null) {
                    runStandalone(next, loop);
                } else {
                    Root root = new Root();
                    try {
                        renderer().render(root);
                    } finally {
                        desktop = null;
                        tasks = null;
                    }
                    if (!root.handoff) { return; }
                }
            }
        } catch (RuntimeException | Error error) {
            failure = error;
        } finally {
            var renderer = desktopRenderer;
            desktopRenderer = null;
            if (renderer != null) {
                try {
                    renderer.close();
                } catch (RuntimeException | Error cleanup) {
                    if (failure == null) { failure = cleanup; }
                    else { failure.addSuppressed(cleanup); }
                }
            }
            closed(failure);
        }
    }

    private static void runStandalone(Scene scene, Runnable runner) {
        synchronized (LOCK) {
            if (requested != scene) { return; }
            current = scene;
        }
        try {
            LOGGER.info("Native window scene starts: {}", scene.title());
            runner.run();
        } finally {
            tasks = null;
        }
        // A failed scene remains current until closed() reports its error to the owner.
        synchronized (LOCK) {
            current = null;
            if (requested == scene) { requested = null; }
        }
        scene.ended(null);
        SwingUtilities.invokeLater(GpuHost::idled);
    }

    private static void closed(Throwable failure) {
        Scene shown;
        Scene waiting;
        synchronized (LOCK) {
            shown = current;
            current = null;
            thread = null;
            waiting = requested;
            if (failure != null || waiting == shown) {
                requested = null;
            }
            if (failure == null && waiting != null && waiting != shown) {
                startThread();
                waiting = null;
            }
        }
        if (failure != null) {
            LOGGER.error(failure, "The native window failed");
        }
        if (shown != null) {
            shown.ended(failure);
        }
        if (waiting != null && waiting != shown) {
            waiting.ended(failure);
        }
    }

    /** EDT, after a scene ended: shows the idle scene when the window stays open and nothing else was asked for. */
    private static void idled() {
        Runnable then = idle;
        if (then != null && keepOpen && isOpen() && wanted() == null) {
            then.run();
        }
    }

    static GpuWindowBounds loadBounds() {
        GpuWindowBounds[] bounds = new GpuWindowBounds[1];
        try {
            SwingUtilities.invokeAndWait(() -> bounds[0] = GpuWindowBounds.load(GUIPreferences.getInstance()));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        } catch (java.lang.reflect.InvocationTargetException failure) {
            throw new IllegalStateException(failure.getCause());
        }
        return bounds[0];
    }

    /**
     * Follows the window as the user moves, resizes or maximizes it: its client area every frame, and the bounds to
     * save a few times a second. The normal bounds update only while the window is neither maximized nor
     * minimized, so a maximized window keeps the size it restores to, and a minimized one does not save the far-off
     * position Windows reports for it.
     */
    private static void trackBounds(boolean flush) {
        long handle = windowHandle;
        if (handle == 0) { return; }
        if (GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_FALSE
              && GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_VISIBLE) == GLFW.GLFW_TRUE) {
            sampleBounds(handle);
        }
        saveBounds(flush);
    }

    private static void saveBounds(boolean flush) {
        if (boundsKept || (!flush && ++framesSinceSave < BOUNDS_SAVE_FRAMES)) { return; }
        framesSinceSave = 0;
        GpuWindowBounds saved = normalBounds;
        if (!saved.equals(publishedBounds)) {
            publishedBounds = saved;
            SwingUtilities.invokeLater(() -> saved.save(GUIPreferences.getInstance()));
        }
    }

    private static void sampleBounds(long handle) {
        GLFW.glfwGetWindowSize(handle, WINDOW_WIDTH, WINDOW_HEIGHT);
        int width = WINDOW_WIDTH[0], height = WINDOW_HEIGHT[0];
        if (width <= 0 || height <= 0) { return; }
        GpuWindowBounds normal = normalBounds;
        int x = normal.x(), y = normal.y();
        // Wayland leaves global placement to the compositor, so keep the last known desktop position.
        if (GLFW.glfwGetPlatform() != GLFW.GLFW_PLATFORM_WAYLAND) {
            GLFW.glfwGetWindowPos(handle, WINDOW_X, WINDOW_Y);
            x = WINDOW_X[0];
            y = WINDOW_Y[0];
            Rectangle previous = clientBounds;
            if (previous == null || previous.x != x || previous.y != y
                  || previous.width != width || previous.height != height) {
                clientBounds = new Rectangle(x, y, width, height);
            }
        }

        // Fullscreen keeps the windowed bounds it returns to, which are also what the next start opens.
        if (boundsKept || GLFW.glfwGetWindowMonitor(handle) != 0) { return; }
        boolean maximized = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_MAXIMIZED) == GLFW.GLFW_TRUE;
        if (maximized) {
            if (!normal.maximized()) {
                normalBounds = new GpuWindowBounds(normal.x(), normal.y(), normal.width(), normal.height(), true);
            }
        } else if (normal.maximized() || x != normal.x() || y != normal.y()
              || width != normal.width() || height != normal.height()) {
            normalBounds = new GpuWindowBounds(x, y, width, height, false);
        }
    }

    /** GPU thread: the window's tooltips show after the delay the player set. */
    static void tooltipDelay() {
        megamek.client.ui.toolkit.UiTip.setDelay(Math.max(0, GUIPreferences.getInstance().getTooltipDelay()) / 1000f);
    }

    /** Hands each of the window's frames to the scene and switches scenes between frames. */
    static final class Root {
        private boolean handoff;

        boolean hidden() { return current != null && current.hidden(); }

        boolean closeRequested() {
            if (current == null) { return !keepOpen; }
            current.closeRequested();
            return false;
        }

        void create() {
            tasks = host().tasks();
            tooltipDelay();
        }

        void resize(int width, int height) {
            if (screen != null && width > 0 && height > 0) { screen.resize(width, height); }
        }

        /** Allow cancellation and board handoff even while a minimized window has no framebuffer. */
        boolean advanceScene(boolean drawable) {
            if (current != null && current != wanted()) {
                stop();
            }
            if (current == null) {
                Scene next = wanted();
                if (next != null && next.standalone() != null) {
                    // Leave this request pending. A cancellation during disposal must never start its runner.
                    trackBounds(true);
                    handoff = true;
                    host().exit();
                    return false;
                }
                if (next != null && !drawable) { return false; }
                synchronized (LOCK) {
                    if (requested != next) { return false; }
                    current = next;
                }
                if (next != null) {
                    start(next);
                } else if (!keepOpen) {
                    host().exit();
                    return false;
                }
            }
            return true;
        }

        void render() {
            if (!advanceScene(true)) { return; }
            if (screen != null) { screen.render(); }
            else { desktop.clear(.045f, .065f, .075f); }
        }

        private void start(Scene scene) {
            LOGGER.info("Native window scene starts: {}", scene.title());
            host().input(null);
            host().frameCap(GpuBoardWindow.DEFAULT_VSYNC ? 0 : 60);
            GLFW.glfwSetWindowTitle(windowHandle, scene.title());
            scene.started(windowHandle);
            screen = scene.screen();
            screen.create();
            int width = host().width(), height = host().height();
            if (width > 0 && height > 0) { screen.resize(width, height); }
        }

        private void stop() {
            Scene scene = current;
            LOGGER.info("Native window scene ends: {}", scene.title());
            Throwable failure = null;
            try {
                releaseScreen();
            } catch (RuntimeException | LinkageError disposal) {
                failure = disposal;
            }
            synchronized (LOCK) {
                current = null;
                if (failure != null && requested == scene) { requested = null; }
            }
            scene.ended(failure);
            SwingUtilities.invokeLater(GpuHost::idled);
        }

        private void releaseScreen() {
            Screen ending = screen;
            screen = null;
            try {
                if (ending != null) {
                    try { ending.pause(); }
                    finally { ending.dispose(); }
                }
            } finally {
                host().input(null);
            }
        }

        /** Release the screen before the device. On failure the host still owes the scene its notification. */
        void releaseDesktop() {
            try {
                releaseScreen();
            } finally {
                if (skin != null) {
                    var old = skin;
                    skin = null;
                    old.dispose();
                }
            }
        }
    }
}
