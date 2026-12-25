/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.function.Function;
import java.util.function.Supplier;

import megamek.client.ui.widgets.Buttons;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Plane;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/** Drag facing for flights and specialized pivots. Ground units use the board's facing ring. */
final class GpuBoardFacing {
    private static final long PLACEMENT_WAIT = 1500;
    /** A turning drag reads no facing this close to the model's middle, in hex widths. */
    private static final float AIM_DEAD_ZONE = .3f;
    private final GpuHud hud;
    private BoardSource.Frame frame;
    private Coords from, aim;
    private boolean placing;
    private long released;

    GpuBoardFacing(GpuHud hud) {
        this.hud = hud;
    }

    boolean active() { return from != null && released == 0; }
    boolean placing() { return placing && active(); }

    /**
     * {@code at} is the pressed hex and {@code preview} the one an unplaced unit is shown on. {@code ghost} is the hex of
     * the route's ghost when the press is on it: that turns it, though a flight's ghost hangs above another hex.
     */
    boolean begin(Coords at, Coords ghost, Coords preview, int modifiers) {
        if (frame == null || hud.isModal() || hud.picking()
              || GpuFacingRing.covers(frame) && frame.panels().move().traits().flight() == null
              || GpuBoardSource.isMeasurement(GpuBoardClicks.clickModifiers(frame, modifiers))) {
            return false;
        }
        if (hud.facesFrom(ghost)) {
            at = ghost;
        } else if (!hud.facesFrom(at)) {
            if (at == null || !at.equals(preview) || !hud.deployTurns()) { return false; }
            placing = true;
        }
        from = at;
        return true;
    }

    /**
     * Aims around the model this turns, where {@code model} finds it drawn on its hex. An unplaced preview, or a hex
     * without a model, turns toward the hex {@code under} the pointer.
     */
    void drag(Ray pointer, Function<Coords, Vector3> model, Supplier<Coords> under) {
        if (hud.isModal()) { return; }
        Vector3 pivot = placing ? null : model.apply(from);
        Coords at = pivot == null ? under.get() : aimed(pointer, pivot);
        if (at == null || at.equals(from) || at.equals(aim)) { return; }
        if (placing) {
            hud.pinPlacement(from, from.direction(at));
        } else if (hud.facesFrom(from, aim != null)) {
            hud.faceToward(from, at);
        } else {
            return;
        }
        aim = at;
    }

    /**
     * The neighbouring hex the pointer aims at around {@code pivot}, on the level plane at that model's height: a
     * flight's model hangs high above its hex, where the ground under the pointer lies elsewhere. Null near the model's
     * middle, where no facing reads.
     */
    private Coords aimed(Ray pointer, Vector3 pivot) {
        Vector3 point = new Vector3();
        if (!Intersector.intersectRayPlane(pointer, new Plane(Vector3.Z, -pivot.z), point)) {
            return null;
        }
        float dx = point.x - pivot.x;
        float dy = point.y - pivot.y;
        float dead = BoardGeometry.width() * AIM_DEAD_ZONE;
        if (dx * dx + dy * dy < dead * dead) {
            return null;
        }
        Coords aimed = null;
        float best = Float.NEGATIVE_INFINITY;
        for (int direction = 0; direction < 6; direction++) {
            Coords next = from.translated(direction);
            float nx = BoardGeometry.centerX(next) - BoardGeometry.centerX(from);
            float ny = BoardGeometry.centerY(next) - BoardGeometry.centerY(from);
            float along = (nx * dx + ny * dy) / (float) Math.sqrt(nx * nx + ny * ny);
            if (along > best) {
                best = along;
                aimed = next;
            }
        }
        return aimed;
    }

    /** A drag places on the original hex. Only the client's later confirmation of that hex permits a turn. */
    void place(int modifiers, int x, int y) {
        // A menu can open in the same input batch as the release.
        if (hud.isModal()) { return; }
        hud.clicks.cancelClick();
        hud.boardClick(from, Entity.NONE, Buttons.LEFT, modifiers, x, y, Float.NaN);
        if (aim != null) { released = System.currentTimeMillis(); }
    }

    void update(BoardSource.Frame next) {
        if (from != null && !GpuBoardClicks.sameTurn(frame, next)) { cancel(); }
        frame = next;
        if (released == 0) { return; }
        if (hud.isModal()) {
            // For example, the player may still be choosing a level in a building.
            released = System.currentTimeMillis();
        } else if (hud.facesFrom(from)) {
            hud.faceToward(aim);
            hud.unpinPlacement();
            clear();
        } else if (System.currentTimeMillis() - released > PLACEMENT_WAIT) {
            cancel();
        }
    }

    /** Losing the pointer cancels an active drag, but a released placement can outlive a modal prompt. */
    void interrupt() {
        if (released == 0) { cancel(); }
    }

    void cancel() {
        // Only an accepted placement should hold its facing while the client processes the turn.
        if (placing && aim != null) { hud.pinPlacement(null, -1); }
        clear();
    }

    private void clear() {
        from = aim = null;
        placing = false;
        released = 0;
    }
}
