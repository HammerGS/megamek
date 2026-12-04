/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.Container;
import javax.swing.JPanel;
import javax.swing.JTextField;

import org.junit.jupiter.api.Test;

class TokenFormFieldTest {

    @Test
    void labelDropsATrailingColon() {
        assertEquals("Chassis", new TokenFormField("Chassis:", new JTextField()).getLabelText());
        assertEquals("Length (years)", new TokenFormField(" Length (years) : ", new JTextField()).getLabelText());
        assertEquals("Name", new TokenFormField("Name", new JTextField()).getLabelText());
    }

    @Test
    void columnStacksItsRowsInOrderWithoutPaintingABackground() {
        TokenFormField first = new TokenFormField("First", new JTextField());
        TokenFormField second = new TokenFormField("Second", new JTextField());

        JPanel column = TokenFormField.column(first, second);

        assertFalse(column.isOpaque());
        assertSame(first, column.getComponent(0));
        assertSame(second, column.getComponent(1));
    }

    @Test
    void rowGivesEachFieldAnEqualCell() {
        TokenFormField narrow = new TokenFormField("A", new JTextField(2));
        TokenFormField wide = new TokenFormField("B", new JTextField(40));
        JPanel row = TokenFormField.row(narrow, wide);
        row.setSize(row.getPreferredSize());
        row.doLayout();

        Container narrowCell = narrow.getParent();
        Container wideCell = wide.getParent();
        assertEquals(narrowCell.getWidth(), wideCell.getWidth());
        assertFalse(row.isOpaque());
    }
}
