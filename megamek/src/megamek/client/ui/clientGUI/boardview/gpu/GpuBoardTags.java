/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTheme;

/**
 * Short text on small plates over the board's hexes: the Damage overlay's expected damage centred on each tinted hex,
 * so the board says how much rather than only where, and the names of the bot role marks beside their hexes.
 */
final class GpuBoardTags implements GpuHud.Component {
    /**
     * A plate's text and where it lies in stage units (y up): centred on {@code at}, or {@code beside} it, its left
     * edge there.
     */
    record Tag(Vector2 at, String text, boolean beside) { }

    /** At most this many plates show; the board view leaves out hexes too small on the screen for one. */
    private static final int MOST = 400;

    private final UiKit ui;
    private final Group root = new Group();
    private final List<Plate> plates = new ArrayList<>();
    private List<Tag> tags = List.of();

    GpuBoardTags(GpuHudKit kit) {
        ui = kit.ui;
        root.setName("board-tags");
        root.setTransform(false);
        root.setTouchable(Touchable.disabled);
    }

    @Override
    public Actor actor() {
        return root;
    }

    /** This frame's tags, from the board view. */
    void tags(List<Tag> tags) {
        this.tags = tags;
    }

    @Override
    public void update(GpuHud.Inputs inputs) {
        boolean hidden = inputs.dialog() != null || inputs.view().playbackBusy();
        int shown = 0;
        for (Tag tag : hidden ? List.<Tag>of() : tags) {
            if (shown == MOST) {
                break;
            }
            if (shown == plates.size()) {
                plates.add(new Plate());
            }
            plates.get(shown++).show(tag);
        }
        for (int index = shown; index < plates.size(); index++) {
            plates.get(index).table.setVisible(false);
        }
    }

    private final class Plate {
        private final Table table = new Table();
        private final Label label = ui.label("", "hud-medium", 12, UiTheme.TEXT);
        private String text;

        Plate() {
            table.setBackground(ui.skin.getDrawable("tip"));
            table.pad(0, 4, 0, 4);
            table.add(label);
            root.addActor(table);
        }

        void show(Tag tag) {
            if (!tag.text().equals(text)) {
                text = tag.text();
                label.setText(text);
                table.pack();
            }
            float x = tag.beside() ? tag.at().x : tag.at().x - table.getWidth() / 2;
            table.setPosition(x, tag.at().y - table.getHeight() / 2);
            table.setVisible(true);
        }
    }
}
