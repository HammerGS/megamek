/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.lang.reflect.Proxy;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.LifecycleListener;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Files;
import com.badlogic.gdx.graphics.GL20;
import megamek.client.ui.gdx.UiCursorCapture;
import megamek.client.ui.gdx.UiPixels;
import megamek.client.ui.widgets.Cursor;
import megamek.client.ui.widgets.Host;
import megamek.client.ui.widgets.InputProcessor;
import megamek.client.ui.widgets.Keys;
import org.megamek.render.WindowMetrics;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanWindow;

/** Desktop services used by the HUD in the standalone Vulkan window. */
final class VulkanHudServices implements AutoCloseable, Host, UiCursorCapture.Desktop {
    private final VulkanWindow window;
    private final VulkanTarget target;
    private final Thread owner = Thread.currentThread();
    private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    // The libGDX timer unregisters itself on its own thread while the window disposes the same listeners.
    private final CopyOnWriteArrayList<LifecycleListener> lifecycle = new CopyOnWriteArrayList<>();
    private final EnumMap<Cursor, Long> cursors = new EnumMap<>(Cursor.class);
    private Cursor current = Cursor.ARROW;
    private Cursor widget = Cursor.ARROW;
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

    VulkanHudServices(VulkanWindow window, VulkanTarget target, UiPixels.Maker pages) {
        this.window = window;
        this.target = target;
        metrics = size();
        // These desktop services are process-wide. Never replace another window's live backend.
        if (Gdx.app != null || Gdx.gl != null) { throw new IllegalStateException("Another UI host is active"); }
        var application = service(Application.class);
        var graphics = service(Graphics.class);
        var input = service(Input.class);
        // The shader loader uses the shared file service for local and packaged resources.
        Gdx.files = new Lwjgl3Files();
        Gdx.gl = Gdx.gl20 = service(GL20.class);
        UiPixels.maker(pages);
        Gdx.graphics = graphics;
        Gdx.input = input;
        Gdx.app = application;
        GpuHost.window = this;
        GpuHost.standaloneTasks(tasks());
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

    /** On macOS glfw_async can call back on AppKit while the GPU thread is laying out the same HUD stage. */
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
        int code = keyCode(glfwKey);
        if (code == Keys.UNKNOWN) { return; }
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
            case Keys.BACKSPACE -> '\b';
            case Keys.TAB -> '\t';
            case Keys.FORWARD_DEL -> 127;
            case Keys.ENTER, Keys.NUMPAD_ENTER -> '\n';
            default -> 0;
        };
        if (typed != 0) {
            if (battle != null) { battle.ui.keyTyped(typed); }
            else if (processor != null) { processor.keyTyped(typed); }
        }
    }

    /** A GLFW key as the stage and the key binds name it. */
    static int keyCode(int key) {
        if (key >= GLFW_KEY_A && key <= GLFW_KEY_Z) { return Keys.A + key - GLFW_KEY_A; }
        if (key >= GLFW_KEY_0 && key <= GLFW_KEY_9) { return Keys.NUM_0 + key - GLFW_KEY_0; }
        if (key >= GLFW_KEY_KP_0 && key <= GLFW_KEY_KP_9) { return Keys.NUMPAD_0 + key - GLFW_KEY_KP_0; }
        if (key >= GLFW_KEY_F1 && key <= GLFW_KEY_F12) { return Keys.F1 + key - GLFW_KEY_F1; }
        if (key >= GLFW_KEY_F13 && key <= GLFW_KEY_F24) { return Keys.F13 + key - GLFW_KEY_F13; }
        return switch (key) {
            case GLFW_KEY_SPACE -> Keys.SPACE;
            case GLFW_KEY_APOSTROPHE -> Keys.APOSTROPHE;
            case GLFW_KEY_COMMA -> Keys.COMMA;
            case GLFW_KEY_MINUS -> Keys.MINUS;
            case GLFW_KEY_PERIOD -> Keys.PERIOD;
            case GLFW_KEY_SLASH -> Keys.SLASH;
            case GLFW_KEY_SEMICOLON -> Keys.SEMICOLON;
            case GLFW_KEY_EQUAL -> Keys.EQUALS;
            case GLFW_KEY_LEFT_BRACKET -> Keys.LEFT_BRACKET;
            case GLFW_KEY_BACKSLASH -> Keys.BACKSLASH;
            case GLFW_KEY_RIGHT_BRACKET -> Keys.RIGHT_BRACKET;
            case GLFW_KEY_GRAVE_ACCENT -> Keys.GRAVE;
            case GLFW_KEY_WORLD_1 -> Keys.WORLD_1;
            case GLFW_KEY_WORLD_2 -> Keys.WORLD_2;
            case GLFW_KEY_ESCAPE -> Keys.ESCAPE;
            case GLFW_KEY_ENTER -> Keys.ENTER;
            case GLFW_KEY_TAB -> Keys.TAB;
            case GLFW_KEY_BACKSPACE -> Keys.BACKSPACE;
            case GLFW_KEY_INSERT -> Keys.INSERT;
            case GLFW_KEY_DELETE -> Keys.FORWARD_DEL;
            case GLFW_KEY_RIGHT -> Keys.RIGHT;
            case GLFW_KEY_LEFT -> Keys.LEFT;
            case GLFW_KEY_DOWN -> Keys.DOWN;
            case GLFW_KEY_UP -> Keys.UP;
            case GLFW_KEY_PAGE_UP -> Keys.PAGE_UP;
            case GLFW_KEY_PAGE_DOWN -> Keys.PAGE_DOWN;
            case GLFW_KEY_HOME -> Keys.HOME;
            case GLFW_KEY_END -> Keys.END;
            case GLFW_KEY_CAPS_LOCK -> Keys.CAPS_LOCK;
            case GLFW_KEY_SCROLL_LOCK -> Keys.SCROLL_LOCK;
            case GLFW_KEY_NUM_LOCK -> Keys.NUM_LOCK;
            case GLFW_KEY_PRINT_SCREEN -> Keys.PRINT_SCREEN;
            case GLFW_KEY_PAUSE -> Keys.PAUSE;
            case GLFW_KEY_KP_DECIMAL -> Keys.NUMPAD_DOT;
            case GLFW_KEY_KP_DIVIDE -> Keys.NUMPAD_DIVIDE;
            case GLFW_KEY_KP_MULTIPLY -> Keys.NUMPAD_MULTIPLY;
            case GLFW_KEY_KP_SUBTRACT -> Keys.NUMPAD_SUBTRACT;
            case GLFW_KEY_KP_ADD -> Keys.NUMPAD_ADD;
            case GLFW_KEY_KP_ENTER -> Keys.NUMPAD_ENTER;
            case GLFW_KEY_KP_EQUAL -> Keys.NUMPAD_EQUALS;
            case GLFW_KEY_LEFT_SHIFT -> Keys.SHIFT_LEFT;
            case GLFW_KEY_LEFT_CONTROL -> Keys.CONTROL_LEFT;
            case GLFW_KEY_LEFT_ALT -> Keys.ALT_LEFT;
            case GLFW_KEY_RIGHT_SHIFT -> Keys.SHIFT_RIGHT;
            case GLFW_KEY_RIGHT_CONTROL -> Keys.CONTROL_RIGHT;
            case GLFW_KEY_RIGHT_ALT -> Keys.ALT_RIGHT;
            case GLFW_KEY_LEFT_SUPER, GLFW_KEY_RIGHT_SUPER -> Keys.SYM;
            case GLFW_KEY_MENU -> Keys.MENU;
            default -> Keys.UNKNOWN;
        };
    }

    void reset() {
        keys.clear();
        buttons.clear();
        cursor(Cursor.ARROW);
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
                case "getApplicationListener": return null;
                case "addLifecycleListener": lifecycle.add((LifecycleListener) args[0]); return null;
                case "removeLifecycleListener": lifecycle.remove(args[0]); return null;
                case "getLogLevel": return Application.LOG_ERROR;
                case "error", "log", "debug":
                    System.getLogger((String) args[0]).log(System.Logger.Level.INFO, (String) args[1],
                          args.length > 2 ? (Throwable) args[2] : null);
                    return null;
                case "getWidth", "getBackBufferWidth": return metrics.pixelWidth();
                case "getHeight", "getBackBufferHeight": return metrics.pixelHeight();
                case "getBackBufferScale": return 1f;
                case "getDensity": return metrics.contentScale();
                case "getFrameId": return frame;
                case "getDeltaTime", "getRawDeltaTime": return delta;
                case "requestRendering": return null; // The board already presents continuously.
                case "isContinuousRendering": return true;
                case "getGL20": return Gdx.gl20;
                case "getGL30", "getGL31", "getGL32": return null;
                case "isGL30Available", "isGL31Available", "isGL32Available": return false;
                case "supportsExtension": return false; // No OpenGL is on offer.
                case "setOnscreenKeyboardVisible": return null; // Desktop GLFW uses the hardware keyboard.
                case "getX": return x;
                case "getY": return y;
                case "isTouched": return !buttons.isEmpty();
                case "isButtonPressed": return buttons.get((int) args[0]);
                case "isKeyPressed": return keyPressed((int) args[0]);
                case "getCurrentEventTime": return System.nanoTime();
                default: throw new UnsupportedOperationException("The HUD needs " + method);
            }
        }));
    }

    @Override
    public boolean keyPressed(int key) { return key == Keys.ANY_KEY ? !keys.isEmpty() : keys.get(key); }

    /** The hovered stage control's shape, such as a text field's or a link's. */
    @Override
    public void cursor(Cursor shape) {
        widget = shape;
        show(shape);
    }

    /** The board's shape over the map. Null leaves the cursor to the hovered stage control. */
    void boardCursor(Cursor shape) { show(shape == null ? widget : shape); }

    private void show(Cursor shape) {
        if (window == null || current == shape) { return; }
        current = shape;
        long cursor = cursors.computeIfAbsent(shape, key -> glfwCreateStandardCursor(switch (key) {
            case MOVE -> GLFW_RESIZE_ALL_CURSOR;
            case NOT_ALLOWED -> GLFW_NOT_ALLOWED_CURSOR;
            case HAND -> GLFW_HAND_CURSOR;
            case IBEAM -> GLFW_IBEAM_CURSOR;
            case ARROW -> GLFW_ARROW_CURSOR;
        }));
        glfwSetCursor(window.handle(), cursor);
    }

    @Override
    public int width() { return metrics.pixelWidth(); }

    @Override
    public int height() { return metrics.pixelHeight(); }

    @Override
    public int pixelWidth() { return metrics.pixelWidth(); }

    @Override
    public int pixelHeight() { return metrics.pixelHeight(); }

    @Override
    public float contentScale() { return metrics.contentScale(); }

    @Override
    public long cursorWindow() {
        int button = buttons.nextSetBit(0);
        return window != null && button >= 0 && glfwGetMouseButton(window.handle(), button) == GLFW_PRESS
              ? window.handle() : 0;
    }

    @Override
    public long frame() { return frame; }

    @Override
    public boolean queuesInput() { return false; }

    @Override
    public void warp(int x, int y) {
        glfwSetCursorPos(window.handle(), x / metrics.ratioX(), y / metrics.ratioY());
    }

    @Override
    public void input(InputProcessor receiver) { processor = receiver; }

    @Override
    public InputProcessor input() { return processor; }

    @Override
    public Executor tasks() { return tasks::add; }

    @Override
    public float delta() { return delta; }

    @Override
    public int framesPerSecond() { return frameRate.fps(); }

    /** The desktop's loop paces itself by it; a board presents with its own vertical sync choice. */
    @Override
    public void frameCap(int framesPerSecond) { foregroundFps = framesPerSecond; }

    @Override
    public void resize(int width, int height) {
        if (window != null) { window.resize(width, height); }
    }

    @Override
    public void exit() {
        if (GpuHost.desktop != null) { exiting = true; }
        else { glfwSetWindowShouldClose(window.handle(), true); }
    }

    @Override
    public int pointerX() { return x; }

    @Override
    public int pointerY() { return y; }

    @Override
    public boolean buttonPressed(int button) { return buttons.get(button); }

    @Override
    public boolean touched() { return !buttons.isEmpty(); }

    @Override
    public String clipboard() { return glfwGetClipboardString(window.handle()); }

    @Override
    public void clipboard(String text) { glfwSetClipboardString(window.handle(), text); }

    @Override
    public void close() {
        GpuHost.window = null;
        UiPixels.maker(null);
        GpuHost.standaloneTasks(null);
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
