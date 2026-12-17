/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.graphics.Color;
import org.junit.jupiter.api.Test;

class TextAreaTest {
    private final Stage stage = StageTest.stage();

    private TextArea area(String value) {
        Skin skin = new Skin();
        skin.add("notes", new TextField.TextFieldStyle(LabelTest.font(), Color.WHITE, null, null, null));
        var notes = new TextArea(value, skin, "notes");
        notes.setPrefRows(3);
        notes.setSize(100, 40);
        stage.addActor(notes);
        stage.setKeyboardFocus(notes);
        return notes;
    }

    private void press(int key) {
        assertTrue(stage.keyDown(key));
        stage.keyUp(key);
    }

    @Test
    void verticalMovementRemembersTheColumnAndKeepsTheCaretInView() {
        TextArea notes = area("012345\na\n012345");
        assertEquals(60, notes.getPrefHeight());
        notes.setCursorPosition(4);
        press(Keys.DOWN);
        assertEquals(8, notes.getCursorPosition());
        press(Keys.DOWN);
        assertEquals(13, notes.getCursorPosition());
        notes.validate();
        // The first line has scrolled away. Clicking the upper row now picks 'a'.
        stage.touchDown(0, 32, 0, 0);
        stage.touchUp(0, 32, 0, 0);
        assertEquals(7, notes.getCursorPosition());
        press(Keys.UP);
        assertEquals(0, notes.getCursorPosition());
    }

    @Test
    void softBreakHasTwoCaretLocationsAndRewrapDoesNotChangeTheText() {
        TextArea notes = area("abc def ghi jklm");
        notes.setSize(76, 40);
        stage.touchDown(0, 15, 0, 0);
        stage.touchUp(0, 15, 0, 0);
        assertEquals(8, notes.getCursorPosition());
        press(Keys.END);
        assertEquals(16, notes.getCursorPosition());
        press(Keys.HOME);
        assertEquals(8, notes.getCursorPosition());
        notes.setSize(200, 40);
        press(Keys.HOME);
        assertEquals(0, notes.getCursorPosition());
        assertEquals("abc def ghi jklm", notes.getText());
    }

    @Test
    void preservesBlankAndTrailingLinesAndNormalizesPastedLineBreaks() {
        TextArea notes = area("one\r\n\rtwo");
        assertEquals("one\n\ntwo", notes.getText());
        notes.setCursorPosition(8);
        assertTrue(stage.keyTyped('\n'));
        assertEquals("one\n\ntwo\n", notes.getText());
        press(Keys.HOME);
        assertEquals(9, notes.getCursorPosition());
        press(Keys.UP);
        assertEquals(5, notes.getCursorPosition());
        press(Keys.UP);
        assertEquals(4, notes.getCursorPosition());
        stage.keyTyped('\b');
        assertEquals("one\ntwo\n", notes.getText());
    }

    @Test
    void aNarrowViewportAlwaysConsumesAnEntireGrapheme() {
        TextArea notes = area("⌃e\u0301hello");
        notes.setSize(1, 40);
        press(Keys.END);
        assertEquals(1, notes.getCursorPosition());
        press(Keys.DOWN);
        assertEquals(3, notes.getCursorPosition());
    }
}
