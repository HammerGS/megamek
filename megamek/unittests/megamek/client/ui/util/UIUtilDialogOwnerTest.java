/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.util;

import static org.junit.jupiter.api.Assertions.assertSame;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JPanel;

import org.junit.jupiter.api.Test;

class UIUtilDialogOwnerTest {
    @Test
    void dialogOwnerIsTheReferencesWindow() {
        JFrame frame = new JFrame();
        JDialog dialog = new JDialog(frame);
        JPanel panel = new JPanel();
        JButton button = new JButton();
        panel.add(button);
        dialog.getContentPane().add(panel);
        try {
            assertSame(dialog, UIUtil.dialogOwner(button));
            assertSame(dialog, UIUtil.dialogOwner(dialog));
            assertSame(frame, UIUtil.dialogOwner(frame));
        } finally {
            dialog.dispose();
            frame.dispose();
        }
    }

    @Test
    void dialogOwnerFrameIsTheFrameAboveTheReferencesWindow() {
        JFrame frame = new JFrame();
        JDialog dialog = new JDialog(frame);
        JDialog nested = new JDialog(dialog);
        JButton button = new JButton();
        nested.getContentPane().add(button);
        try {
            assertSame(frame, UIUtil.dialogOwnerFrame(button));
            assertSame(frame, UIUtil.dialogOwnerFrame(frame));
        } finally {
            nested.dispose();
            dialog.dispose();
            frame.dispose();
        }
    }
}
