/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.ClickListener;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Touchable;
import megamek.client.ui.widgets.UiFont;

/**
 * Planetary conditions beside the forces (C.1 G1, plan B11), shown while the View menu's planetary conditions
 * preference is on. Collapsed it is a one-line strip of only the conditions that differ from the standard ones
 * ("Normal conditions" without any); a click expands it to the lines of MegaMek's planetary conditions overlay, and a
 * click on that card's header collapses it again. The close button runs the View-menu item.
 */
final class GpuConditionsCard implements GpuHud.Component {
    private static final String FONT = "hud-body";
    private static final String SEPARATOR = " \u00B7 ";

    private final UiKit ui;
    private final GpuHudState state;
    private final Table root;
    private final Cell<Table> content;
    private final Table strip = new Table();
    private final Label summary;
    private final Table full = new Table();
    private final Table lines = new Table();
    private final UiButton close;
    private List<String> shown;
    /** The View-menu item's command of the current frame, or null when it is missing or disabled. */
    private Runnable toggle;

    GpuConditionsCard(GpuHudKit kit, GpuBoardSource source, GpuHudState state) {
        ui = kit.ui;
        this.state = state;
        root = ui.panel();
        root.setName("conditions-card");

        strip.setName("conditions-strip");
        strip.pad(8, 14, 8, 10);
        summary = ui.label("", FONT, 12.5f, UiTheme.ACCENT);
        summary.setEllipsis(true);
        summary.setName("conditions-summary");
        strip.add(summary).growX().minWidth(0).left();
        strip.add(ui.icon("chevron-down", 16, UiTheme.MUTED)).padLeft(8);
        strip.setTouchable(Touchable.enabled);
        ui.tip(strip).setText(Messages.getString("GpuBoard.hud.conditions.expandTip"));
        strip.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                state.conditionsExpanded = true;
            }
        });

        close = ui.closeButton(() -> {
            if (toggle != null) {
                toggle.run();
            }
        });
        close.setName("conditions-close");
        Table header = ui.header(Messages.getString("GpuBoard.hud.conditions.title"), null,
              ui.icon("chevron-up", 16, UiTheme.MUTED), close);
        header.setName("conditions-header");
        header.setTouchable(Touchable.enabled);
        ui.tip(header).setText(Messages.getString("GpuBoard.hud.conditions.collapseTip"));
        header.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                if (!close.isAscendantOf(event.getTarget())) {
                    state.conditionsExpanded = false;
                }
            }
        });
        full.add(header).growX().row();
        lines.top().left();
        lines.defaults().left().growX().minWidth(0);
        full.add(lines).growX().pad(0, 14, 12, 14);
        content = root.add(strip).growX();
    }

    @Override
    public Actor actor() {
        return root;
    }

    /** The strip's width for its summary, at most {@code room}. */
    float stripWidth(float room) {
        return Math.min(room, root.getPadLeft() + root.getPadRight() + strip.getPrefWidth());
    }

    @Override
    public void update(GpuHud.Inputs inputs) {
        GpuBoardActions.PhaseInfo phase = inputs.frame().panels().phase();
        List<String> notable = phase.notable();
        // Unusual conditions only: normal weather is the default and would take room from the board in every phase.
        boolean quiet = notable.isEmpty() && !state.conditionsExpanded;
        root.setVisible(inputs.preferences().conditionsVisible() && !quiet);
        summary.setText(notable.isEmpty() ? Messages.getString("GpuBoard.hud.conditions.normal")
              : String.join(SEPARATOR, notable));
        List<String> next = phase.conditions();
        if (!next.equals(shown)) {
            shown = next;
            lines.clearChildren();
            UiFont font = ui.skin.getFont(FONT);
            for (String line : next) {
                String text = drawable(line, font);
                // A line of indicators only (labels and values off) may have nothing left to draw.
                if (!text.isEmpty()) {
                    Label label = ui.label(text, FONT, 12.5f, UiTheme.ACCENT);
                    label.setEllipsis(true);
                    // CSS line-height 1.35
                    lines.add(label).height(17).row();
                }
            }
        }
        Table wanted = state.conditionsExpanded ? full : strip;
        if (content.getActor() != wanted) {
            content.setActor(wanted);
        }
        BoardScene.Command command = GpuBoardActions.menuItem(inputs.frame().globalCommands(),
              ClientGUI.VIEW_PLANETARY_CONDITIONS_OVERLAY);
        toggle = command == null || !command.enabled() ? null : command.action();
        close.setDisabled(toggle == null);
    }

    /** Omit unsupported weather indicators instead of adding question marks to the summary. */
    private static String drawable(String line, UiFont font) {
        StringBuilder text = new StringBuilder();
        line.codePoints().filter(point -> Character.isWhitespace(point) || font.glyph(point).codePoint() == point)
              .forEach(text::appendCodePoint);
        return text.toString().strip();
    }
}
