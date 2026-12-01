/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview;

import megamek.common.board.Coords;

/**
 * A running pick of board hexes by clicking them: a bot order's target hexes, or the Move Order editor's waypoints. One
 * runs per board at a time ({@link BoardClientState#startHexPick}). The native battle window's HUD shows its
 * instructions and status, hands it the board's left clicks ({@link #click}) and ends it with its Done and Cancel
 * keys; the display under the board goes on, so the player's turn carries on around the pick.
 */
public interface BoardHexPick {
    /** @return what the clicked hexes are for */
    String instructions();

    /** @return the hexes picked so far, shown once {@link #hasHexes} */
    String status();

    /** Takes a left click on {@code coords}, as the board's click does while the pick runs. */
    void click(Coords coords);

    /** @return whether a hex is picked */
    boolean hasHexes();

    /** Ends the pick as its Done does. */
    void done();

    /** Ends the pick as its Cancel does. */
    void cancel();
}
