/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.gdx.UiKit.onChange;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.utils.Align;
import megamek.client.ui.Messages;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTheme;
import megamek.common.rolls.TargetRoll;

/**
 * One maneuver (TW p. 84) as a card in the maneuver picker: its glyph, its name over its thrust and control roll chips,
 * and what it does, or in coral why it can't be flown now. A card that can't be flown is disabled; a click on one that
 * can hands its {@link megamek.common.ManeuverType} to the picker.
 */
final class GpuManeuverCard {
    static final float WIDTH = 172;
    static final float HEIGHT = 86;

    private final UiButton button;
    private final Label name;
    private final Label thrust;
    private final Label roll;
    private final Label text;

    GpuManeuverCard(UiKit ui, int type, Runnable choose) {
        button = new UiButton(ui, "hud");
        button.setName("dock-maneuver-" + type);
        button.pad(8, 10, 8, 10);
        UiKit.Icon glyph = ui.icon("maneuver-" + type, 24, Color.WHITE);
        button.icons.add(glyph);
        name = ui.label(UiTheme.upper(GpuFlightActions.name(type)), "hud-title", 12, UiTheme.TEXT);
        name.setEllipsis(true);
        thrust = ui.chip("", UiKit.Tone.NORMAL);
        UiKit.size(thrust, "hud-sub", 9);
        roll = ui.chip("", UiKit.Tone.WARN);
        UiKit.size(roll, "hud-sub", 9);
        Table chips = new Table();
        chips.add(thrust).left();
        chips.add(roll).left().padLeft(4);
        chips.add().expandX();
        Table lines = new Table();
        lines.add(name).growX().minWidth(0).left().row();
        lines.add(chips).growX().left().padTop(3);
        Table top = new Table();
        top.add(glyph).top().padRight(9);
        top.add(lines).growX().minWidth(0);
        text = ui.label("", "hud-sub", 10.5f, UiTheme.MUTED);
        text.setWrap(true);
        text.setAlignment(Align.topLeft);
        button.add(top).growX().minWidth(0).top().row();
        button.add(text).grow().minWidth(0).padTop(6);
        onChange(button, choose);
    }

    UiButton button() {
        return button;
    }

    /** Shows {@code maneuver}: its thrust and roll, and what it does, or why it can't be flown, disabled. */
    void show(GpuFlightActions.Maneuver maneuver) {
        boolean able = maneuver.able();
        button.setDisabled(!able);
        thrust.setText(UiTheme.upper(Messages.getString("GpuBoard.hud.flight.card.thrust", maneuver.thrust())));
        roll.setText(UiTheme.upper(roll(maneuver.target())));
        text.setText(able ? maneuver.effect() : maneuver.why());
        name.setColor(able ? UiTheme.TEXT : UiTheme.DISABLED);
        thrust.setColor(able ? UiKit.Tone.NORMAL.color : UiTheme.DISABLED);
        roll.setColor(able ? UiKit.Tone.WARN.color : UiTheme.DISABLED);
        text.setColor(able ? UiTheme.MUTED : UiTheme.CORAL);
    }

    /** A control roll's target, "Roll 6+", or "No roll" where MegaMek needs none. */
    static String roll(int target) {
        if ((target <= TargetRoll.CHECK_FALSE) || (target >= TargetRoll.AUTOMATIC_FAIL)) {
            return Messages.getString("GpuBoard.hud.flight.card.rollNone");
        }
        return Messages.getString("GpuBoard.hud.flight.card.roll", Math.max(2, target));
    }
}
