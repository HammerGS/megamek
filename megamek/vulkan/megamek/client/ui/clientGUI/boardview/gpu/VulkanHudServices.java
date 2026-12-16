/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.lang.reflect.Proxy;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.LifecycleListener;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Files;
import com.badlogic.gdx.graphics.Cursor.SystemCursor;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.utils.Clipboard;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.client.ui.gdx.UiCursorCapture;
import org.megamek.render.WindowMetrics;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanWindow;

/** Desktop services used by the existing Scene2D widgets in the standalone Vulkan window. */
final class VulkanHudServices implements AutoCloseable, Clipboard {
    private final VulkanWindow window;
    private final VulkanTarget target;
    private final Thread owner = Thread.currentThread();
    private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    // The libGDX timer unregisters itself on its own thread while the window disposes the same listeners.
    private final CopyOnWriteArrayList<LifecycleListener> lifecycle = new CopyOnWriteArrayList<>();
    private final EnumMap<SystemCursor, Long> cursors = new EnumMap<>(SystemCursor.class);
    private SystemCursor current = SystemCursor.Arrow;
    private SystemCursor widget = SystemCursor.Arrow;
    private final BitSet keys = new BitSet();
    private final BitSet buttons = new BitSet();
    private WindowMetrics metrics;
    private int x, y;
    final GpuFrameRate frameRate = new GpuFrameRate();
    private long frame;
    private float delta;
    private InputProcessor processor;
    int foregroundFps;
    boolean exiting;

    VulkanHudServices(VulkanWindow window, VulkanTarget target, GL20 textures) {
        this.window = window;
        this.target = target;
        metrics = size();
        GdxNativesLoader.load();
        // Scene2D resolves these process-wide. Never replace another window's live backend.
        if (Gdx.app != null || Gdx.gl != null) { throw new IllegalStateException("Another UI host is active"); }
        var application = service(Application.class);
        var graphics = service(UiCursorCapture.GlfwGraphics.class);
        var input = service(Input.class);
        // Scene2D Cell.defaults() and Timer use this object's identity to recognize a new host.
        Gdx.files = new Lwjgl3Files();
        Gdx.gl = Gdx.gl20 = textures;
        Gdx.graphics = graphics;
        Gdx.input = input;
        Gdx.app = application;
        GpuHost.standaloneApplication(application);
    }

    /** Offscreen checks use the same stage and sprite pass with no GLFW window. */
    private WindowMetrics size() {
        return window != null ? window.metrics()
              : new WindowMetrics(target.width(), target.height(), target.width(), target.height(), 1);
    }

    void begin(float elapsed) {
        frame++;
        delta = elapsed;
        metrics = size();
        for (Runnable task; (task = tasks.poll()) != null;) { task.run(); }
    }

    /** On macOS glfw_async can call back on AppKit while the GPU thread is laying out the same Scene2D stage. */
    void input(Runnable event) {
        if (Thread.currentThread() == owner) { event.run(); }
        else { tasks.add(event); }
    }

    void pointer(int px, int py) { x = px; y = py; }
    void button(int button, boolean down) { buttons.set(button, down); }
    WindowMetrics metrics() { return metrics; }

    /** Queue off-thread GLFW events for the same owner that installed this stage's input processor. */
    void desktopInput() {
        long handle = window.handle();
        glfwSetCursorPosCallback(handle, (sender, sx, sy) -> input(() -> {
            desktopPointer(sx, sy);
            if (processor == null) { return; }
            if (buttons.isEmpty()) { processor.mouseMoved(x, y); }
            else { processor.touchDragged(x, y, 0); }
        }));
        double[] cursorX = new double[1], cursorY = new double[1];
        glfwSetMouseButtonCallback(handle, (sender, button, action, mods) -> {
            // Preserve the position at the event even when more clicks arrive before the next frame.
            glfwGetCursorPos(sender, cursorX, cursorY);
            double sx = cursorX[0], sy = cursorY[0];
            input(() -> {
                desktopPointer(sx, sy);
                button(button, action == GLFW_PRESS);
                if (processor == null) { return; }
                if (action == GLFW_PRESS) { processor.touchDown(x, y, 0, button); }
                else { processor.touchUp(x, y, 0, button); }
            });
        });
        glfwSetScrollCallback(handle, (sender, horizontal, vertical) -> input(() -> {
            if (processor != null) { processor.scrolled((float) -horizontal, (float) -vertical); }
        }));
        glfwSetKeyCallback(handle, (sender, key, scan, action, mods) ->
              input(() -> key(null, key, action, 0, false)));
        glfwSetCharCallback(handle, (sender, codepoint) -> input(() -> {
            var listener = processor;
            if (listener != null) {
                for (char c : Character.toChars(codepoint)) { listener.keyTyped(c); }
            }
        }));
        glfwSetWindowFocusCallback(handle, (sender, focused) -> {
            if (!focused) { input(this::reset); }
        });
    }

    private void desktopPointer(double sx, double sy) {
        // Dragging outside the window still needs the signed distance past each edge.
        pointer((int) Math.floor(sx * metrics.ratioX()), (int) Math.floor(sy * metrics.ratioY()));
    }

    /** Match LWJGL3 input. GLFW's character callback supplies printable text, but omits editing characters. */
    void key(VulkanBattleHud battle, int glfwKey, int action, int awtModifiers, boolean cameraOnly) {
        int code = gdxKey(glfwKey);
        if (code == Input.Keys.UNKNOWN) { return; }
        if (action == GLFW_RELEASE) {
            keys.clear(code);
            if (battle != null) { battle.key(code, false, awtModifiers, cameraOnly); }
            else if (processor != null) { processor.keyUp(code); }
            return;
        }
        if (action == GLFW_PRESS) {
            keys.set(code);
            if (battle != null) { battle.key(code, true, awtModifiers, cameraOnly); }
            else if (processor != null) { processor.keyDown(code); }
        } else if (action != GLFW_REPEAT || !keys.get(code)) {
            return;
        }
        // Repeats type text without firing a second game command.
        char typed = switch (code) {
            case Input.Keys.BACKSPACE -> '\b';
            case Input.Keys.TAB -> '\t';
            case Input.Keys.FORWARD_DEL -> 127;
            case Input.Keys.ENTER, Input.Keys.NUMPAD_ENTER -> '\n';
            default -> 0;
        };
        if (typed != 0) {
            if (battle != null) { battle.ui.keyTyped(typed); }
            else if (processor != null) { processor.keyTyped(typed); }
        }
    }

    /** DefaultLwjgl3Input's key map without its OpenGL window and callback installation. */
    static int gdxKey(int key) {
        if (key >= GLFW_KEY_A && key <= GLFW_KEY_Z) { return Input.Keys.A + key - GLFW_KEY_A; }
        if (key >= GLFW_KEY_0 && key <= GLFW_KEY_9) { return Input.Keys.NUM_0 + key - GLFW_KEY_0; }
        if (key >= GLFW_KEY_KP_0 && key <= GLFW_KEY_KP_9) { return Input.Keys.NUMPAD_0 + key - GLFW_KEY_KP_0; }
        if (key >= GLFW_KEY_F1 && key <= GLFW_KEY_F12) { return Input.Keys.F1 + key - GLFW_KEY_F1; }
        if (key >= GLFW_KEY_F13 && key <= GLFW_KEY_F24) { return Input.Keys.F13 + key - GLFW_KEY_F13; }
        return switch (key) {
            case GLFW_KEY_SPACE -> Input.Keys.SPACE;
            case GLFW_KEY_APOSTROPHE -> Input.Keys.APOSTROPHE;
            case GLFW_KEY_COMMA -> Input.Keys.COMMA;
            case GLFW_KEY_MINUS -> Input.Keys.MINUS;
            case GLFW_KEY_PERIOD -> Input.Keys.PERIOD;
            case GLFW_KEY_SLASH -> Input.Keys.SLASH;
            case GLFW_KEY_SEMICOLON -> Input.Keys.SEMICOLON;
            case GLFW_KEY_EQUAL -> Input.Keys.EQUALS;
            case GLFW_KEY_LEFT_BRACKET -> Input.Keys.LEFT_BRACKET;
            case GLFW_KEY_BACKSLASH -> Input.Keys.BACKSLASH;
            case GLFW_KEY_RIGHT_BRACKET -> Input.Keys.RIGHT_BRACKET;
            case GLFW_KEY_GRAVE_ACCENT -> Input.Keys.GRAVE;
            case GLFW_KEY_WORLD_1 -> Input.Keys.WORLD_1;
            case GLFW_KEY_WORLD_2 -> Input.Keys.WORLD_2;
            case GLFW_KEY_ESCAPE -> Input.Keys.ESCAPE;
            case GLFW_KEY_ENTER -> Input.Keys.ENTER;
            case GLFW_KEY_TAB -> Input.Keys.TAB;
            case GLFW_KEY_BACKSPACE -> Input.Keys.BACKSPACE;
            case GLFW_KEY_INSERT -> Input.Keys.INSERT;
            case GLFW_KEY_DELETE -> Input.Keys.FORWARD_DEL;
            case GLFW_KEY_RIGHT -> Input.Keys.RIGHT;
            case GLFW_KEY_LEFT -> Input.Keys.LEFT;
            case GLFW_KEY_DOWN -> Input.Keys.DOWN;
            case GLFW_KEY_UP -> Input.Keys.UP;
            case GLFW_KEY_PAGE_UP -> Input.Keys.PAGE_UP;
            case GLFW_KEY_PAGE_DOWN -> Input.Keys.PAGE_DOWN;
            case GLFW_KEY_HOME -> Input.Keys.HOME;
            case GLFW_KEY_END -> Input.Keys.END;
            case GLFW_KEY_CAPS_LOCK -> Input.Keys.CAPS_LOCK;
            case GLFW_KEY_SCROLL_LOCK -> Input.Keys.SCROLL_LOCK;
            case GLFW_KEY_NUM_LOCK -> Input.Keys.NUM_LOCK;
            case GLFW_KEY_PRINT_SCREEN -> Input.Keys.PRINT_SCREEN;
            case GLFW_KEY_PAUSE -> Input.Keys.PAUSE;
            case GLFW_KEY_KP_DECIMAL -> Input.Keys.NUMPAD_DOT;
            case GLFW_KEY_KP_DIVIDE -> Input.Keys.NUMPAD_DIVIDE;
            case GLFW_KEY_KP_MULTIPLY -> Input.Keys.NUMPAD_MULTIPLY;
            case GLFW_KEY_KP_SUBTRACT -> Input.Keys.NUMPAD_SUBTRACT;
            case GLFW_KEY_KP_ADD -> Input.Keys.NUMPAD_ADD;
            case GLFW_KEY_KP_ENTER -> Input.Keys.NUMPAD_ENTER;
            case GLFW_KEY_KP_EQUAL -> Input.Keys.NUMPAD_EQUALS;
            case GLFW_KEY_LEFT_SHIFT -> Input.Keys.SHIFT_LEFT;
            case GLFW_KEY_LEFT_CONTROL -> Input.Keys.CONTROL_LEFT;
            case GLFW_KEY_LEFT_ALT -> Input.Keys.ALT_LEFT;
            case GLFW_KEY_RIGHT_SHIFT -> Input.Keys.SHIFT_RIGHT;
            case GLFW_KEY_RIGHT_CONTROL -> Input.Keys.CONTROL_RIGHT;
            case GLFW_KEY_RIGHT_ALT -> Input.Keys.ALT_RIGHT;
            case GLFW_KEY_LEFT_SUPER, GLFW_KEY_RIGHT_SUPER -> Input.Keys.SYM;
            case GLFW_KEY_MENU -> Input.Keys.MENU;
            default -> Input.Keys.UNKNOWN;
        };
    }

    void reset() {
        keys.clear();
        buttons.clear();
        widget = SystemCursor.Arrow;
        cursor(widget);
    }

    /** Only expose services backed by the current window. Unexpected calls must not silently do nothing. */
    private <T> T service(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (self, method, args) -> {
            switch (method.getName()) {
                case "hashCode": return System.identityHashCode(self);
                case "equals": return self == args[0];
                case "toString": return "Vulkan " + type.getSimpleName();
                case "getType": return type == Application.class ? Application.ApplicationType.Desktop
                      : Graphics.GraphicsType.LWJGL3;
                case "getGraphics": return Gdx.graphics;
                case "getFiles": return Gdx.files;
                case "getInput": return Gdx.input;
                case "getClipboard": return this;
                case "getApplicationListener": return null;
                case "postRunnable": tasks.add((Runnable) args[0]); return null;
                case "addLifecycleListener": lifecycle.add((LifecycleListener) args[0]); return null;
                case "removeLifecycleListener": lifecycle.remove(args[0]); return null;
                case "getLogLevel": return Application.LOG_ERROR;
                case "error", "log", "debug":
                    System.getLogger((String) args[0]).log(System.Logger.Level.INFO, (String) args[1],
                          args.length > 2 ? (Throwable) args[2] : null);
                    return null;
                case "exit":
                    if (GpuHost.desktop != null) { exiting = true; }
                    else { glfwSetWindowShouldClose(window.handle(), true); }
                    return null;
                case "setInputProcessor": processor = (InputProcessor) args[0]; return null;
                case "getInputProcessor": return processor;
                case "setForegroundFPS": foregroundFps = (int) args[0]; return null;
                case "setWindowedMode":
                    if (window == null) { return false; }
                    window.resize((int) args[0], (int) args[1]);
                    return true;
                case "getWidth", "getBackBufferWidth": return metrics.pixelWidth();
                case "getHeight", "getBackBufferHeight": return metrics.pixelHeight();
                case "getBackBufferScale": return 1f;
                case "getDensity": return metrics.contentScale();
                case "getFrameId": return frame;
                case "getDeltaTime", "getRawDeltaTime": return delta;
                case "getFramesPerSecond": return frameRate.fps();
                case "requestRendering": return null; // The board already presents continuously.
                case "isContinuousRendering": return true;
                case "getGL20": return Gdx.gl20;
                case "getGL30", "getGL31", "getGL32": return null;
                case "isGL30Available", "isGL31Available", "isGL32Available": return false;
                // PixmapPacker uses glGenerateMipmap for this capability. Vulkan generates those levels.
                case "supportsExtension":
                    return "GL_ARB_framebuffer_object".equals(args[0]) || "GL_EXT_texture_filter_anisotropic".equals(args[0]);
                case "setOnscreenKeyboardVisible": return null; // Desktop GLFW uses the hardware keyboard.
                case "pressedWindow":
                    int button = buttons.nextSetBit(0);
                    return button >= 0 && glfwGetMouseButton(window.handle(), button) == GLFW_PRESS
                          ? window.handle() : 0L;
                case "setSystemCursor":
                    widget = (SystemCursor) args[0];
                    cursor(widget);
                    return null;
                case "getX": return x;
                case "getY": return y;
                case "isTouched": return !buttons.isEmpty();
                case "isButtonPressed": return buttons.get((int) args[0]);
                case "isKeyPressed": return (int) args[0] == Input.Keys.ANY_KEY ? !keys.isEmpty() : keys.get((int) args[0]);
                case "getCurrentEventTime": return System.nanoTime();
                default: throw new UnsupportedOperationException("Scene2D needs " + method);
            }
        }));
    }

    /** A null shape leaves the cursor to the hovered Stage control, including text fields and links. */
    void cursor(SystemCursor shape) {
        if (shape == null) { shape = widget; }
        if (window == null || current == shape) { return; }
        current = shape;
        long cursor = cursors.computeIfAbsent(shape, key -> glfwCreateStandardCursor(switch (key) {
            case AllResize -> GLFW_RESIZE_ALL_CURSOR;
            case NotAllowed -> GLFW_NOT_ALLOWED_CURSOR;
            case Hand -> GLFW_HAND_CURSOR;
            case Ibeam -> GLFW_IBEAM_CURSOR;
            case Crosshair -> GLFW_CROSSHAIR_CURSOR;
            case HorizontalResize -> GLFW_HRESIZE_CURSOR;
            case VerticalResize -> GLFW_VRESIZE_CURSOR;
            default -> GLFW_ARROW_CURSOR;
        }));
        glfwSetCursor(window.handle(), cursor);
    }

    @Override
    public String getContents() { return glfwGetClipboardString(window.handle()); }

    @Override
    public boolean hasContents() {
        String text = getContents();
        return text != null && !text.isEmpty();
    }

    @Override
    public void setContents(String text) { glfwSetClipboardString(window.handle(), text); }

    @Override
    public void close() {
        GpuHost.standaloneApplication(null);
        try {
            for (var listener : lifecycle) { listener.dispose(); }
        } finally {
            try {
                if (window != null) { glfwSetCursor(window.handle(), 0); }
                for (long cursor : cursors.values()) {
                    if (cursor != 0) { glfwDestroyCursor(cursor); }
                }
                GpuHost.forget(Gdx.app);
            } finally {
                Gdx.app = null;
                Gdx.graphics = null;
                Gdx.input = null;
                Gdx.files = null;
                Gdx.gl = Gdx.gl20 = null;
            }
        }
    }
}
