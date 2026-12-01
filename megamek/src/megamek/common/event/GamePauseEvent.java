/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek.
 *
 * MegaMek is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package megamek.common.event;

import java.io.Serial;

/**
 * Fired when the server pauses or resumes a game of bots only, and when a client that connects learns the game is
 * paused.
 */
public class GamePauseEvent extends GameEvent {

    @Serial
    private static final long serialVersionUID = 1L;

    private final boolean paused;

    public GamePauseEvent(Object source, boolean paused) {
        super(source);
        this.paused = paused;
    }

    /** @return {@code true} if the game is paused now */
    public boolean isPaused() {
        return paused;
    }

    @Override
    public void fireEvent(GameListener gl) {
        gl.gamePauseChange(this);
    }

    @Override
    public String getEventName() {
        return "Game Pause";
    }
}
