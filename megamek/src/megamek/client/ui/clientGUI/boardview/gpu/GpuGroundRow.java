/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.gdx.UiKit.onChange;
import static megamek.client.ui.gdx.UiKit.text;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.ui.TextTooltip;
import jakarta.annotation.Nullable;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTheme;

/**
 * The ground dock's actions row (mock 8, panel 5), under the gaits: Evade with what it costs, the searchlight on or
 * off, and Lay mine with the mines left, which opens the mine form. Only the actions the unit has get a slot; a unit
 * without any has no row.
 */
final class GpuGroundRow {
    static final String EVADE = "evade";
    static final String LIGHT = "light";
    static final String MINE = "mine";

    /** The dock's action button: its glyph, caption key, name and whether it opens a form (a chevron). */
    interface Buttons {
        UiButton action(String icon, String key, String name, boolean opens);
    }

    private final Table row = new Table();
    private final UiButton evade;
    private final UiButton light;
    private final UiButton mine;
    private final TextTooltip evadeTip;
    private final TextTooltip lightTip;
    private final TextTooltip mineTip;
    private final TextButton.TextButtonStyle plain;
    private final TextButton.TextButtonStyle amber;
    private final TextButton.TextButtonStyle mint;

    GpuGroundRow(UiKit ui, Buttons buttons, TextButton.TextButtonStyle plain, TextButton.TextButtonStyle amber,
          TextButton.TextButtonStyle mint, Runnable onEvade, Runnable onLight, Runnable onMine) {
        this.plain = plain;
        this.amber = amber;
        this.mint = mint;
        row.setName("dock-ground-actions");
        evade = buttons.action("evade", "GpuBoard.hud.flight.act.evade", "dock-ground-evade", false);
        evadeTip = ui.tip(evade);
        onChange(evade, onEvade);
        light = buttons.action("searchlight", "GpuBoard.hud.ground.act.light", "dock-ground-light", false);
        lightTip = ui.tip(light);
        onChange(light, onLight);
        mine = buttons.action("mine", "GpuBoard.hud.ground.act.mine", "dock-ground-mine", true);
        mineTip = ui.tip(mine);
        onChange(mine, onMine);
    }

    /** The row's slots for the unit's actions, empty for none. */
    static List<String> slots(@Nullable GpuGroundActions actions) {
        List<String> slots = new ArrayList<>();
        if (actions != null) {
            if (actions.evade() != null) {
                slots.add(EVADE);
            }
            if (actions.light() != null) {
                slots.add(LIGHT);
            }
            if (!actions.mines().isEmpty()) {
                slots.add(MINE);
            }
        }
        return slots;
    }

    /** The row with a button per slot, {@code height} tall and {@code gap} apart; null for no slot. */
    @Nullable Table layout(List<String> slots, float height, float gap) {
        row.clearChildren();
        for (String slot : slots) {
            UiButton button = switch (slot) {
                case EVADE -> evade;
                case LIGHT -> light;
                default -> mine;
            };
            row.add(button).growX().uniformX().minWidth(0).height(height).padLeft(row.getCells().isEmpty() ? 0 : gap);
        }
        return row.getCells().isEmpty() ? null : row;
    }

    /** One frame's actions of the unit {@code name}. */
    void show(GpuGroundActions actions, String name) {
        GpuGroundActions.Evade evading = actions.evade();
        if (evading != null) {
            boolean on = evading.planned();
            evade.setDisabled(!on && (evading.why() != null));
            style(evade, on ? amber : plain);
            evade.setText(UiTheme.upper(text(on ? "GpuBoard.hud.flight.act.evading"
                  : "GpuBoard.hud.flight.act.evade")));
            String price = (evading.heat() > 0) ? text("GpuBoard.hud.ground.evadeSubHeat", evading.bonus(),
                  evading.heat()) : text("GpuBoard.hud.ground.evadeSub", evading.bonus());
            // As in the flight row, the amber fill and EVADING say it is on; the sub keeps its price
            sub(evade, !on && (evading.why() != null) ? evading.why() : price);
            evadeTip.getActor().setText(on ? text("GpuBoard.hud.ground.evadeOffTip")
                  : (evading.why() != null) ? evading.why()
                  : text("GpuBoard.hud.ground.evadeTip", evading.bonus(), name));
        }
        GpuGroundActions.Light lit = actions.light();
        if (lit != null) {
            style(light, lit.on() ? mint : plain);
            sub(light, text("GpuBoard.hud.ground.lightSub"));
            lightTip.getActor().setText(text(lit.planned() ? "GpuBoard.hud.ground.lightUndoTip"
                  : lit.on() ? "GpuBoard.hud.ground.lightOffTip" : "GpuBoard.hud.ground.lightOnTip"));
        }
        if (!actions.mines().isEmpty()) {
            GpuGroundActions.Mine laying = actions.laying();
            int left = actions.minesLeft();
            style(mine, (laying != null) ? mint : plain);
            mine.setDisabled((laying == null) && ((left == 0) || (actions.mineWhy() != null)));
            sub(mine, (laying != null) ? text("GpuBoard.hud.ground.mineLayingSub", laying.name())
                  : (left == 0) ? text("GpuBoard.hud.ground.mine.none")
                  : (actions.mineWhy() != null) ? actions.mineWhy()
                  : text("GpuBoard.hud.ground.mine.left", left));
            mineTip.getActor().setText((laying == null) && (actions.mineWhy() != null) ? actions.mineWhy()
                  : text("GpuBoard.hud.ground.mineTip"));
        }
    }

    private static void style(UiButton button, TextButton.TextButtonStyle style) {
        if (button.getStyle() != style) {
            button.setStyle(style);
        }
    }

    private static void sub(UiButton button, String text) {
        button.details.getFirst().setText(text);
    }
}
