/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import java.util.concurrent.Executor;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics;
import com.badlogic.gdx.graphics.Cursor.SystemCursor;
import megamek.client.ui.widgets.Cursor;
import megamek.client.ui.widgets.Host;
import megamek.client.ui.widgets.InputProcessor;
import org.lwjgl.glfw.GLFW;

/** The OpenGL fallback's window, reached through the libGDX application in front. */
public final class GdxHost implements Host, UiCursorCapture.Desktop {
    public static final Host INSTANCE = new GdxHost();

    private final float[] scaleX = new float[1], scaleY = new float[1];

    private GdxHost() {
    }

    @Override
    public boolean keyPressed(int key) {
        return Gdx.input != null && Gdx.input.isKeyPressed(key);
    }

    @Override
    public String clipboard() {
        return Gdx.app.getClipboard().getContents();
    }

    @Override
    public void clipboard(String text) {
        Gdx.app.getClipboard().setContents(text);
    }

    @Override
    public int width() {
        return Gdx.graphics == null ? 0 : Gdx.graphics.getWidth();
    }

    @Override
    public int height() {
        return Gdx.graphics == null ? 0 : Gdx.graphics.getHeight();
    }

    @Override
    public int pixelWidth() {
        return Gdx.graphics == null ? 0 : Gdx.graphics.getBackBufferWidth();
    }

    @Override
    public int pixelHeight() {
        return Gdx.graphics == null ? 0 : Gdx.graphics.getBackBufferHeight();
    }

    @Override
    public float contentScale() {
        if (!(Gdx.graphics instanceof Lwjgl3Graphics graphics)) { return 1; }
        GLFW.glfwGetWindowContentScale(graphics.getWindow().getWindowHandle(), scaleX, scaleY);
        return Math.max(scaleX[0], scaleY[0]);
    }

    @Override
    public long cursorWindow() {
        return Gdx.graphics instanceof Lwjgl3Graphics graphics ? graphics.getWindow().getWindowHandle() : 0;
    }

    @Override
    public long frame() {
        return Gdx.graphics.getFrameId();
    }

    @Override
    public boolean queuesInput() {
        return true;
    }

    @Override
    public void warp(int x, int y) {
        Gdx.input.setCursorPosition(x, y);
    }

    @Override
    public float delta() {
        return Gdx.graphics == null ? 0 : Gdx.graphics.getDeltaTime();
    }

    @Override
    public int framesPerSecond() {
        return Gdx.graphics == null ? 0 : Gdx.graphics.getFramesPerSecond();
    }

    @Override
    public void frameCap(int framesPerSecond) {
        Gdx.graphics.setForegroundFPS(framesPerSecond);
    }

    /** A maximized or minimized window is restored first, so that it takes the size. */
    @Override
    public void resize(int width, int height) {
        if (Gdx.graphics instanceof Lwjgl3Graphics graphics && graphics.getWindow() != null) {
            graphics.getWindow().restoreWindow();
        }
        Gdx.graphics.setWindowedMode(width, height);
    }

    @Override
    public void exit() {
        Gdx.app.exit();
    }

    @Override
    public int pointerX() {
        return Gdx.input == null ? 0 : Gdx.input.getX();
    }

    @Override
    public int pointerY() {
        return Gdx.input == null ? 0 : Gdx.input.getY();
    }

    @Override
    public boolean buttonPressed(int button) {
        return Gdx.input != null && Gdx.input.isButtonPressed(button);
    }

    @Override
    public boolean touched() {
        return Gdx.input != null && Gdx.input.isTouched();
    }

    @Override
    public void input(InputProcessor receiver) {
        Gdx.input.setInputProcessor(receiver == null ? null : new GdxInput(receiver));
    }

    @Override
    public InputProcessor input() {
        return Gdx.input.getInputProcessor() instanceof GdxInput installed ? installed.receiver : null;
    }

    /** The application in front now: another that opens later has its own queue. Without one, work is dropped. */
    @Override
    public Executor tasks() {
        Application application = Gdx.app;
        return work -> {
            if (application != null) { application.postRunnable(work); }
        };
    }

    @Override
    public void cursor(Cursor shape) {
        if (Gdx.graphics != null) {
            Gdx.graphics.setSystemCursor(switch (shape) {
                case ARROW -> SystemCursor.Arrow;
                case HAND -> SystemCursor.Hand;
                case IBEAM -> SystemCursor.Ibeam;
                case MOVE -> SystemCursor.AllResize;
                case NOT_ALLOWED -> SystemCursor.NotAllowed;
            });
        }
    }
}
