/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.utils.Clipboard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TextFieldTest {
    private final Application previousApp = Gdx.app;
    private final Input previousInput = Gdx.input;
    private final Stage stage = StageTest.stage();
    private final Clipboard clipboard = mock(Clipboard.class);

    @BeforeEach
    void desktop() {
        Gdx.input = mock(Input.class);
        Gdx.app = mock(Application.class);
        when(Gdx.app.getClipboard()).thenReturn(clipboard);
    }

    @AfterEach
    void restore() {
        Gdx.app = previousApp;
        Gdx.input = previousInput;
    }

    private TextField field(String value) {
        var style = new TextField.TextFieldStyle(LabelTest.font(), Color.WHITE, null, null, null);
        var field = new TextField(value, style);
        stage.addActor(field);
        return field;
    }

    @Test
    void aNarrowFieldShowsEitherTheWholeGraphemeOrNoneOfIt() {
        var page = mock(Texture.class);
        var font = new UiFont(12, 20, -4, 5, 1) {
            @Override public List<Texture> textures() { return List.of(page); }

            @Override
            protected Glyph load(int point) {
                return new Glyph(point, 10, 0, 10, new Ink(0, 0, -2, 10, 10, 0, 1, 1, 0));
            }
        };
        for (String text : List.of("🚀", "a\u0301")) {
            var batch = mock(Batch.class);
            var field = new TextField(text, new TextField.TextFieldStyle(font, Color.WHITE, null, null, null));
            field.setWidth(10 * text.codePointCount(0, text.length()) - 1);
            field.draw(batch, 1);
            verify(batch, never()).draw(eq(page), any(float[].class), eq(0), anyInt());
            field.setWidth(field.getWidth() + 1);
            field.draw(batch, 1);
            verify(batch).draw(eq(page), any(float[].class), eq(0), eq(20 * text.codePointCount(0, text.length())));
        }
    }

    @Test
    void keyboardDoesNotSplitAnEmojiOrCarryHalfOfItIntoAnotherField() {
        var first = field("");
        var second = field("");
        stage.setKeyboardFocus(first);
        List<String> values = new ArrayList<>();
        first.addListener(event -> event instanceof ChangeListener.ChangeEvent && values.add(first.getText()));
        for (char c : "⌃🚀é".toCharArray()) {
            assertTrue(stage.keyTyped(c));
        }
        assertEquals(List.of("⌃", "⌃🚀", "⌃🚀é"), values);
        stage.keyDown(Keys.LEFT);
        stage.keyUp(Keys.LEFT);
        stage.keyTyped('\b');
        assertEquals("⌃é", first.getText());
        assertEquals(1, first.getCursorPosition());
        stage.keyTyped("🚀".charAt(0));
        stage.setKeyboardFocus(second);
        stage.keyTyped("🚀".charAt(1));
        assertEquals("", second.getText());
        stage.setKeyboardFocus(first);
        stage.keyTyped("🚀".charAt(1));
        assertEquals("⌃é", first.getText());
    }

    @Test
    void selectionRespectsFiltersLengthAndVetoesForTypingAndPaste() {
        var field = field("42");
        field.setTextFieldFilter(TextField.DIGITS);
        field.setMaxLength(3);
        field.addListener(event -> {
            if (event instanceof ChangeListener.ChangeEvent && field.getText().equals("0")) {
                event.cancel();
            }
            return false;
        });
        stage.setKeyboardFocus(field);
        field.selectAll();
        stage.keyTyped('x');
        stage.keyTyped('0');
        assertEquals("42", field.getSelection());
        when(clipboard.getContents()).thenReturn("1a2\r\n34");
        when(Gdx.input.isKeyPressed(Keys.SYM)).thenReturn(true);
        assertTrue(stage.keyDown(Keys.V));
        assertEquals("123", field.getText());
        assertEquals(3, field.getCursorPosition());
        stage.keyDown(Keys.Z);
        assertEquals("42", field.getSelection());
        when(Gdx.input.isKeyPressed(Keys.SHIFT_LEFT)).thenReturn(true);
        stage.keyDown(Keys.Z);
        assertEquals("123", field.getText());
    }

    @Test
    void copyCutAndPasswordMasking() {
        var field = field("secret");
        stage.setKeyboardFocus(field);
        when(Gdx.input.isKeyPressed(Keys.CONTROL_LEFT)).thenReturn(true);
        field.setPasswordMode(true);
        stage.keyDown(Keys.A);
        stage.keyDown(Keys.C);
        stage.keyDown(Keys.X);
        verify(clipboard, never()).setContents("secret");
        assertEquals("secret", field.getText());
        field.setPasswordMode(false);
        stage.keyDown(Keys.X);
        verify(clipboard).setContents("secret");
        assertEquals("", field.getText());
    }

    @Test
    void tabSkipsDisabledHiddenAndDialogManagedFields() {
        var first = field("first");
        field("disabled").setDisabled(true);
        field("hidden").setVisible(false);
        field("managed").setFocusTraversal(false);
        var last = field("last");
        stage.setKeyboardFocus(first);
        stage.keyTyped('\t');
        assertSame(last, stage.getKeyboardFocus());
        assertEquals("last", last.getSelection());
        when(Gdx.input.isKeyPressed(Keys.SHIFT_LEFT)).thenReturn(true);
        stage.keyTyped('\t');
        assertSame(first, stage.getKeyboardFocus());
        first.setDisabled(true);
        assertNull(stage.getKeyboardFocus());
        assertFalse(stage.keyTyped('Z'));
    }

    @Test
    void clickAndDragPickTheSameGlyphsAsTheCaretThenRepeatStopsOnBlur() {
        var field = field("Hello world");
        field.setPosition(8, 12);
        assertTrue(stage.touchDown(18, 20, 0, 0));
        assertSame(field, stage.getKeyboardFocus());
        stage.touchDragged(58, 20, 0);
        stage.touchUp(58, 20, 0, 0);
        assertEquals("ello", field.getSelection());
        assertEquals(1, field.getSelectionStart());
        stage.keyDown(Keys.RIGHT);
        assertEquals(5, field.getCursorPosition());
        field.act(.5f);
        assertEquals(6, field.getCursorPosition());
        stage.setKeyboardFocus(null);
        stage.setKeyboardFocus(field);
        field.act(.5f);
        assertEquals(6, field.getCursorPosition());
    }

    @Test
    void setsAreSilentUnlessRequestedAndEnterDoesNotInsertANewline() {
        var field = field("a");
        List<String> values = new ArrayList<>();
        field.addListener(event -> event instanceof ChangeListener.ChangeEvent && values.add(field.getText()));
        field.setText("b");
        field.setProgrammaticChangeEvents(true);
        field.setText("c\rd\n");
        stage.setKeyboardFocus(field);
        field.setTextFieldListener((source, c) -> values.add("typed " + (int) c));
        stage.keyTyped('\n');
        assertEquals(List.of("cd", "typed 10"), values);
    }
}
