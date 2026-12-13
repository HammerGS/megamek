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
package megamek.common.board;

import java.util.Collection;

import megamek.common.game.Game;
import megamek.common.units.Entity;

/**
 * Whether a unit has anywhere to deploy: a hex of its deployment zone where it may stand. Under walk-on deployment the
 * zone is the unit's entry edge, so a unit without such a hex (a submarine whose edge has no water) can never enter.
 */
public final class DeploymentReach {

    private DeploymentReach() {}

    /**
     * Whether {@code entity} may deploy, or walk on, at {@code coords} of {@code board}: the hex lies in its zone, the
     * board admits it and some height there lets it stand (water too deep for a tank, a building a hover cannot
     * enter). Space maps keep any height. Other units in the hex are not considered.
     */
    public static boolean canDeployAt(Game game, Board board, Entity entity, Coords coords) {
        if (!board.contains(coords) || entity.isBoardProhibited(board) || !board.isLegalDeployment(coords, entity)) {
            return false;
        } else if (board.isSpace()) {
            return true;
        }
        var allowed = new AllowedDeploymentHelper(entity, coords, board, board.getHex(coords), game);
        if (!allowed.findAllowedElevations().isEmpty()) {
            return true;
        }
        var facings = allowed.findAllowedFacings(0);
        return facings != null && facings.hasValidFacings();
    }

    /**
     * Whether {@code entity} may deploy, or walk on, at some hex of some board of {@code game} ({@link #canDeployAt}).
     * A game without a board with hexes yet (a lobby before the map is made) gives {@code true}: nothing is known.
     */
    public static boolean hasLegalHex(Game game, Entity entity) {
        return hasLegalHex(game, game.getBoards().values(), entity);
    }

    /**
     * As {@link #hasLegalHex(Game, Entity)} on {@code boards}, such as the board a lobby's map settings make. A board
     * that is not yet {@code game}'s own stands in for the game's board of its ID while it is checked, since the unit
     * reads hexes from its game; the game's board is put back afterward.
     */
    public static boolean hasLegalHex(Game game, Collection<Board> boards, Entity entity) {
        boolean anyBoard = false;
        for (Board board : boards) {
            if (board == null || board.getWidth() <= 0 || board.getHeight() <= 0
                  || !game.hasBoard(board.getBoardId())) {
                continue;
            }
            anyBoard = true;
            if (entity.isBoardProhibited(board)) {
                continue;
            }
            Board own = game.getBoard(board.getBoardId());
            if (own != board) {
                game.setBoard(board.getBoardId(), board);
            }
            try {
                if (hasLegalHexOn(game, board, entity)) {
                    return true;
                }
            } finally {
                if (own != board) {
                    game.setBoard(board.getBoardId(), own);
                }
            }
        }
        return !anyBoard;
    }

    private static boolean hasLegalHexOn(Game game, Board board, Entity entity) {
        for (int y = 0; y < board.getHeight(); y++) {
            for (int x = 0; x < board.getWidth(); x++) {
                if (canDeployAt(game, board, entity, new Coords(x, y))) {
                    return true;
                }
            }
        }
        return false;
    }
}
