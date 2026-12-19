/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * A window without a renderer: a test sets its size, held keys, pointer, pressed buttons and clipboard, and runs the
 * work handed to its queue with {@link #frame}.
 */
public final class TestWindow implements Host {
    public final Set<Integer> held = new HashSet<>();
    public final Set<Integer> buttons = new HashSet<>();
    public String clipboard;
    public int width;
    public int height;
    public int pointerX;
    public int pointerY;
    private final Queue<Runnable> tasks = new ArrayDeque<>();
    private InputProcessor input;

    public TestWindow(int width, int height) {
        this.width = width;
        this.height = height;
    }

    /** Runs the queued work until none is left, as a window does before it draws. */
    public void frame() {
        for (Runnable task; (task = next()) != null;) {
            task.run();
        }
    }

    private Runnable next() {
        synchronized (tasks) { return tasks.poll(); }
    }

    @Override public boolean keyPressed(int key) { return held.contains(key); }
    @Override public String clipboard() { return clipboard; }
    @Override public void clipboard(String text) { clipboard = text; }
    @Override public void cursor(Cursor shape) { }
    @Override public int width() { return width; }
    @Override public int height() { return height; }
    @Override public int pixelWidth() { return width; }
    @Override public int pixelHeight() { return height; }
    @Override public float contentScale() { return 1; }
    @Override public float delta() { return 0; }
    @Override public int framesPerSecond() { return 0; }
    @Override public void frameCap(int framesPerSecond) { }

    @Override
    public void resize(int width, int height) {
        this.width = width;
        this.height = height;
    }

    @Override public void exit() { }
    @Override public int pointerX() { return pointerX; }
    @Override public int pointerY() { return pointerY; }
    @Override public boolean buttonPressed(int button) { return buttons.contains(button); }
    @Override public boolean touched() { return !buttons.isEmpty(); }
    @Override public void input(InputProcessor receiver) { input = receiver; }
    @Override public InputProcessor input() { return input; }

    @Override
    public Executor tasks() {
        return task -> {
            synchronized (tasks) { tasks.add(task); }
        };
    }
}
