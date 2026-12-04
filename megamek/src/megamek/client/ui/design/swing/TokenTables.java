/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import java.awt.Color;
import java.awt.Component;
import java.awt.Insets;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.table.JTableHeader;

import com.formdev.flatlaf.util.UIScale;
import megamek.client.ui.design.ColorMath;
import megamek.client.ui.design.DesignTokens;

/**
 * The design system's tables for Swing (docs/design-system/tokens.md, Tables). The MegaMek look and feels draw every
 * {@link JTable} with the list's rows stretched across its columns: zebra stripes, a surface wash under the pointer
 * and, for the selection, the selection wash plus a selection marker at the row's leading edge. Headers are upper-case
 * {@code overline} labels on the table's own surface, aligned like their column. This adds an empty-state text.
 */
public final class TokenTables {
    /** The translucent surface wash painted over the row under the pointer, cells and all. */
    static final String HOVER_WASH = "MegaMek.table.hoverWash";
    /**
     * The cell margins at the table's two outer edges: the leading one leaves room for the selection marker, the
     * trailing one for the row shape's inset.
     */
    static final String EDGE_MARGINS = "MegaMek.table.edgeMargins";
    /** Client property freezing the header's hover look on a view column, for the design gallery. */
    static final String FROZEN_HEADER_HOVER = "MegaMek.tableHeader.frozenHover";
    /** The gap between a header's label and its sort chevron. */
    static final String SORT_ICON_GAP = "MegaMek.tableHeader.sortIconGap";

    private TokenTables() {
    }

    /**
     * Shows {@code text} in the muted color while {@code table} has no rows. With a MegaMek look and feel the table
     * then fills its scroll pane, so the text has somewhere to go; other look and feels leave the table as it was, so
     * code that also supports the classic themes can call this.
     */
    public static <T extends JTable> T emptyText(T table, String text) {
        table.putClientProperty(TokenLists.EMPTY_TEXT, text);
        if (table.getUI() instanceof TokenTableUI) {
            TokenTableUI.fillForEmptyText(table);
        }
        table.repaint();
        return table;
    }

    /**
     * The background of a table row flagged in {@code tone}, such as a deployed unit or an overdue loan: the tone's
     * status color, as faint as the hover tint, over the table's surface. A {@link TokenChips.Tone#NEUTRAL} row keeps
     * the surface. Pair it with {@link #statusForeground}, and say the state in words too, in a column or tooltip, so
     * color is never alone. For renderers that only run under a MegaMek look and feel; the color follows its mode.
     */
    public static Color statusBackground(TokenChips.Tone tone) {
        int surface = TokenDialogPane.token("surface.input").getRGB();
        if (tone == TokenChips.Tone.NEUTRAL) {
            return new Color(surface);
        }
        int wash = ColorMath.withAlpha(tone.edge().getRGB(), DesignTokens.shipped().alpha("tint.hover"));
        return new Color(ColorMath.over(wash, surface));
    }

    /**
     * The text color of a table row flagged in {@code tone}: the primary text on a status wash, and the secondary text
     * on a {@link TokenChips.Tone#NEUTRAL} row, which reads as set aside, such as a mothballed unit.
     */
    public static Color statusForeground(TokenChips.Tone tone) {
        return TokenDialogPane.token(tone == TokenChips.Tone.NEUTRAL ? "text.secondary" : "text.primary");
    }

    /**
     * Widens {@code insets} at the table's outer edges when {@code cell}, a renderer being painted, sits in the first
     * or last column. Renderers learn their cell's bounds before they paint, so the bounds tell the column apart.
     */
    static Insets withEdges(Component cell, Insets insets) {
        Insets edges = UIManager.getInsets(EDGE_MARGINS);
        JTable table = tableOf(cell);
        if (edges == null || table == null || table.getColumnCount() == 0) {
            return insets;
        }
        int total = table.getColumnModel().getTotalColumnWidth();
        int left = cell.getX();
        int right = left + cell.getWidth();
        boolean ltr = table.getComponentOrientation().isLeftToRight();
        int width = cell.getParent() == null || cell.getParent().getParent() == null
              ? total : cell.getParent().getParent().getWidth();
        boolean leading = ltr ? left <= 0 : right >= width;
        boolean trailing = ltr ? right >= total : left <= width - total;
        if (leading) {
            setSide(insets, ltr, UIScale.scale(edges.left));
        }
        if (trailing) {
            setSide(insets, !ltr, UIScale.scale(edges.right));
        }
        return insets;
    }

    private static void setSide(Insets insets, boolean left, int value) {
        if (left) {
            insets.left = value;
        } else {
            insets.right = value;
        }
    }

    private static JTable tableOf(Component cell) {
        JTable table = (JTable) SwingUtilities.getAncestorOfClass(JTable.class, cell);
        if (table != null) {
            return table;
        }
        JTableHeader header = (JTableHeader) SwingUtilities.getAncestorOfClass(JTableHeader.class, cell);
        return header == null ? null : header.getTable();
    }
}
