/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.widgets.Button.ButtonStyle;
import megamek.client.ui.widgets.ChangeListener.ChangeEvent;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Color;

class ButtonTest {
    private static final Color BLUE = new Color(0, 0, 1, 1);
    private static final Color GREEN = new Color(0, 1, 0, 1);
    private static final Color GOLD = new Color(0xffd700ff);
    private static final Color GRAY = new Color(0x7f7f7fff);
    @Test
    void radioSelectionIsExclusiveAndCanBeVetoed() {
        Button first = new Button(new ButtonStyle());
        Button second = new Button(new ButtonStyle());
        Button third = new Button(new ButtonStyle());
        second.setChecked(true);
        third.setChecked(true);
        var group = new ButtonGroup<Button>();
        group.add(first, second, third);
        assertSame(second, group.getChecked());
        assertFalse(third.isChecked());
        second.toggle();
        assertTrue(second.isChecked());
        first.addListener(event -> {
            if (event instanceof ChangeEvent) {
                assertSame(first, group.getChecked());
                assertFalse(second.isChecked());
                event.cancel();
            }
            return false;
        });
        first.setChecked(true);
        assertFalse(first.isChecked());
        assertTrue(second.isChecked());
        assertSame(second, group.getChecked());
        third.setChecked(true);
        assertFalse(second.isChecked());
        assertTrue(third.isChecked());
    }

    @Test
    void aUserClickFiresEvenWhenProgrammaticChangesAreSilent() {
        Stage stage = StageTest.stage();
        Button button = new Button(new ButtonStyle());
        button.setSize(120, 36);
        stage.addActor(button);
        var changes = new ArrayList<Boolean>();
        button.addListener(event -> event instanceof ChangeEvent && changes.add(button.isChecked()));
        button.setProgrammaticChangeEvents(false);
        button.setChecked(true);
        stage.touchDown(6, 9, 0, 0);
        stage.touchUp(6, 9, 0, 0);
        assertEquals(List.of(false), changes);
        button.setDisabled(true);
        stage.touchDown(6, 9, 0, 0);
        stage.touchUp(6, 9, 0, 0);
        assertEquals(List.of(false), changes);
        assertFalse(button.isChecked());
    }

    @Test
    void checkedTextUsesTheSelectedColorUntilASelectedHoverStyleIsDefined() {
        var style = new TextButton.TextButtonStyle(null, null, null, LabelTest.font());
        style.fontColor = Color.WHITE;
        style.overFontColor = BLUE;
        style.checkedFontColor = GREEN;
        var control = new TextButton("OK", style) {
            @Override public boolean isOver() { return true; }
        };
        assertSame(BLUE, control.getFontColor());
        control.setChecked(true);
        assertSame(GREEN, control.getFontColor());
        style.checkedOverFontColor = GOLD;
        assertSame(GOLD, control.getFontColor());
        style.disabledFontColor = GRAY;
        control.setDisabled(true);
        assertSame(GRAY, control.getFontColor());
    }
}
