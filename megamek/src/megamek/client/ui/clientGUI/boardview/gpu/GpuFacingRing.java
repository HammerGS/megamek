/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.text;

import java.util.List;

import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.ClickListener;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.Touchable;
import megamek.common.board.Coords;
import megamek.common.units.ProneCause;
import org.megamek.render.math.Color;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/** Ground-plane chevrons with a continuous ring of hit targets, leaving units and hex centers exposed. */
final class GpuFacingRing extends Group {
    record Preview(int actor, Coords at, int facing, boolean standing, boolean aiming) {
        /** The destination ghost borrows this pose. At home, draw the result once instead of laying it over the Mek. */
        BoardScene.Unit pose(BoardScene.Unit unit) {
            var p = unit.location();
            boolean home = at.equals(p.coords());
            if (actor != unit.id() || !standing && (!home || facing == p.facing())) {
                return unit;
            }
            return unit.at(new BoardScene.Waypoint(p.coords(), p.elevation(), home ? facing : p.facing(),
                  standing ? ProneCause.NONE : p.proneCause(), p.aeroState(), p.footprint(), p.form(),
                  standing ? null : p.fallSide(), standing ? Boolean.FALSE : p.hullDown()));
        }

        /** Falls pivot at the feet in playback. Turn the resting preview about its middle instead. */
        void centerFallen(BoardScene.Unit unit, UnitPose pose, Vector3 position) {
            if (unit.id() != actor || !at.equals(unit.location().coords())
                  || MeepleAnimator.posture(unit, UnitMotion.Sample.STILL).fallen() == 0) {
                return;
            }
            var bounds = pose.world();
            pose.transform.trn(position.x - bounds.getCenterX(), position.y - bounds.getCenterY(), 0);
        }
    }

    private final GpuBoardSource source;
    private final BoardCamera camera;
    private final Texture white;
    private final Arrow[] arrows = new Arrow[6];
    private final Table caption = new Table();
    private final Label label;
    private final Vector3 pivot = new Vector3();
    private final Vector3 point = new Vector3();
    private final Vector3 projected = new Vector3();
    private float scaleX, scaleY;
    private BoardSource.Frame frame;
    private Coords at;
    private int facing, hover, shown;
    private boolean prominent, locked, standing, shiftPicked;

    GpuFacingRing(UiKit ui, Group parent, GpuBoardSource source, BoardCamera camera) {
        this.source = source;
        this.camera = camera;
        white = ui.skin.get("white", Texture.class);
        setTransform(false);
        setTouchable(Touchable.childrenOnly);
        setVisible(false);
        parent.addActor(this);
        for (int i = 0; i < arrows.length; i++) {
            arrows[i] = new Arrow(i);
            addActor(arrows[i]);
        }
        caption.setTouchable(Touchable.disabled);
        caption.setBackground(ui.skin.getDrawable("deploy-tag"));
        label = ui.label("", "hud-button", 13, UiTheme.TEXT);
        caption.add(label);
        addActor(caption);
    }

    static boolean covers(BoardSource.Frame frame) {
        var status = frame.status();
        var actor = GpuHudState.unit(status, status.actorId());
        var move = frame.panels().move();
        if (actor == null) { return false; }
        if (status.phase().isDeployment()) { return actor.groundFacing(); }
        if (!status.phase().isMovement()) { return false; }
        return move.traits().flight() != null ? !move.facingCosts().isEmpty()
              : actor.groundFacing() && (move.planner() || move.setsUpEntry());
    }

    void beginFrame(BoardSource.Frame next) {
        setVisible(false);
        var status = next.status();
        if (!GpuBoardClicks.sameTurn(frame, next)) {
            at = null;
        } else if (status.phase().isDeployment()) {
            var actor = GpuHudState.unit(status, status.actorId());
            if (actor == null || actor.position() == null) { at = null; }
        } else if (next.panels().move().route().isEmpty() && !frame.panels().move().route().isEmpty()) {
            at = null;
        }
        frame = next;
    }

    /** Returns the upper edge to keep the confirmation chip clear even at low zoom or in tactical view. */
    float show(GpuHud.Inputs inputs, GpuHudState state, Coords hex, float level, int current) {
        var scene = frame.scene();
        var move = frame.panels().move();
        boolean deploying = frame.status().phase().isDeployment();
        Actor parent = getParent().getParent();
        if (parent == null || parent.getWidth() <= 0 || camera == null || scene.tile(hex) == null
              || GpuHud.picking(inputs) || frame.panels().los().pending() != 0
              || !deploying && move.facingCosts().isEmpty()) {
            return 0;
        }
        boolean stand = !deploying && move.traits().stand() != null && move.traits().stand().planned();
        boolean shift = getStage().host().shift();
        if (!shift) { shiftPicked = false; }
        boolean newPosition = !hex.equals(at) || stand != standing;
        if (newPosition) {
            locked = false;
            shiftPicked = false;
        } else if (current != facing) {
            // A keyboard turn or Shift+click is just as deliberate as picking an arrow.
            locked = true;
        }
        at = hex;
        facing = current;
        hover = -1;
        standing = stand;
        prominent = deploying || !move.route().isEmpty() || move.setsUpEntry();
        float z = inputs.view().tactical() || level == scene.tile(hex).elevation()
              ? BoardGeometry.surfaceZ(scene.tile(hex)) : level * BoardGeometry.level();
        scaleX = parent.getWidth() / camera.camera.viewportWidth;
        scaleY = parent.getHeight() / camera.camera.viewportHeight;
        pivot.set(BoardGeometry.centerX(hex), BoardGeometry.centerY(hex), z);
        if (!BoardCamera.project(camera.camera, pivot, projected)) { return 0; }
        var center = new Vector2(projected.x * scaleX, projected.y * scaleY);
        if (center.x < 0 || center.x > parent.getWidth()
              || center.y < 0 || center.y > parent.getHeight()) {
            return 0;
        }
        float top = center.y;
        float bottom = center.y;
        float left = center.x;
        float right = center.x;
        for (Arrow arrow : arrows) {
            if (!arrow.place()) { return 0; }
            arrow.cost = deploying ? 0 : move.facingCosts().get(arrow.side);
            top = Math.max(top, arrow.getTop());
            bottom = Math.min(bottom, arrow.getY());
            left = Math.min(left, arrow.getX());
            right = Math.max(right, arrow.getRight());
            if (arrow.click.isOver()) {
                hover = arrow.side;
            }
        }
        setVisible(true);
        // A Shift+click can select the existing facing, with no change for the planner to publish.
        if (!newPosition && state.shiftFacing != null && !at.equals(state.shiftFacing)
              && arrows[at.direction(state.shiftFacing)].cost >= 0) {
            locked = true;
            shiftPicked = shift;
        }
        var target = inputs.view().hovered();
        boolean aiming = shift && !getStage().host().alt() && inputs.dialog() == null;
        if (aiming && hover < 0 && target != null && !at.equals(target) && !shiftPicked) {
            // Match faceToward even when the picked unit or terrain is above the landing hex.
            hover = at.direction(target);
        }
        boolean fixed = locked && (!aiming || shiftPicked);
        shown = !fixed && hover >= 0 && arrows[hover].cost >= 0 ? hover : facing;
        state.facingPreview = new Preview(frame.status().actorId(), at, shown, standing, aiming);
        int cost = deploying ? 0 : move.cost();
        boolean flight = !deploying && move.traits().flight() != null;
        boolean free = deploying || move.facingCosts().stream().allMatch(mp -> mp == cost || (flight && mp < 0));
        caption.setVisible(locked || hover >= 0 || free && prominent);
        if (caption.isVisible()) {
            int side = hover < 0 || fixed && free && !flight ? facing : hover;
            String direction = GpuHudKit.facing(side);
            int total = arrows[side].cost;
            String heading = side == facing
                  ? text(locked ? "GpuBoard.hud.facing.locked" : "GpuBoard.hud.facing.current", direction)
                  : text(fixed ? "GpuBoard.hud.facing.choose" : "GpuBoard.hud.facing.preview", direction);
            label.setText(UiTheme.upper(total < 0 ? text("GpuBoard.hud.facing.blocked", direction)
                  : free ? text("GpuBoard.hud.facing.free", heading)
                  : text(flight ? "GpuBoard.hud.facing.thrust" : "GpuBoard.hud.facing.total", heading, total)));
            label.setColor(total < 0 ? UiTheme.AMBER : UiTheme.MINT);
            caption.pack();
            float width = caption.getWidth(), height = caption.getHeight();
            float x = Math.clamp(center.x - width / 2, 0, Math.max(0, parent.getWidth() - width));
            var box = new Rectangle(x, bottom - height - 3, width, height);
            if (box.y < 0 || inputs.panelBounds().stream().anyMatch(box::overlaps)) {
                // A close tactical view can put the lower edge of the ring against the command dock.
                for (float beside : new float[] { right + 6, left - width - 6 }) {
                    var sideBox = new Rectangle(beside, center.y - height / 2, width, height);
                    if (beside >= 0 && beside + width <= parent.getWidth() && sideBox.y >= 0
                          && sideBox.y + height <= parent.getHeight()
                          && inputs.panelBounds().stream().noneMatch(sideBox::overlaps)) {
                        box = sideBox;
                        break;
                    }
                }
            }
            caption.setPosition(box.x, Math.max(0, box.y));
        }
        return top;
    }

    void addBounds(List<Rectangle> occupied) {
        if (!isVisible()) { return; }
        for (Actor child : getChildren()) {
            if (child.isVisible()) {
                occupied.add(new Rectangle(child.getX(), child.getY(), child.getWidth(), child.getHeight()));
            }
        }
    }

    private final class Arrow extends Actor {
        final int side;
        final Vector3 along = new Vector3();
        final Vector3 outward = new Vector3();
        final float[] target = new float[12];
        final float[] vertices = new float[Batch.QUAD];
        final ClickListener click;
        int cost;

        Arrow(int side) {
            this.side = side;
            setName(GpuFacingRing.this.getParent().getName() + "-facing-" + side);
            click = new ClickListener() {
                private BoardSource.Frame pressed;
                private Coords origin;

                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
                    if (!super.touchDown(event, x, y, pointer, button)) { return false; }
                    pressed = cost < 0 ? null : frame;
                    origin = at;
                    return true;
                }

                @Override
                public void clicked(InputEvent event, float x, float y) {
                    if (!GpuFacingRing.this.isVisible() || cost < 0 || !origin.equals(at)
                          || !GpuBoardClicks.sameTurn(pressed, frame) || hit(x, y, true) == null) {
                        return;
                    }
                    shiftPicked = getStage().host().shift();
                    if (side == facing) {
                        locked = shiftPicked || !locked;
                        return;
                    }
                    locked = true;
                    int actor = frame.status().actorId();
                    int board = frame.scene().boardId();
                    if (frame.status().phase().isDeployment()) {
                        source.facePlaced(actor, at, board, side);
                    } else if (frame.panels().move().traits().flight() != null) {
                        source.moves().faceFlightAt(actor, at, board, side);
                    } else {
                        source.moves().faceAt(actor, at, board, side);
                    }
                }
            };
            addListener(click);
        }

        /** Use the actual hex edge as one axis and the radius to its midpoint as the other. */
        boolean place() {
            int edge = 1 - side;
            BoardGeometry.corner(outward, at, 0, edge);
            BoardGeometry.corner(along, at, 0, edge + 1).sub(outward);
            outward.mulAdd(along, .5f).sub(pivot.x, pivot.y, 0);
            // Neighbours share a radial edge at each corner. Cut the outer corners back so the
            // ring catches a sweep between arrows without reaching too far into the next hex.
            if (!corner(edge, .88f, 0) || !corner(edge + 1, .88f, 2)
                  || !corner(edge + 1, 1.4f, 4) || !project(.4f, 1.62f, target, 6)
                  || !project(-.4f, 1.62f, target, 8) || !corner(edge, 1.4f, 10)) {
                return false;
            }
            float left = Float.POSITIVE_INFINITY, bottom = Float.POSITIVE_INFINITY;
            float right = Float.NEGATIVE_INFINITY, top = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < target.length; i += 2) {
                left = Math.min(left, target[i]);
                right = Math.max(right, target[i]);
                bottom = Math.min(bottom, target[i + 1]);
                top = Math.max(top, target[i + 1]);
            }
            setBounds(left, bottom, right - left, top - bottom);
            return true;
        }

        private boolean corner(int index, float radius, int offset) {
            BoardGeometry.corner(point, at, 0, index).sub(pivot.x, pivot.y, 0).scl(radius).add(pivot);
            return project(target, offset);
        }

        private boolean project(float across, float radius, float[] points, int offset) {
            point.set(pivot).mulAdd(along, across).mulAdd(outward, radius);
            return project(points, offset);
        }

        private boolean project(float[] points, int offset) {
            if (!BoardCamera.project(camera.camera, point, projected)) { return false; }
            points[offset] = projected.x * scaleX;
            points[offset + 1] = projected.y * scaleY;
            return true;
        }

        @Override
        public Actor hit(float x, float y, boolean touchable) {
            return Intersector.isPointInPolygon(target, 0, target.length, getX() + x, getY() + y) ? this : null;
        }

        @Override
        public void draw(Batch batch, float parentAlpha) {
            boolean over = hover == side;
            boolean front = side == shown;
            float opacity = parentAlpha * (cost < 0 && !over ? .38f : front || over || prominent ? 1 : .84f);
            Color ink = front ? UiTheme.MINT : over ? UiTheme.AMBER : UiTheme.TEXT;
            for (int pass = 0; pass < 2; pass++) {
                Color color = pass == 0 ? UiTheme.FILL_INK : ink;
                float packed = Color.toFloatBits(color.r, color.g, color.b, opacity);
                float border = pass == 0 ? .04f : 0;
                chevron(batch, front ? 1.48f : 1.39f, border, packed);
                if (front) { chevron(batch, 1.29f, border, packed); }
            }
        }

        private void chevron(Batch batch, float radius, float border, float packed) {
            float halfWidth = (side == shown ? .36f : .31f) + border;
            float thickness = (side == shown ? .06f : .05f) + border;
            for (int sign = -1; sign <= 1; sign += 2) {
                float wing = sign * halfWidth;
                project(0, radius + thickness, vertices, 0);
                project(wing, radius - .17f + thickness, vertices, 5);
                project(wing, radius - .17f - thickness, vertices, 10);
                project(0, radius - thickness, vertices, 15);
                for (int i = 0; i < Batch.QUAD; i += 5) {
                    vertices[i + 2] = packed;
                    vertices[i + 3] = vertices[i + 4] = .5f;
                }
                batch.draw(white, vertices, 0, vertices.length);
            }
        }
    }
}
