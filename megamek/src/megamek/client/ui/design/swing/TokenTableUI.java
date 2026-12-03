/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.CellRendererPane;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.UIManager;
import javax.swing.plaf.ComponentUI;

import com.formdev.flatlaf.ui.FlatTableUI;

/**
 * Tables of the MegaMek look and feels (docs/design-system/tokens.md, Tables). FlatLaf rounds and insets the zebra
 * stripes and the selection across the whole row; this adds the surface wash under the pointer, the selection marker on
 * selected rows and the empty-state text of {@link TokenTables#emptyText}. The wash goes over the cells, so rows whose
 * renderers paint their own background still show it.
 */
public class TokenTableUI extends FlatTableUI {
    /** Client property keeping whether the table filled its scroll pane before the empty text made it. */
    private static final String FILLED_BEFORE = "MegaMek.table.filledBefore";

    private final MouseAdapter hoverTracker = new MouseAdapter() {
        @Override
        public void mouseMoved(MouseEvent e) {
            setHoverRow(rowAt(e.getPoint()));
        }

        @Override
        public void mouseDragged(MouseEvent e) {
            setHoverRow(rowAt(e.getPoint()));
        }

        @Override
        public void mouseExited(MouseEvent e) {
            setHoverRow(-1);
        }
    };
    private int hoverRow = -1;
    private RowWash wash;

    public static ComponentUI createUI(JComponent c) {
        return new TokenTableUI();
    }

    @Override
    public void installUI(JComponent c) {
        super.installUI(c);
        table.remove(rendererPane);
        rendererPane = new EnablingPane();
        table.add(rendererPane);
        if (table.getClientProperty(TokenLists.EMPTY_TEXT) != null) {
            fillForEmptyText(table);
        }
    }

    @Override
    public void uninstallUI(JComponent c) {
        // Another look and feel gets the table back as it was before it filled its scroll pane for the empty text
        if (c.getClientProperty(FILLED_BEFORE) instanceof Boolean before && c instanceof JTable owner) {
            owner.setFillsViewportHeight(before);
            owner.putClientProperty(FILLED_BEFORE, null);
        }
        super.uninstallUI(c);
    }

    /** Makes {@code table} fill its scroll pane for the empty text, remembering whether it did already. */
    static void fillForEmptyText(JTable table) {
        if (table.getClientProperty(FILLED_BEFORE) == null) {
            table.putClientProperty(FILLED_BEFORE, table.getFillsViewportHeight());
        }
        table.setFillsViewportHeight(true);
    }

    @Override
    protected void installListeners() {
        super.installListeners();
        wash = new RowWash(table);
        table.addMouseListener(hoverTracker);
        table.addMouseMotionListener(hoverTracker);
    }

    @Override
    protected void uninstallListeners() {
        table.removeMouseListener(hoverTracker);
        table.removeMouseMotionListener(hoverTracker);
        hoverRow = -1;
        wash.clear();
        super.uninstallListeners();
    }

    @Override
    public void paint(Graphics g, JComponent c) {
        super.paint(g, c);
        if (table.getRowCount() == 0) {
            if (c.getClientProperty(TokenLists.EMPTY_TEXT) instanceof String text && !text.isEmpty()) {
                TokenLists.paintEmptyText(g, c, text, table.getRowHeight());
            }
            return;
        }
        if (!table.isEnabled() || table.getColumnCount() == 0) {
            return;
        }
        Rectangle clip = g.getClipBounds();
        if (clip == null) {
            clip = new Rectangle(0, 0, table.getWidth(), table.getHeight());
        }
        int first = table.rowAtPoint(new Point(clip.x, clip.y));
        int last = table.rowAtPoint(new Point(clip.x, clip.y + clip.height - 1));
        first = first < 0 ? 0 : first;
        last = last < 0 ? table.getRowCount() - 1 : last;
        boolean marked = table.getRowSelectionAllowed() && !table.getColumnSelectionAllowed();
        int frozen = TokenLists.frozenHover(table);
        Color hover = UIManager.getColor(TokenTables.HOVER_WASH);
        for (int row = first; row <= last; row++) {
            boolean selected = table.isRowSelected(row);
            Color color = selected ? null : wash.color(row, frozen, hover);
            if (color != null) {
                Rectangle bounds = rowBounds(row);
                TokenLists.paintWash(g, color, bounds.x, bounds.y, bounds.width, bounds.height, selectionInsets,
                      selectionArc);
            }
            if (selected && marked) {
                Rectangle bounds = rowBounds(row);
                TokenLists.paintMarker(g, table, bounds.x, bounds.y, bounds.width, bounds.height, selectionInsets);
            }
        }
    }

    /** The row's full width across every column. */
    private Rectangle rowBounds(int row) {
        return table.getCellRect(row, 0, true).union(table.getCellRect(row, table.getColumnCount() - 1, true));
    }

    private int rowAt(Point point) {
        return table.columnAtPoint(point) < 0 ? -1 : table.rowAtPoint(point);
    }

    private void setHoverRow(int row) {
        if (row == hoverRow) {
            return;
        }
        wash.moveTo(row);
        repaintRow(hoverRow);
        hoverRow = row;
        repaintRow(hoverRow);
    }

    private void repaintRow(int row) {
        if (row >= 0 && row < table.getRowCount() && table.getColumnCount() > 0) {
            table.repaint(rowBounds(row));
        }
    }

    /**
     * Paints each cell enabled like its table, so a disabled table's text dims as a disabled list's does. Swing's
     * table renderers leave that to whoever calls them.
     */
    private final class EnablingPane extends CellRendererPane {
        @Override
        public void paintComponent(Graphics g, Component cell, Container parent, int x, int y, int w, int h,
              boolean shouldValidate) {
            boolean enabled = cell.isEnabled();
            cell.setEnabled(enabled && table.isEnabled());
            super.paintComponent(g, cell, parent, x, y, w, h, shouldValidate);
            cell.setEnabled(enabled);
        }
    }
}
