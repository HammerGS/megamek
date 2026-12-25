/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Align;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Touchable;
import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * Short text on small plates over the board's hexes: the Damage overlay's expected damage centred on each tinted hex,
 * so the board says how much rather than only where, and the names of the bot order marks beside their hexes, a fire
 * mission hex's after its number. A second set, below units and movement ghosts, holds the rolls a plan needs; the
 * pointer over one of those opens a card that breaks its rolls down.
 */
final class GpuBoardTags implements GpuHud.Component {
    /**
     * A plate's text and where it lies in stage units (y up): centred on {@code at}, or {@code beside} it, its left
     * edge there; a {@code number} other than 0 goes before the text in a ring of the colour {@code rgb}. The text is
     * in {@code ink}. An {@code away} direction (a unit vector) instead sets the plate just clear of {@code at} that
     * way, its nearest edge {@link #CLEAR} from it: beside a line through {@code at}. A route roll's plate carries its
     * {@code roll}, which the hover card breaks down. A vector annotation keeps its {@code guide} visible.
     */
    record Tag(Vector2 at, String text, boolean beside, int number, int rgb, Color ink, Vector2 away,
          GpuMovePlan.Roll roll, GpuCardPlacement.Line guide) {
        Tag(Vector2 at, String text, boolean beside, int number, int rgb, Color ink, Vector2 away,
              GpuMovePlan.Roll roll) {
            this(at, text, beside, number, rgb, ink, away, roll, null);
        }

        Tag(Vector2 at, String text, boolean beside) {
            this(at, text, beside, 0, 0);
        }

        Tag(Vector2 at, String text, boolean beside, int number, int rgb) {
            this(at, text, beside, number, rgb, UiTheme.TEXT);
        }

        Tag(Vector2 at, String text, boolean beside, int number, int rgb, Color ink) {
            this(at, text, beside, number, rgb, ink, null, null);
        }
    }

    /** How far a plate set {@code away} stands clear of its point, past the route line's half width. */
    static final float CLEAR = 5;

    /** At most this many plates show; the board view leaves out hexes too small on the screen for one. */
    private static final int MOST = 400;
    /** The hover card's gap to its plate and to the window's edges. */
    private static final float CARD_GAP = 6;
    private static final float EDGE = 8;

    private final UiKit ui;
    private final GpuMoveConfirm movement;
    private final Map<Coords, Float> bases = new HashMap<>();
    private final List<Rectangle> occupied = new ArrayList<>();
    private final Group root = new Group();
    private final List<Plate> plates = new ArrayList<>();
    private List<Tag> tags = List.of();
    /** The breakdown of the route roll under the pointer, on its own layer over the board's other popovers. */
    private final Table card = new Table();
    private final Group cardLayer = new Group();
    private GpuMovePlan.Roll carded;

    GpuBoardTags(GpuHudKit kit, String name) {
        this(kit, name, null);
    }

    GpuBoardTags(GpuHudKit kit, String name, GpuMoveConfirm movement) {
        ui = kit.ui;
        this.movement = movement;
        root.setName(name);
        root.setTransform(false);
        root.setTouchable(Touchable.disabled);
        card.setName(name + "-card");
        card.setBackground(ui.skin.getDrawable("panel-pop"));
        card.pad(7, 9, 8, 9);
        card.setVisible(false);
        cardLayer.setName(name + "-card-layer");
        cardLayer.setTransform(false);
        cardLayer.setTouchable(Touchable.disabled);
        cardLayer.addActor(card);
    }

    @Override
    public Actor actor() {
        return root;
    }

    /** The hovered roll's card, for a window-sized slot above the chips and the hex's hover card. */
    Actor card() {
        return cardLayer;
    }

    /** This frame's tags, from the board view. */
    void tags(List<Tag> tags) {
        this.tags = tags;
    }

    @Override
    public void update(GpuHud.Inputs inputs) {
        boolean hidden = inputs.dialog() != null || inputs.view().playbackBusy();
        occupied.clear();
        bases.clear();
        if (movement != null && !hidden && inputs.frame().scene() != null
              && tags.stream().anyMatch(tag -> tag.guide() != null || tag.roll() != null && !tag.roll().checks().isEmpty())) {
            movement.movementBounds(occupied, bases);
        }
        int shown = 0;
        for (Tag tag : hidden ? List.<Tag>of() : tags) {
            if (shown == MOST) {
                break;
            }
            if (shown == plates.size()) {
                plates.add(new Plate());
            }
            plates.get(shown++).show(tag, inputs);
        }
        for (int index = shown; index < plates.size(); index++) {
            plates.get(index).table.setVisible(false);
        }
        showCard(hovered(shown));
    }

    /** The shown plate under the pointer that carries a route roll, or null. */
    private Plate hovered(int shown) {
        var stage = root.getStage();
        if (stage == null) {
            return null;
        }
        var pointer = root.stageToLocalCoordinates(stage.screenToStageCoordinates(
              new Vector2(stage.host().pointerX(), stage.host().pointerY())));
        for (int index = shown - 1; index >= 0; index--) {
            Plate plate = plates.get(index);
            Table table = plate.table;
            if (plate.roll != null && pointer.x >= table.getX() && pointer.x <= table.getX() + table.getWidth()
                  && pointer.y >= table.getY() && pointer.y <= table.getY() + table.getHeight()) {
                return plate;
            }
        }
        return null;
    }

    /**
     * The hovered plate's card: the roll's kind, then each roll's reason, its base skill and modifiers, and what it
     * needs. A check below a unit opens downwards too, if there is room.
     */
    private void showCard(Plate plate) {
        card.setVisible(plate != null);
        if (plate == null) {
            return;
        }
        if (!plate.roll.equals(carded)) {
            carded = plate.roll;
            card.clearChildren();
            card.add(ui.label(UiTheme.upper(carded.title()), "hud-name", 12, Color.WHITE)).colspan(2).left()
                  .padBottom(2).row();
            for (GpuMovePlan.Check check : carded.checks()) {
                if (!check.reason().isEmpty()) {
                    card.add(ui.label(check.reason(), "hud-medium", 11, UiTheme.AMBER)).colspan(2).left()
                          .padTop(4).row();
                }
                for (String modifier : check.modifiers()) {
                    String[] parts = modifier.split("\t", 2);
                    card.add(ui.label(parts[0], "hud-small", 11, UiTheme.ACCENT)).left().expandX();
                    card.add(ui.label(parts.length > 1 ? parts[1] : "", "hud-medium", 11, UiTheme.TEXT)).right()
                          .padLeft(12).row();
                }
                card.add(ui.label(check.needs(), "hud-medium", 11, UiTheme.TEXT)).colspan(2).left().padTop(2)
                      .row();
            }
            card.pack();
        }
        Table table = plate.table;
        float x = table.getX() + table.getWidth() / 2 - card.getWidth() / 2;
        float y = table.getY() + table.getHeight() + CARD_GAP;
        if (y + card.getHeight() > root.getStage().getHeight() - EDGE
              || (plate.below && table.getY() >= card.getHeight() + CARD_GAP + EDGE)) {
            y = table.getY() - CARD_GAP - card.getHeight();
        }
        x = Math.max(EDGE, Math.min(x, Math.max(EDGE, root.getStage().getWidth() - card.getWidth() - EDGE)));
        card.setPosition(Math.round(x), Math.round(Math.max(EDGE, y)));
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
        private GpuMovePlan.Roll roll;
        private boolean below;

        Plate() {
            label.setAlignment(Align.center);
            table.setBackground(ui.skin.getDrawable("tip"));
            table.pad(1, 4, 1, 4);
            badge.add(number);
            badgeCell = table.add((Table) null);
            table.add(label);
            root.addActor(table);
        }

        void show(Tag tag, GpuHud.Inputs inputs) {
            roll = tag.roll() == null || tag.roll().checks().isEmpty() ? null : tag.roll();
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
                float dx = Math.abs(tag.away().x);
                float dy = Math.abs(tag.away().y);
                float gap = tag.guide() == null ? CLEAR : CLEAR + tag.guide().clearance() * (dx + dy);
                centre.mulAdd(tag.away(), halfWidth * dx + halfHeight * dy + gap);
            } else if (tag.beside()) {
                centre.x += halfWidth;
            }
            float x = Math.round(centre.x - halfWidth);
            float y = Math.round(centre.y - halfHeight);
            if (tag.guide() != null) {
                var box = new Rectangle(x, y, table.getWidth(), table.getHeight());
                var screen = new Rectangle(EDGE, EDGE, root.getWidth() - 2 * EDGE, root.getHeight() - 2 * EDGE);
                if (!screen.contains(box.x, box.y) || !screen.contains(box.x + box.width, box.y + box.height)
                      || tag.guide().overlaps(box) || occupied.stream().anyMatch(box::overlaps)
                      || inputs.panelBounds().stream().anyMatch(box::overlaps)) {
                    var target = new Rectangle(centre.x, y - GpuCardPlacement.ABOVE, 0, 0);
                    var card = new GpuCardPlacement.Card(0, box.width, box.height, target);
                    var guide = tag.guide();
                    // Leave room to snap the label to whole pixels, including on a diagonal.
                    var padded = new GpuCardPlacement.Line(guide.x1(), guide.y1(), guide.x2(), guide.y2(),
                          guide.clearance() + 1);
                    var obstacles = new ArrayList<>(inputs.panelBounds());
                    obstacles.addAll(occupied);
                    box = GpuCardPlacement.place(List.of(card), screen, obstacles, List.of(), padded).get(0);
                }
                occupied.add(box);
                x = Math.round(box.x);
                y = Math.round(box.y);
            } else if (roll != null && movement != null) {
                Float base = bases.get(roll.coords());
                below = base != null;
                if (below) {
                    x = Math.round(tag.at().x - halfWidth);
                    y = Math.round(base - CLEAR - table.getHeight());
                }
                Rectangle box = new Rectangle(x, y, table.getWidth(), table.getHeight());
                if (!below && occupied.stream().anyMatch(box::overlaps)) {
                    // Try the other side of the movement line before shifting along it.
                    box.x = Math.round(2 * tag.at().x - centre.x - halfWidth);
                    box.y = Math.round(2 * tag.at().y - centre.y - halfHeight);
                }
                clearLabels(box);
                occupied.add(box);
                x = box.x;
                y = box.y;
            }
            table.setPosition(x, y);
            table.setVisible(true);
        }

        private void clearLabels(Rectangle box) {
            // A neighbouring unit directly below the ghost may leave space beside its nameplate.
            if (below && occupied.stream().anyMatch(box::overlaps)) {
                float left = box.x;
                float right = box.x;
                for (Rectangle obstacle : occupied) {
                    if (box.overlaps(obstacle)) {
                        left = Math.min(left, obstacle.x - box.width - CLEAR);
                        right = Math.max(right, obstacle.x + obstacle.width + CLEAR);
                    }
                }
                float original = box.x;
                boolean preferLeft = original - left < right - original;
                box.x = Math.round(preferLeft ? left : right);
                if (fits(box)) { return; }
                box.x = Math.round(preferLeft ? right : left);
                if (fits(box)) { return; }
                box.x = original;
            }
            float previous;
            do {
                previous = box.y;
                for (Rectangle obstacle : occupied) {
                    if (box.overlaps(obstacle)) {
                        box.y = Math.round(obstacle.y - box.height - CLEAR);
                        below = true;
                    }
                }
            } while (box.y < previous && box.y >= EDGE);
        }

        private boolean fits(Rectangle box) {
            return box.x >= EDGE && box.x + box.width <= root.getStage().getWidth() - EDGE
                  && occupied.stream().noneMatch(box::overlaps);
        }
    }
}
