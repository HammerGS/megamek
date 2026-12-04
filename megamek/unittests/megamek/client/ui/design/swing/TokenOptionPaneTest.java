/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.UIManager;
import javax.swing.plaf.metal.MetalLookAndFeel;

import com.formdev.flatlaf.FlatClientProperties;
import megamek.client.ui.design.swing.TokenDialogPane.Status;
import megamek.client.ui.design.swing.TokenDialogPane.Width;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TokenOptionPaneTest {
    private static String previous;

    @BeforeAll
    static void rememberTheme() {
        previous = UIManager.getLookAndFeel() == null ? null : UIManager.getLookAndFeel().getClass().getName();
    }

    @BeforeEach
    void installTheme() throws Exception {
        UIManager.setLookAndFeel(new MegaMekDarkLaf());
    }

    @AfterAll
    static void restoreTheme() throws Exception {
        if (previous != null) {
            UIManager.setLookAndFeel(previous);
        }
    }

    @Test
    void yesNoGivesYesNoOrClosed() {
        TokenOptionPane.Confirm confirm = TokenOptionPane.Confirm.of(new TokenDialogPane("Q"),
              JOptionPane.YES_NO_OPTION, null);
        List<JButton> buttons = confirm.pane().buttons();
        assertEquals(2, buttons.size());
        assertEquals(UIManager.getString("OptionPane.yesButtonText"), buttons.get(0).getText());
        assertSame(buttons.get(0), confirm.pane().defaultButton());
        assertEquals(JOptionPane.YES_OPTION, confirm.result(buttons.get(0)));
        assertEquals(JOptionPane.NO_OPTION, confirm.result(buttons.get(1)));
        assertEquals(JOptionPane.CLOSED_OPTION, confirm.result(null));
    }

    @Test
    void cancelButtonsAndEscapeGiveCancel() {
        TokenOptionPane.Confirm yesNoCancel = TokenOptionPane.Confirm.of(new TokenDialogPane("Q"),
              JOptionPane.YES_NO_CANCEL_OPTION, null);
        assertEquals(3, yesNoCancel.pane().buttons().size());
        assertEquals(JOptionPane.NO_OPTION, yesNoCancel.result(yesNoCancel.pane().buttons().get(1)));
        assertEquals(JOptionPane.CANCEL_OPTION, yesNoCancel.result(null));

        TokenOptionPane.Confirm okCancel = TokenOptionPane.Confirm.of(new TokenDialogPane("Q"),
              JOptionPane.OK_CANCEL_OPTION, null);
        assertEquals(2, okCancel.pane().buttons().size());
        assertEquals(JOptionPane.OK_OPTION, okCancel.result(okCancel.pane().buttons().get(0)));
        assertEquals(JOptionPane.CANCEL_OPTION, okCancel.result(null));
    }

    @Test
    void textInputStartsWithItsValueAndGivesTheTextOnlyForOk() {
        TokenOptionPane.Input input = TokenOptionPane.Input.of(new TokenDialogPane("Callsign"), null, "Wolf", null);
        JTextField field = assertInstanceOf(JTextField.class, input.field());
        assertEquals("Wolf", field.getText());
        assertSame(field, input.pane().initialFocus());
        List<JButton> buttons = input.pane().buttons();
        assertSame(input.accept(), buttons.get(0));
        assertSame(input.accept(), input.pane().defaultButton());
        field.setText("Hound");
        assertEquals("Hound", input.result(input.accept()));
        assertNull(input.result(buttons.get(1)));
        assertNull(input.result(null));
    }

    @Test
    void selectionInputGivesTheChosenValue() {
        Object[] values = { "A", "B", "C" };
        TokenOptionPane.Input input = TokenOptionPane.Input.of(new TokenDialogPane("Quality"), values, "B", null);
        JComboBox<?> select = assertInstanceOf(JComboBox.class, input.field());
        assertEquals("B", select.getSelectedItem());
        select.setSelectedIndex(2);
        assertEquals("C", input.result(input.accept()));
        assertNull(input.result(null));

        AtomicBoolean accepted = new AtomicBoolean();
        input.accept().addActionListener(event -> accepted.set(true));
        Object enter = select.getInputMap(JComponent.WHEN_FOCUSED)
              .get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
        select.getActionMap().get(enter).actionPerformed(new ActionEvent(select, ActionEvent.ACTION_PERFORMED, ""));
        assertTrue(accepted.get(), "Enter on the closed select presses OK");
    }

    @Test
    void optionsGiveTheirIndexAndTheFocusStartsOnTheInitialOne() {
        Object[] options = { "Continue", "Cancel" };
        TokenOptionPane.Options choices = TokenOptionPane.Options.of(new TokenDialogPane("Q"), options, options[1]);
        List<JButton> buttons = choices.pane().buttons();
        assertEquals(List.of("Continue", "Cancel"), buttons.stream().map(JButton::getText).toList());
        assertSame(buttons.get(0), choices.pane().defaultButton());
        assertSame(buttons.get(1), choices.pane().initialFocus());
        assertEquals(0, choices.result(buttons.get(0)));
        assertEquals(1, choices.result(buttons.get(1)));
        assertEquals(JOptionPane.CLOSED_OPTION, choices.result(null));
    }

    @Test
    void messageTypesBecomeStatuses() {
        assertEquals(Status.ERROR, TokenOptionPane.status(JOptionPane.ERROR_MESSAGE));
        assertEquals(Status.INFO, TokenOptionPane.status(JOptionPane.INFORMATION_MESSAGE));
        assertEquals(Status.WARNING, TokenOptionPane.status(JOptionPane.WARNING_MESSAGE));
        assertEquals(Status.QUESTION, TokenOptionPane.status(JOptionPane.QUESTION_MESSAGE));
        assertEquals(Status.NONE, TokenOptionPane.status(JOptionPane.PLAIN_MESSAGE));
    }

    @Test
    void messagesKeepTheirKind() {
        assertNull(TokenOptionPane.body("Plain text wraps in the dialog."));
        assertInstanceOf(JLabel.class, TokenOptionPane.body("<html><b>Bold</b></html>"));
        JTextField field = new JTextField();
        assertSame(field, TokenOptionPane.body(field));
        JPanel column = assertInstanceOf(JPanel.class, TokenOptionPane.body(new Object[] { "One", field }));
        assertEquals(2, column.getComponentCount());
        assertSame(field, column.getComponent(1));
    }

    @Test
    void textWithItsOwnLineBreaksGetsRoomForItsLongestLine() {
        assertEquals(Width.SMALL, TokenOptionPane.width("A long sentence ".repeat(20)));
        assertEquals(Width.SMALL, TokenOptionPane.width("Short\nlines"));
        assertTrue(TokenOptionPane.width("A line of eighty characters, as text blocks for JOptionPane were often wrapped.\nx")
              .pixels() > Width.SMALL.pixels());
    }

    @Test
    void searchStyleOnlyShowsWithAMegaMekTheme() throws Exception {
        JTextField field = TokenFields.searchStyle(new JTextField(), "Name or callsign");
        assertEquals("Name or callsign", field.getClientProperty(FlatClientProperties.PLACEHOLDER_TEXT));
        assertTrue(field.getClientProperty(FlatClientProperties.TEXT_FIELD_LEADING_ICON) != null);

        UIManager.setLookAndFeel(new MetalLookAndFeel());
        field.updateUI();
        assertNull(field.getClientProperty(FlatClientProperties.PLACEHOLDER_TEXT));
        assertNull(field.getClientProperty(FlatClientProperties.TEXT_FIELD_LEADING_ICON));

        UIManager.setLookAndFeel(new MegaMekDarkLaf());
        field.updateUI();
        assertEquals("Name or callsign", field.getClientProperty(FlatClientProperties.PLACEHOLDER_TEXT));
    }

    @Test
    void emptyTextOnlyFillsTheScrollPaneWithAMegaMekTheme() throws Exception {
        JTable table = TokenTables.emptyText(new JTable(), "Nothing here");
        assertTrue(table.getFillsViewportHeight());

        UIManager.setLookAndFeel(new MetalLookAndFeel());
        table.updateUI();
        assertFalse(table.getFillsViewportHeight());

        UIManager.setLookAndFeel(new MegaMekDarkLaf());
        table.updateUI();
        assertTrue(table.getFillsViewportHeight());

        UIManager.setLookAndFeel(new MetalLookAndFeel());
        JTable classic = TokenTables.emptyText(new JTable(), "Nothing here");
        assertFalse(classic.getFillsViewportHeight());
    }
}
