/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.ApplicationListener;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Window;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3WindowAdapter;
import com.badlogic.gdx.graphics.Cubemap;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture3D;
import com.badlogic.gdx.graphics.TextureArray;
import com.badlogic.gdx.graphics.glutils.GLFrameBuffer;
import com.badlogic.gdx.graphics.glutils.HdpiUtils;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.GdxRuntimeException;
import megamek.MegaMek;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.gdx.DisplayScale;
import megamek.client.ui.gdx.GdxBatch;
import megamek.client.ui.gdx.GdxHost;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTheme;
import megamek.client.ui.util.LauncherReadySignal;
import megamek.client.ui.util.ScreenFit;
import megamek.client.ui.widgets.Affine;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Drawable;
import megamek.client.ui.widgets.Host;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TransformDrawable;
import megamek.logging.MMLogger;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * MegaMek's one native (libGDX) window. It runs one scene at a time (the start screen, a game's board, the map
 * editor, a map preview or the UI library). OpenGL scenes share their window and context. A standalone scene
 * takes the GPU thread after that window closes and releases its own window before the next scene starts.
 * When MegaMek runs its own start screen the window stays open from the greeting to Quit ({@link #keepOpen}); without
 * it (a game MekHQ starts) the window opens with a scene and closes when the scene ends, as before.
 *
 * <p>Scenes are asked for on any thread and switch on the GPU thread, between frames: the old scene's listener is
 * paused and disposed, the shared OpenGL state is reset, and the new scene's listener is created and sized. A scene
 * that fails ends with the failure; the window stays for the next scene.</p>
 *
 * <p>Other programs of the suite (MekHQ) host their own scenes through the public part: a {@link Scene}, shown with
 * {@link #show} and ended with {@link #end}, work handed to its GPU thread with {@link #post}, and
 * {@link GpuSceneDialogs} for the Swing dialogs it opens over the window. A scene never touches its program's model
 * on the GPU thread; it draws snapshots its Swing thread posts.</p>
 */
public final class GpuHost {
    private static final MMLogger LOGGER = MMLogger.create(GpuHost.class);
    /** Frames between saves of the window's bounds. */
    private static final int BOUNDS_SAVE_FRAMES = 15;

    /** What runs in the window. The callbacks other than {@link #ended} run on the GPU thread. */
    public interface Scene {
        /** GPU thread: the listener that draws the scene, made as the scene starts. */
        ApplicationListener listener();

        /**
         * A pure getter. The optional runner owns its window until it returns and must observe cancellation via
         * {@link GpuHost#isShowing}. Release its backend even on failure so the regular listener can take over.
         */
        default Runnable standalone() { return null; }

        /** The window's title while the scene shows. */
        String title();

        /** GPU thread, before the listener is created: the window the scene shows in. */
        default void started(long windowHandle) { }

        /** GPU thread: the window's close box was clicked. The window never closes by itself. */
        void closeRequested();

        /** GPU thread: the window took the focus. */
        default void focusGained() { }

        /** GPU thread: the window lost the focus. */
        default void focusLost() { }

        /** Whether the scene is a board view (a game, the editor, a map preview): the shader warm-up waits meanwhile. */
        default boolean board() { return false; }

        /** GPU thread: whether the scene shows its own marker while programs link (the editor's), so the window's doesn't. */
        default boolean marksLinks() { return false; }

        /**
         * Any thread: the scene has ended, its listener disposed if it was ever created; {@code failure} when it
         * ended because it failed, null otherwise. Runs once, and without OpenGL.
         */
        void ended(Throwable failure);
    }

    private static final Object LOCK = new Object();
    /** Guarded by {@link #LOCK}: the scene asked for, which the GPU thread shows next; null for none. */
    private static Scene requested;
    /** Guarded by {@link #LOCK}: the GPU thread, or null while the window is closed. */
    private static Thread thread;
    private static volatile boolean keepOpen;
    private static volatile Runnable idle;
    private static volatile Application application;
    /** Owns native resources across desktop and board scenes for the lifetime of this GPU thread. */
    interface DesktopRenderer extends AutoCloseable {
        void render(Root root);
        void play(GpuBoardWindow game);
        @Override void close();
    }

    static volatile DesktopRenderer desktopRenderer = renderer();
    static Desktop desktop;
    /** The Vulkan window's services while one is open. The OpenGL fallback reaches its window through libGDX. */
    static Host window;

    /** Held keys, clipboard and pointer shape of the window that new stages belong to. */
    static Host host() { return window != null ? window : GdxHost.INSTANCE; }

    /** Suite hosts can open a battle without invoking MegaMek's launcher. Discover the packaged
     * Vulkan renderer here so every desktop starts with the same provider. */
    private static DesktopRenderer renderer() {
        GpuGraphicsCard.prepare();
        if ("opengl".equalsIgnoreCase(System.getProperty(MegaMek.RENDERER_PROPERTY))) { return null; }
        try {
            return ServiceLoader.load(DesktopRenderer.class, GpuHost.class.getClassLoader()).findFirst().orElse(null);
        } catch (ServiceConfigurationError | LinkageError failure) {
            LOGGER.warn(failure, "Vulkan renderer unavailable, using OpenGL");
            return null;
        }
    }

    interface Desktop {
        Batch batch();
        void clear(float r, float g, float b);
        void capture(java.io.File destination);
        void stars(float[] data, float[] view, float[] projection, float near, float far, float build, float fade);
        void hologram(Texture art, int width, int height, float time, float reveal, float[] tint);
        void ambience(Texture mask, int width, int height, float time, float strength, float lightU, float lightV,
              float cell);
        void battle(Texture art, Texture mask, Texture blasts, float time, float strength, int count, float[] ends,
              float[] colours);
        LobbyBoardPreview.Inset preview(BoardCamera camera, BoardSource.Frame frame, BoardSource.UiPreferences preferences);
    }

    /** After an OpenGL offscreen pass, the stage draws to the whole of its window again. Vulkan has no such state. */
    static void windowViewport(Stage stage) {
        if (window == null) { HdpiUtils.glViewport(0, 0, stage.screenWidth(), stage.screenHeight()); }
    }

    /** Keep each scene's widget tree and the lobby's scroll focus identical across hosts. */
    static Stage stage(boolean focusScroll) {
        GdxBatch own = desktop == null ? new GdxBatch() : null;
        return new Stage(own != null ? own : desktop.batch(), host()) {
            @Override
            public boolean scrolled(float amountX, float amountY) {
                if (focusScroll) { UiKit.focusScrollAt(this, Gdx.input.getX(), Gdx.input.getY()); }
                return super.scrolled(amountX, amountY);
            }

            @Override
            public void dispose() {
                super.dispose();
                if (own != null) { own.dispose(); }
            }
        };
    }

    static void clear(float r, float g, float b) {
        if (desktop != null) { desktop.clear(r, g, b); }
        else {
            Gdx.gl.glClearColor(r, g, b, 1);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT | GL20.GL_STENCIL_BUFFER_BIT);
        }
    }
    private static volatile long windowHandle;
    /** A request belongs to one window. Its owner can restore it even while rendering is suspended. */
    private static volatile AtomicBoolean standaloneFocus;
    /** Whether a window ever opened in this run; a failure before then means OpenGL itself could not start. */
    private static volatile boolean everOpened;
    /** The window's client area in GLFW screen coordinates, followed every frame; null while it is closed. */
    private static volatile Rectangle clientBounds;

    /** Written under {@link #LOCK} by the GPU thread: the scene shown now. */
    private static volatile Scene current;
    // GPU thread only
    private static ApplicationListener listener;
    /** The board skin every scene of the window shares ({@link #skin}); disposed with the window. */
    private static GpuBoardSkin skin;
    /** The board asset library every scene of the window shares ({@link #assets}); disposed with the window. */
    private static GpuAssets assets;
    /** Shows over every scene while programs link in the background; made when it first shows. */
    private static LinkMarker marker;
    private static boolean standaloneFocused;
    private static final int[] WINDOW_X = new int[1], WINDOW_Y = new int[1];
    private static final int[] WINDOW_WIDTH = new int[1], WINDOW_HEIGHT = new int[1];
    private static GpuWindowBounds startBounds;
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
    static void keepSavedBounds() {
        boundsKept = true;
    }

    /**
     * The window's board skin, which its start screen, lobby and board views share, so glyphs one of them rasterised
     * stay for the next; made at first use and after a palette change. Null off the window's GPU thread (a test's own
     * application), where a scene makes and owns its own ({@link GpuBoardSkin#forScene}).
     */
    static GpuBoardSkin skin() {
        synchronized (LOCK) {
            if (Thread.currentThread() != thread || desktop == null && !(application instanceof Lwjgl3Application)) {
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
     * The window's board asset library (the materials and their arrays, the models, kits and textures: nothing of one
     * board), which its lobby preview, map previews, editor and games share, so a scene after the first decodes and
     * uploads none of them again; made at first use, dropped by an asset reload and while the start screen shows
     * ({@link #discardAssets}). Null off the window's GPU thread (a test's own application, the shader warm-up),
     * where a terrain makes and owns its own.
     */
    static GpuAssets assets() {
        synchronized (LOCK) {
            if (Thread.currentThread() != thread || !(application instanceof Lwjgl3Application)) { return null; }
        }
        if (assets == null) { assets = new GpuAssets(); }
        return assets;
    }

    /**
     * The window's GPU thread, at an asset reload or as the start screen shows: disposes its library; the next terrain
     * makes it from the files.
     */
    static void discardAssets() {
        synchronized (LOCK) {
            if (Thread.currentThread() != thread) { return; }
        }
        if (assets != null) {
            assets.dispose();
            assets = null;
        }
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
        if (scene.board()) {
            // Its board's links come first: the warm-up ends now, not when the scene starts.
            GpuShaderWarmup.showing(true);
        }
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
        Application app = application;
        if (app != null) {
            // Wakes the loop when it renders on demand
            app.postRunnable(() -> { });
        }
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

    /** GPU thread: the shown scene's listener, or null between scenes; {@code Gdx.app}'s listener is the host's. */
    static ApplicationListener sceneListener() {
        return listener;
    }

    /** GPU thread: the scene's own input processor when {@code processor} is the host's guard in front of it. */
    static InputProcessor unguarded(InputProcessor processor) {
        return processor == Root.GUARD ? Root.sceneInput : processor;
    }

    /** Whether a window ever opened in this run. */
    static boolean everOpened() {
        return everOpened;
    }

    /** A direct connection can present a board before any desktop scene. */
    static void windowOpened() {
        everOpened = true;
        LauncherReadySignal.nativeWindowOpened();
    }

    /** Publish the standalone window's event queue only while it owns this host's GPU thread. */
    static void standaloneApplication(Application app) {
        synchronized (LOCK) {
            if (Thread.currentThread() == thread && current != null && !(application instanceof Lwjgl3Application)) {
                application = app;
            }
        }
    }

    /** Any thread: runs {@code work} on the GPU thread before the next frame, or drops it while closed. */
    public static void post(Runnable work) {
        Application app = application;
        if (app != null) {
            app.postRunnable(work);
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
        if (request != null) {
            request.set(true);
            return;
        }
        if (!(application instanceof Lwjgl3Application)) { return; }
        post(() -> {
            if (Gdx.graphics instanceof Lwjgl3Graphics graphics) {
                Lwjgl3Window window = graphics.getWindow();
                window.setVisible(true);
                if (window.isIconified()) {
                    window.restoreWindow();
                }
                window.focusWindow();
            }
        });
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
        try (var renderer = desktopRenderer) {
            while (true) {
                Scene next = wanted();
                if (next == null && !keepOpen) { return; }
                Runnable standalone = next == null ? null : next.standalone();
                if (standalone != null && runStandalone(next, standalone)) { continue; }
                Root root = new Root(standalone == null ? null : next);
                if (desktopRenderer != null && (next == null || !next.board())) {
                    try {
                        desktopRenderer.render(root);
                    } catch (RuntimeException | LinkageError desktopFailure) {
                        // First presentation can fail long after listener.create(). Keep an active request
                        // alive for OpenGL without sending an intervening ended(null) to the lobby.
                        fallback(desktopFailure);
                        if (current != null) { finishStandalone(current, true); }
                        continue;
                    } finally {
                        desktop = null;
                        application = null;
                    }
                } else {
                    if (desktopRenderer != null) { desktopRenderer.close(); }
                    OpenGlWindow.run(root);
                }
                if (!root.handoff) { return; }
            }
        } catch (VirtualMachineError error) {
            // Do not allocate another context or ask GLFW for diagnostics after exhausting JVM resources.
            failure = error;
        } catch (RuntimeException | Error error) {
            failure = error;
            try {
                String detail = GpuGlsl.glfwError();
                if (!detail.isEmpty()) {
                    failure = new GdxRuntimeException(detail, error);
                }
            } catch (RuntimeException | LinkageError diagnosticFailure) {
                error.addSuppressed(diagnosticFailure);
            }
        } finally {
            closed(failure);
        }
    }

    /** Retry the same request once, then stay on the working backend across future scene changes. */
    private static void fallback(Throwable failure) {
        var renderer = desktopRenderer;
        desktopRenderer = null;
        try {
            if (renderer != null) { renderer.close(); }
        } catch (RuntimeException | LinkageError disposal) {
            failure.addSuppressed(disposal);
        }
        LOGGER.warn(failure, "Vulkan failed, using OpenGL for the rest of this session");
    }

    /** On a failed standalone launch, let the regular listener retry the still active scene. */
    private static boolean runStandalone(Scene scene, Runnable runner) {
        synchronized (LOCK) {
            if (requested != scene) { return true; }
            current = scene;
        }
        boolean failed = false;
        try {
            LOGGER.info("Standalone window scene starts: {}", scene.title());
            runner.run();
        } catch (RuntimeException | LinkageError failure) {
            if (scene.board()) { fallback(failure); }
            else { LOGGER.warn(failure, "Standalone window failed, retrying with the regular listener"); }
            failed = true;
        } finally {
            application = null;
        }
        return finishStandalone(scene, failed);
    }

    private static boolean finishStandalone(Scene scene, boolean failed) {
        synchronized (LOCK) {
            current = null;
            if (requested == scene) {
                if (failed || scene.standalone() == null) { return false; }
                requested = null;
            }
        }
        scene.ended(null);
        SwingUtilities.invokeLater(GpuHost::idled);
        return true;
    }

    /** Resolve the desktop OpenGL backend only when a launch actually selects it. */
    private static final class OpenGlWindow extends Lwjgl3WindowAdapter {
        static void run(Root root) {
            try {
                startBounds = loadBounds();
                normalBounds = startBounds;
                publishedBounds = startBounds;
                framesSinceSave = 0;
                Lwjgl3ApplicationConfiguration configuration = GpuBoardWindow.configuration(true);
                configuration.setWindowedMode(startBounds.width(), startBounds.height());
                if (!startBounds.centred()) {
                    configuration.setWindowPosition(startBounds.x(), startBounds.y());
                }
                configuration.setMaximized(startBounds.maximized());
                // The start screen's hex reveal draws through a stencil mask; no multisampling, which the board's blits
                // to the window could not resolve into
                configuration.setBackBufferConfig(8, 8, 8, 8, 24, 8, 0);
                configuration.setWindowListener(new OpenGlWindow());
                new Lwjgl3Application(root, configuration);
            } finally {
                releaseWindow();
            }
        }

        @Override
        public void created(Lwjgl3Window window) {
            GpuGlsl.detect();
            GpuShaderWarmup.open();
            GpuNativeDialogOwner.Win32.useWindowIconsForClass(window.getWindowHandle());
            fitOnScreen(window);
            windowHandle = window.getWindowHandle();
            windowOpened();
        }

        @Override
        public void focusGained() {
            if (current != null) {
                current.focusGained();
            }
        }

        @Override
        public void focusLost() {
            if (current != null) {
                current.focusLost();
            }
        }

        @Override
        public boolean closeRequested() {
            if (current != null) {
                current.closeRequested();
                return false;
            }
            return !keepOpen;
        }
    }

    /**
     * Drops an ended application from libGDX's managed GL resources. libGDX keeps them in static maps keyed by the
     * application, to rebuild them after a lost context (Android); desktop GL never loses it, and nothing else removes
     * an ended application's entries, which would keep it, its window and its last scene.
     */
    public static void forget(Application ended) {
        ShaderProgram.clearAllShaderPrograms(ended);
        Mesh.clearAllMeshes(ended);
        com.badlogic.gdx.graphics.Texture.clearAllTextures(ended);
        Cubemap.clearAllCubemaps(ended);
        TextureArray.clearAllTextureArrays(ended);
        Texture3D.clearAllTextureArrays(ended);
        GLFrameBuffer.clearAllFrameBuffers(ended);
    }

    /** The LWJGL3 loop has already disposed its window and terminated GLFW before another backend starts. */
    private static void releaseWindow() {
        Application ended = application;
        application = null;
        if (ended != null) {
            forget(ended);
            if (Gdx.app == ended) {
                Gdx.app = null;
                Gdx.graphics = null;
                Gdx.input = null;
                Gdx.audio = null;
                Gdx.files = null;
                Gdx.net = null;
                Gdx.gl = Gdx.gl20 = null;
                Gdx.gl30 = Gdx.gl31 = Gdx.gl32 = null;
                org.lwjgl.opengl.GL.setCapabilities(null);
                // LWJGL3 frees its error callback. Do not wrap or invoke that address on the next GLFW init.
                GLFW.nglfwSetErrorCallback(0);
            }
        }
        windowHandle = 0;
        clientBounds = null;
        listener = null;
        // Disposed by Root.dispose, unless the window failed: its textures then went with the OpenGL context
        skin = null;
        assets = null;
        marker = null;
        // No menu shows now (MekHQ goes on without the window): nothing warms until a window opens again.
        GpuShaderWarmup.close();
    }

    /** The window's thread, as it ends: ends the scenes it leaves, or opens it again for one asked for meanwhile. */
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
     * A window saved on a monitor that has since been unplugged, or moved off the desktop, comes back onto the nearest
     * monitor's work area. A centred window needs no check.
     */
    private static void fitOnScreen(Lwjgl3Window window) {
        if (startBounds.centred()) {
            return;
        }
        var fitted = ScreenFit.fit(startBounds.rectangle(), GpuWindowBounds.workAreas());
        if (fitted.equals(startBounds.rectangle())) {
            return;
        }
        LOGGER.info("The window saved at {} is off screen; moved to {}", startBounds.rectangle(), fitted);
        long handle = window.getWindowHandle();
        boolean maximized = startBounds.maximized();
        if (maximized) {
            window.restoreWindow();
        }
        GLFW.glfwSetWindowSize(handle, fitted.width, fitted.height);
        window.setPosition(fitted.x, fitted.y);
        if (maximized) {
            window.maximizeWindow();
        }
        normalBounds = new GpuWindowBounds(fitted.x, fitted.y, fitted.width, fitted.height, maximized);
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
        megamek.client.ui.gdx.UiTip.setDelay(Math.max(0, GUIPreferences.getInstance().getTooltipDelay()) / 1000f);
    }

    /** The window's listener: hands each frame to the scene and switches scenes between frames. */
    static final class Root implements ApplicationListener {
        /** The scene's own input, which {@link #GUARD} passes events to. */
        private static InputProcessor sceneInput;
        private static final InputProcessor GUARD = new Guard();
        private Scene fallback;
        private boolean handoff;

        boolean closeRequested() {
            if (current == null) { return !keepOpen; }
            current.closeRequested();
            return false;
        }

        Root(Scene fallback) {
            this.fallback = fallback;
        }

        @Override
        public void create() {
            // Before any screen or worker builds a material: attribute types take their bits in one fixed order.
            GpuAttributeTypes.registerAll();
            application = Gdx.app;
            // Its one program links as the window opens, never beside a board's frames.
            if (desktop == null) { marker = new LinkMarker(); }
            tooltipDelay();
        }

        @Override
        public void resize(int width, int height) {
            if (listener != null && width > 0 && height > 0) {
                try {
                    listener.resize(width, height);
                } catch (RuntimeException | LinkageError failure) {
                    if (desktop != null) { throw failure; }
                    stop(failure);
                }
            }
        }

        /** Allow cancellation and board handoff even while a minimized window has no framebuffer. */
        boolean advanceScene(boolean drawable) {
            if (current != null && current != wanted()) {
                stop(null);
            }
            if (current == null) {
                Scene next = wanted();
                if (next != null && next != fallback && (next.standalone() != null
                      || (desktop != null ? next.board() : desktopRenderer != null && !next.board()))) {
                    // Leave this request pending. A cancellation during disposal must never start its runner.
                    trackBounds(true);
                    handoff = true;
                    Gdx.app.exit();
                    return false;
                }
                if (next != null && !drawable) { return false; }
                synchronized (LOCK) {
                    if (requested != next) { return false; }
                    current = next;
                }
                fallback = null;
                if (next != null) {
                    start(next);
                } else if (!keepOpen) {
                    Gdx.app.exit();
                    return false;
                }
            }
            return true;
        }

        @Override
        public void render() {
            if (!advanceScene(true)) { return; }
            if (desktop == null) { trackBounds(false); }
            if (listener != null) {
                try {
                    listener.render();
                } catch (RuntimeException | LinkageError failure) {
                    if (desktop != null) { throw failure; }
                    stop(failure);
                }
            }
            if (listener == null) {
                clear(.045f, .065f, .075f);
            }
            if (desktop == null) {
                GpuShaderWarmup.frame();
                marker.render(current);
            }
            guardInput();
        }

        private void start(Scene scene) {
            LOGGER.info("Native window scene starts: {}", scene.title());
            if (desktop == null) {
                GpuShaderWarmup.showing(scene.board());
                resetGl();
            }
            Gdx.input.setInputProcessor(null);
            sceneInput = null;
            Gdx.graphics.setForegroundFPS(GpuBoardWindow.DEFAULT_VSYNC ? 0 : 60);
            if (desktop != null) {
                GLFW.glfwSetWindowTitle(windowHandle, scene.title());
            } else if (Gdx.graphics instanceof Lwjgl3Graphics graphics) {
                graphics.getWindow().setTitle(scene.title());
            }
            try {
                scene.started(windowHandle);
                listener = scene.listener();
                listener.create();
                if (Gdx.graphics.getWidth() > 0 && Gdx.graphics.getHeight() > 0) {
                    listener.resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
                }
            } catch (RuntimeException | LinkageError failure) {
                if (desktop != null) { throw failure; }
                stop(failure);
            }
        }

        /** Ends the current scene, with {@code failure} when it failed; a failed scene is not shown again. */
        private void stop(Throwable failure) {
            Scene scene = current;
            if (scene != null) {
                LOGGER.info("Native window scene ends: {}", scene.title());
            }
            try {
                releaseListener();
            } catch (RuntimeException | LinkageError disposal) {
                if (failure == null) { failure = disposal; }
                else { failure.addSuppressed(disposal); }
            }
            if (desktop == null) { resetGl(); }
            synchronized (LOCK) {
                current = null;
                if (failure != null && requested == scene) {
                    requested = null;
                }
            }
            if (scene != null) {
                scene.ended(failure);
                SwingUtilities.invokeLater(GpuHost::idled);
            }
        }

        private void releaseListener() {
            ApplicationListener ending = listener;
            listener = null;
            try {
                if (ending != null) {
                    try { ending.pause(); }
                    finally { ending.dispose(); }
                }
            } finally {
                Gdx.input.setInputProcessor(null);
                sceneInput = null;
            }
        }

        /** Keeps the scene's input behind the guard, whichever processor the scene set last. */
        private void guardInput() {
            InputProcessor input = Gdx.input.getInputProcessor();
            if (input != GUARD) {
                sceneInput = input;
                Gdx.input.setInputProcessor(GUARD);
            }
        }

        @Override
        public void pause() {
            if (listener != null) {
                listener.pause();
            }
        }

        @Override
        public void resume() {
            if (listener != null) {
                listener.resume();
            }
        }

        @Override
        public void dispose() {
            if (current != null) {
                stop(null);
            }
            releaseAssets();
        }

        /** On a Vulkan failure the host still owns the request until it retries or reports the failure. */
        void releaseDesktop() {
            try { releaseListener(); }
            finally { releaseAssets(); }
        }

        private void releaseAssets() {
            // The shared skin's textures go with the window's OpenGL context, and the asset library's.
            if (skin != null) {
                skin.dispose();
                skin = null;
            }
            if (assets != null) {
                assets.dispose();
                assets = null;
            }
            if (marker != null) {
                marker.dispose();
                marker = null;
            }
        }

        /** Passes input to the scene, whichever processor it set last. */
        private static final class Guard extends InputAdapter {
            private InputProcessor target() {
                return sceneInput;
            }

            @Override
            public boolean keyDown(int keycode) {
                InputProcessor target = target();
                return target != null && target.keyDown(keycode);
            }

            @Override
            public boolean keyUp(int keycode) {
                InputProcessor target = target();
                return target != null && target.keyUp(keycode);
            }

            @Override
            public boolean keyTyped(char character) {
                InputProcessor target = target();
                return target != null && target.keyTyped(character);
            }

            @Override
            public boolean touchDown(int screenX, int screenY, int pointer, int button) {
                InputProcessor target = target();
                return target != null && target.touchDown(screenX, screenY, pointer, button);

            }

            @Override
            public boolean touchUp(int screenX, int screenY, int pointer, int button) {
                InputProcessor target = target();
                return target != null && target.touchUp(screenX, screenY, pointer, button);
            }

            @Override
            public boolean touchCancelled(int screenX, int screenY, int pointer, int button) {
                InputProcessor target = target();
                return target != null && target.touchCancelled(screenX, screenY, pointer, button);
            }

            @Override
            public boolean touchDragged(int screenX, int screenY, int pointer) {
                InputProcessor target = target();
                return target != null && target.touchDragged(screenX, screenY, pointer);
            }

            @Override
            public boolean mouseMoved(int screenX, int screenY) {
                InputProcessor target = target();
                return target != null && target.mouseMoved(screenX, screenY);
            }

            @Override
            public boolean scrolled(float amountX, float amountY) {
                InputProcessor target = target();
                return target != null && target.scrolled(amountX, amountY);
            }
        }
    }

    /**
     * The window's marker while programs link in the background (the shader warm-up, the link helper, a board's links
     * deferred beside its frames): the editor's spinner (GpuBoardEditor), translucent in the window's corner over any
     * scene. It takes no input; the editor shows its own in its place.
     */
    private static final class LinkMarker implements Disposable {
        /** Stage units, and the editor's marker's timing: quick work never flashes it. */
        private static final float SIZE = 24, MARGIN = 12, SHOW = .3f, HIDE = .25f, OPACITY = .6f;
        private final GpuDisplayScale displayScale = new GpuDisplayScale();
        private final IntBuffer viewport = BufferUtils.newIntBuffer(16);
        private final ByteBuffer depthMask = BufferUtils.newByteBuffer(16);
        private static final int[] CAPABILITIES = { GL20.GL_DEPTH_TEST, GL20.GL_SCISSOR_TEST, GL20.GL_STENCIL_TEST,
              GL20.GL_BLEND, GpuLinearOverlay.FRAMEBUFFER_SRGB };
        private final boolean[] enabled = new boolean[CAPABILITIES.length];
        private final GdxBatch batch = new GdxBatch(1, null);
        private final Affine view = new Affine();
        private int unlinked = GpuShaderProvider.unlinkedDraws();
        private float busyFor, idleFor, angle;
        /** It failed once: the scenes go on without it. */
        private boolean broken;

        /** GPU thread, after the scene's frame. */
        void render(Scene scene) {
            float delta = Gdx.graphics.getDeltaTime();
            int skipped = GpuShaderProvider.unlinkedDraws();
            GpuLinkHelper helper = GpuGlsl.linkHelper;
            boolean busy = skipped != unlinked || GpuShaderWarmup.busy() || helper != null && helper.busy();
            unlinked = skipped;
            if (busy) {
                busyFor += delta;
                idleFor = 0;
            } else if ((idleFor += delta) > HIDE) {
                busyFor = 0;
            }
            angle = (angle - 360 * delta) % 360;
            if (broken || busyFor <= SHOW || scene != null && scene.marksLinks()) {
                return;
            }
            try {
                // The scenes' own skin as it is: skin() would replace one from another palette under the scene.
                GpuBoardSkin shared = skin;
                if (shared != null && shared.skin.has("icon-progress", Drawable.class)
                      && shared.skin.getDrawable("icon-progress") instanceof TransformDrawable icon) {
                    draw(icon);
                }
            } catch (RuntimeException | LinkageError failure) {
                broken = true;
                LOGGER.warn(failure, "The window's shader marker failed; it stays hidden");
            }
        }

        /** Over whatever the scene left bound and enabled, which it gets back. */
        private void draw(TransformDrawable icon) {
            GL20 gl = Gdx.gl;
            int drawing = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            int reading = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            gl.glGetIntegerv(GL20.GL_VIEWPORT, viewport);
            gl.glGetBooleanv(GL20.GL_DEPTH_WRITEMASK, depthMask);
            for (int i = 0; i < CAPABILITIES.length; i++) {
                enabled[i] = gl.glIsEnabled(CAPABILITIES[i]);
                gl.glDisable(CAPABILITIES[i]);
            }
            try {
                gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, 0);
                gl.glViewport(0, 0, Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight());
                float width = Gdx.graphics.getWidth(), height = Gdx.graphics.getHeight();
                float size = SIZE * DisplayScale.read(1, displayScale.contentScale()), margin = MARGIN * size / SIZE;
                batch.setProjection(view.setToOrtho(width, height));
                batch.begin();
                batch.setColor(UiTheme.MUTED.r, UiTheme.MUTED.g, UiTheme.MUTED.b, OPACITY);
                icon.draw(batch, width - margin - size, margin, size / 2, size / 2, size, size, 1, 1, angle);
                batch.end();
            } finally {
                for (int i = 0; i < CAPABILITIES.length; i++) {
                    if (enabled[i]) {
                        gl.glEnable(CAPABILITIES[i]);
                    } else {
                        gl.glDisable(CAPABILITIES[i]);
                    }
                }
                gl.glDepthMask(depthMask.get(0) != 0);
                gl.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawing);
                gl.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, reading);
                gl.glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
            }
        }

        @Override
        public void dispose() {
            batch.dispose();
        }
    }

    /** The OpenGL state every scene starts from, whatever the one before left. */
    private static void resetGl() {
        GL20 gl = Gdx.gl;
        gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, 0);
        gl.glViewport(0, 0, Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight());
        gl.glDisable(GL20.GL_BLEND);
        gl.glDisable(GL20.GL_DEPTH_TEST);
        gl.glDisable(GL20.GL_SCISSOR_TEST);
        gl.glDisable(GL20.GL_STENCIL_TEST);
        gl.glDisable(GL20.GL_CULL_FACE);
        gl.glDisable(GpuLinearOverlay.FRAMEBUFFER_SRGB);
        gl.glColorMask(true, true, true, true);
        gl.glDepthMask(true);
        gl.glDepthFunc(GL20.GL_LESS);
        gl.glUseProgram(0);
        gl.glActiveTexture(GL20.GL_TEXTURE0);
        gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
        // A context without sRGB framebuffers reports the disable as an error; it changes nothing there.
        while (gl.glGetError() != GL20.GL_NO_ERROR) {
            // drain
        }
    }
}
