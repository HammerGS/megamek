/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import java.awt.Component;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.SwingConstants;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.ui.FlatUIUtils;
import jakarta.annotation.Nullable;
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
     * dot on that label; a tab with any other tab component, or with an icon of its own, gets none, since the dot is the
     * tab's icon; nor does any tab under a classic theme, which hides a dot already shown. Call it again after a theme
     * change.
     *
     * @return whether the dot shows, so the caller can mark the tab its classic way when it doesn't
     */
    public static boolean dot(JTabbedPane tabs, int index, boolean shown) {
        return badge(tabs, index, shown ? DotIcon.INSTANCE : null);
    }

    /**
     * Shows a count badge after the title of tab {@code index}, such as the patients waiting in a tab, or hides it at
     * 0 or less (docs/design-system/tokens.md, Chips and badges). It follows {@link #dot}'s rules: none on a tab with a
     * tab component other than a {@link JLabel} or with an icon of its own, nor under a classic theme. Tell screen
     * readers what the count means with the tab's tooltip or the pane's accessible description.
     *
     * @return whether the count shows, so the caller can show it its classic way when it doesn't
     */
    public static boolean count(JTabbedPane tabs, int index, int count, TokenBadge.Tone tone) {
        return badge(tabs, index, count > 0 ? new CountIcon(count, tone) : null);
    }

    private static boolean badge(JTabbedPane tabs, int index, @Nullable BadgeIcon wanted) {
        Icon badge = TokenLafDefaults.isActive() ? wanted : null;
        Component tab = tabs.getTabComponentAt(index);
        if (tab instanceof JLabel label) {
            if (label.getIcon() != null && !(label.getIcon() instanceof BadgeIcon)) {
                return false;
            }
            label.setHorizontalTextPosition(SwingConstants.LEADING);
            label.setIcon(badge);
        } else if (tab != null) {
            return false;
        } else {
            if (tabs.getIconAt(index) != null && !(tabs.getIconAt(index) instanceof BadgeIcon)) {
                return false;
            }
            if (badge != null) {
                tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_ICON_PLACEMENT, SwingConstants.TRAILING);
            }
            tabs.setIconAt(index, badge);
        }
        return badge != null;
    }

    /** A badge this class shows as a tab's icon, which it may replace or hide. */
    private abstract static class BadgeIcon implements Icon {
    }

    /**
     * The count badge as a tab icon: an {@code icon.sm} (16) high pill in its tone, at least as wide as it is high,
     * with {@code caption} digits in {@code text.onAccent}, "99+" above {@link TokenBadge#MAX_SHOWN}; with no ring
     * beside a title.
     */
    static final class CountIcon extends BadgeIcon {
        private final int count;
        private final TokenBadge.Tone tone;

        CountIcon(int count, TokenBadge.Tone tone) {
            this.count = count;
            this.tone = tone;
        }

        String shown() {
            return count > TokenBadge.MAX_SHOWN ? TokenBadge.MAX_SHOWN + "+" : Integer.toString(count);
        }

        private static Font font() {
            return TokenFonts.font("label").deriveFont(TokenFonts.font("caption").getSize2D());
        }

        @Override
        public void paintIcon(Component component, Graphics graphics, int x, int y) {
            if (!TokenLafDefaults.isActive()) {
                return;
            }
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int width = getIconWidth();
                int height = getIconHeight();
                g.setColor(tone.color());
                g.fill(new RoundRectangle2D.Float(x, y, width, height, height, height));
                FlatUIUtils.setRenderingHints(g);
                Font font = font();
                FontMetrics metrics = component.getFontMetrics(font);
                String text = shown();
                g.setFont(font);
                g.setColor(TokenDialogPane.token("text.onAccent"));
                FlatUIUtils.drawString(component instanceof JComponent c ? c : null, g, text,
                      x + (width - metrics.stringWidth(text)) / 2,
                      y + (height - metrics.getHeight()) / 2 + metrics.getAscent());
            } finally {
                g.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            double digits = font().getStringBounds(shown(), new FontRenderContext(null, true, true)).getWidth();
            return Math.max(getIconHeight(), (int) Math.ceil(digits) + 2 * TokenDialogPane.space("xs"));
        }

        @Override
        public int getIconHeight() {
            return TokenChips.scaledSize("icon.sm");
        }
    }

    /** The dot badge as a tab icon: {@code md} (8) across in {@code accent.primary}, with no ring beside a title. */
    private static final class DotIcon extends BadgeIcon {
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
