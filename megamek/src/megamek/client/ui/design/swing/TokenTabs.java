/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.SwingConstants;

import com.formdev.flatlaf.FlatClientProperties;
import megamek.client.ui.design.DesignTokens;
import megamek.client.ui.design.swing.TokenButtons.Size;

/**
 * The design system's tabs for Swing (docs/design-system/tokens.md, Tabs): secondary labels on the window surface, a
 * selection-color underline under the selected tab and a hairline under the strip. The MegaMek look and feels draw every tab
 * pane this way at the compact size; this gives a tab pane the regular size, for top-level page switching.
 */
public final class TokenTabs {
    private TokenTabs() {
    }

    public static JTabbedPane tabs(Size size) {
        return size(new JTabbedPane(), size);
    }

    /**
     * Gives a tab pane the tab height and side padding of {@code size}; its titles follow their screen's text case
     * mode ({@link TokenPresentation}).
     */
    public static <T extends JTabbedPane> T size(T tabs, Size size) {
        int side = Math.round(DesignTokens.shipped().space().get(size == Size.REGULAR ? "lg" : "md"));
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_HEIGHT, size.height());
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_INSETS, new Insets(0, side, 0, side));
        return TokenPresentation.role(tabs, "tab");
    }

    /**
     * Shows or hides a dot badge after the title of tab {@code index}, for "something new" there, such as unread log
     * lines (docs/design-system/tokens.md, Chips and badges). A tab with a {@link JLabel} as its tab component gets the
     *      dot on that label; a tab with any other tab component, or with an icon of its own, gets none, since the dot is
          * the tab's icon; nor does any tab under a classic theme, which hides a dot already shown. Call it again after a
          * theme change.
     *
     * @return whether the dot shows, so the caller can mark the tab its classic way when it doesn't
     */
    public static boolean dot(JTabbedPane tabs, int index, boolean shown) {
        Icon dot = shown && TokenLafDefaults.isActive() ? DotIcon.INSTANCE : null;
        Component tab = tabs.getTabComponentAt(index);
        if (tab instanceof JLabel label) {
            if (label.getIcon() != null && !(label.getIcon() instanceof DotIcon)) {
                return false;
            }
            label.setHorizontalTextPosition(SwingConstants.LEADING);
            label.setIcon(dot);
        } else if (tab != null) {
            return false;
        } else {
            if (tabs.getIconAt(index) != null && !(tabs.getIconAt(index) instanceof DotIcon)) {
                return false;
            }
            if (dot != null) {
                tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_ICON_PLACEMENT, SwingConstants.TRAILING);
            }
            tabs.setIconAt(index, dot);
        }
        return dot != null;
    }

    /** The dot badge as a tab icon: {@code md} (8) across in {@code accent.primary}, with no ring beside a title. */
    private static final class DotIcon implements Icon {
        private static final DotIcon INSTANCE = new DotIcon();

        @Override
        public void paintIcon(Component component, Graphics graphics, int x, int y) {
            if (!TokenLafDefaults.isActive()) {
                return;
            }
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(TokenDialogPane.token("accent.primary"));
                int side = getIconWidth();
                g.fill(new Ellipse2D.Float(x, y, side, side));
            } finally {
                g.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            return TokenDialogPane.space("md");
        }

        @Override
        public int getIconHeight() {
            return getIconWidth();
        }
    }
}
