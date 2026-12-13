/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.Input;
import com.badlogic.gdx.utils.TimeUtils;
import megamek.common.board.Coords;
import megamek.common.units.Entity;

/** A left drag turns a placed unit or route end, or holds and aims the preview before placing it. */
final class GpuBoardFacing {
    private static final long PLACEMENT_WAIT = 1500;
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

    boolean begin(Coords at, Coords ghost, int modifiers) {
        if (at == null || frame == null || hud.isModal() || hud.picking()
              || GpuBoardSource.isMeasurement(GpuBoardClicks.clickModifiers(frame, modifiers))) {
            return false;
        }
        if (!hud.facesFrom(at)) {
            if (!at.equals(ghost) || !hud.deployTurns()) { return false; }
            placing = true;
        }
        from = at;
        return true;
    }

    void drag(Coords at) {
        if (hud.isModal() || at == null || at.equals(from) || at.equals(aim)) { return; }
        if (placing) {
            hud.pinPlacement(from, from.direction(at));
        } else if (hud.facesFrom(from, aim != null)) {
            hud.faceToward(from, at);
        } else {
            return;
        }
        aim = at;
    }

    /** A drag places on the original hex. Only the client's later confirmation of that hex permits a turn. */
    void place(int modifiers, int x, int y) {
        // A menu can open in the same input batch as the release.
        if (hud.isModal()) { return; }
        hud.clicks.cancelClick();
        hud.boardClick(from, Entity.NONE, Input.Buttons.LEFT, modifiers, x, y, Float.NaN);
        if (aim != null) { released = TimeUtils.millis(); }
    }

    void update(BoardSource.Frame next) {
        if (from != null && !GpuBoardClicks.sameTurn(frame, next)) { cancel(); }
        frame = next;
        if (released == 0) { return; }
        if (hud.isModal()) {
            // For example, the player may still be choosing a level in a building.
            released = TimeUtils.millis();
        } else if (hud.facesFrom(from)) {
            hud.faceToward(aim);
            hud.unpinPlacement();
            clear();
        } else if (TimeUtils.timeSinceMillis(released) > PLACEMENT_WAIT) {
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
