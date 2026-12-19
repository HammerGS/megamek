/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Window;
import megamek.client.ui.gdx.GdxHost;
import megamek.client.ui.gdx.UiCursorCapture;
import megamek.client.ui.widgets.Vector2;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.mockito.MockedStatic;

/** Both board backends must retain drag motion across changes in the native cursor's coordinate system. */
class BoardCameraCursorTest {
    private static final long WINDOW = 42;
    private final Graphics graphics = Gdx.graphics;
    private final Input input = Gdx.input;
    private final UiCursorCapture cursor = new UiCursorCapture();
    private final double[] position = { 160, 120 };
    private MockedStatic<GLFW> glfw;

    @BeforeEach
    void setUp() {
        glfw = mockStatic(GLFW.class);
        glfw.when(() -> GLFW.glfwGetWindowAttrib(WINDOW, GLFW.GLFW_FOCUSED)).thenReturn(GLFW.GLFW_TRUE);
        glfw.when(GLFW::glfwRawMouseMotionSupported).thenReturn(true);
        glfw.when(() -> GLFW.glfwGetCursorPos(eq(WINDOW), any(double[].class), any(double[].class)))
              .thenAnswer(call -> {
                  call.<double[]>getArgument(1)[0] = position[0];
                  call.<double[]>getArgument(2)[0] = position[1];
                  return null;
              });
        glfw.when(() -> GLFW.glfwSetInputMode(WINDOW, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_DISABLED))
              .thenAnswer(call -> {
                  position[0] = 720;
                  position[1] = 480;
                  return null;
              });
    }

    @AfterEach
    void tearDown() {
        cursor.release();
        glfw.close();
        Gdx.input = input;
        Gdx.graphics = graphics;
    }

    @Test
    void directOrbitKeepsTheMotionBeforeAndAfterCapture() {
        glfw.when(() -> GLFW.glfwGetMouseButton(WINDOW, GLFW.GLFW_MOUSE_BUTTON_MIDDLE)).thenReturn(GLFW.GLFW_PRESS);
        cursor.captureWindow(WINDOW, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, 100, 120, 0);
        assertEquals(new Vector2(160, 120), cursor.trustedWindow(720, 480, 0));
        position[0] += 12;
        position[1] -= 3;
        assertEquals(new Vector2(172, 117), cursor.trustedWindow(732, 477, 1));
        cursor.release();
        glfw.verify(() -> GLFW.glfwSetInputMode(WINDOW, GLFW.GLFW_RAW_MOUSE_MOTION, GLFW.GLFW_FALSE));
        glfw.verify(() -> GLFW.glfwSetCursorPos(WINDOW, 100, 120));
        glfw.verify(() -> GLFW.glfwSetInputMode(WINDOW, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL));
    }

    @Test
    void queuedOrbitEndsAtTheLastDragAndRestoresThePressAtDoublePixelDensity() {
        glfw.when(() -> GLFW.glfwGetWindowSize(eq(WINDOW), any(int[].class), any(int[].class)))
              .thenAnswer(call -> {
                  call.<int[]>getArgument(1)[0] = 1440;
                  call.<int[]>getArgument(2)[0] = 960;
                  return null;
              });
        Lwjgl3Window host = mock(Lwjgl3Window.class);
        Lwjgl3Graphics display = mock(Lwjgl3Graphics.class);
        when(display.getWindow()).thenReturn(host);
        when(host.getWindowHandle()).thenReturn(WINDOW);
        when(display.getWidth()).thenReturn(2880);
        when(display.getHeight()).thenReturn(1920);
        Gdx.graphics = display;
        Gdx.input = mock(Input.class);
        when(Gdx.input.isTouched()).thenReturn(true);
        cursor.capture(320, 240, 1, 1, GdxHost.INSTANCE);
        cursor.beginOrbitAt(200, 240);
        assertEquals(new Vector2(320, 240), cursor.trusted(320, 240));
        // The last drag precedes the release in the queue, but the live mouse has already moved on.
        when(display.getFrameId()).thenReturn(1L);
        when(Gdx.input.isTouched()).thenReturn(false);
        position[0] = 910;
        assertEquals(new Vector2(344, 234), cursor.trusted(1464, 954));
        cursor.release();
        verify(Gdx.input).setCursorPosition(200, 240);
    }
}
