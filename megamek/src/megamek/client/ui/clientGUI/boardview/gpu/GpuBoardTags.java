/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Cell;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTheme;

/**
 * Short text on small plates over the board's hexes: the Damage overlay's expected damage centred on each tinted hex,
 * so the board says how much rather than only where, and the names of the bot order marks beside their hexes, a fire
 * mission hex's after its number. A second set, over the units' labels, holds the rolls a planned route needs.
 */
final class GpuBoardTags implements GpuHud.Component {
    /**
     * A plate's text and where it lies in stage units (y up): centred on {@code at}, or {@code beside} it, its left
     * edge there; a {@code number} other than 0 goes before the text in a ring of the colour {@code rgb}. The text is
     * in {@code ink}. An {@code away} direction (a unit vector) instead sets the plate just clear of {@code at} that
     * way, its nearest edge {@link #CLEAR} from it: beside a line through {@code at}.
     */
    record Tag(Vector2 at, String text, boolean beside, int number, int rgb, Color ink, Vector2 away) {
        Tag(Vector2 at, String text, boolean beside) {
            this(at, text, beside, 0, 0);
        }

        Tag(Vector2 at, String text, boolean beside, int number, int rgb) {
            this(at, text, beside, number, rgb, UiTheme.TEXT);
        }

        Tag(Vector2 at, String text, boolean beside, int number, int rgb, Color ink) {
            this(at, text, beside, number, rgb, ink, null);
        }
    }

    /** How far a plate set {@code away} stands clear of its point, past the route line's half width. */
    static final float CLEAR = 5;

    /** At most this many plates show; the board view leaves out hexes too small on the screen for one. */
    private static final int MOST = 400;

    private final UiKit ui;
    private final Group root = new Group();
    private final List<Plate> plates = new ArrayList<>();
    private List<Tag> tags = List.of();

    GpuBoardTags(GpuHudKit kit, String name) {
        ui = kit.ui;
        root.setName(name);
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
        private final Table badge = new Table();
        private final Label number = ui.label("", "hud-medium", 11, UiTheme.TEXT);
        private final Cell<Table> badgeCell;
        private String text;
        private int shownNumber;
        private int shownRgb;
        private Color shownInk;

        Plate() {
            table.setBackground(ui.skin.getDrawable("tip"));
            table.pad(1, 4, 1, 4);
            badge.add(number);
            badgeCell = table.add((Table) null);
            table.add(label);
            root.addActor(table);
        }

        void show(Tag tag) {
            if (!tag.ink().equals(shownInk)) {
                shownInk = tag.ink();
                label.getStyle().fontColor = shownInk;
            }
            if (!tag.text().equals(text) || tag.number() != shownNumber || tag.rgb() != shownRgb) {
                text = tag.text();
                shownNumber = tag.number();
                shownRgb = tag.rgb();
                label.setText(text);
                if (shownNumber == 0) {
                    badgeCell.setActor(null).padRight(0);
                } else {
                    badge.setBackground(ui.skin.newDrawable("number-ring", new Color(shownRgb << 8 | 0xFF)));
                    number.setText(String.valueOf(shownNumber));
                    badgeCell.setActor(badge).padRight(4);
                }
                table.pack();
            }
            float halfWidth = table.getWidth() / 2;
            float halfHeight = table.getHeight() / 2;
            Vector2 centre = new Vector2(tag.at());
            if (tag.away() != null) {
                // The plate's extent toward the line, so its nearest edge (or corner) stands CLEAR of it.
                centre.mulAdd(tag.away(), halfWidth * Math.abs(tag.away().x) + halfHeight * Math.abs(tag.away().y)
                      + CLEAR);
            } else if (tag.beside()) {
                centre.x += halfWidth;
            }
            table.setPosition(Math.round(centre.x - halfWidth), Math.round(centre.y - halfHeight));
            table.setVisible(true);
        }
    }
}
