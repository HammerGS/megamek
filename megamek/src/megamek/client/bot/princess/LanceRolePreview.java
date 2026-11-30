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
package megamek.client.bot.princess;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.annotation.Nullable;
import megamek.common.OffBoardDirection;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.orders.LanceRole;
import megamek.common.units.Entity;

/**
 * A lance role as the bot plays it, worked out for a player's view to draw: the edge hex a convoy drives to before it
 * leaves, and the places its escorts keep round it.
 */
public final class LanceRolePreview {

    /**
     * An escort's place round its convoy.
     *
     * @param unitId   the escort
     * @param from     where it stands
     * @param position where round the convoy it keeps
     * @param anchor   the convoy hex that place is measured from
     * @param hex      its hex there
     */
    public record Place(int unitId, Coords from, LanceRole.Position position, Coords anchor, Coords hex) {}

    private LanceRolePreview() {
    }

    /**
     * @param from  where the convoy's route ends, or where it stands without one
     * @param edge  the edge it leaves by
     * @param board its board
     *
     * @return the hex of that edge it drives to: the nearest; empty for no edge
     */
    public static Optional<Coords> exitHex(Coords from, @Nullable OffBoardDirection edge, Board board) {
        if ((edge == null) || (edge == OffBoardDirection.NONE)) {
            return Optional.empty();
        }
        return ConvoyTracker.edgeHexes(from, edge, board).stream().findFirst();
    }

    /**
     * The places the bot gives an escort lance's units round their convoy, worked out afresh: the bot keeps each
     * escort where it was last turn while it can, which a player's view does not know, so on a turn it would have
     * swapped two round this can differ.
     *
     * @param role    an escort's role
     * @param escorts the escort lance's units
     * @param units   every unit in the game
     * @param board   the board shown
     *
     * @return each escort's place on that board, in the role's order; none while no unit of the convoy is on it
     */
    public static List<Place> escortPlaces(LanceRole role, List<Entity> escorts, List<Entity> units, Board board) {
        if (!role.isEscort()) {
            return List.of();
        }
        List<Entity> convoy = onBoard(units, role.getConvoyForceId(), board);
        List<Entity> placed = new ArrayList<>();
        for (Entity escort : escorts) {
            if (ConvoyTracker.isOnBoardAndAlive(escort) && (escort.getBoardId() == board.getBoardId())) {
                placed.add(escort);
            }
        }
        if (convoy.isEmpty() || placed.isEmpty()) {
            return List.of();
        }
        ConvoyTracker.Shape shape = ConvoyTracker.standingShape(convoy, board);
        Map<Integer, Coords> standing = new HashMap<>();
        placed.forEach(escort -> standing.put(escort.getId(), escort.getPosition()));
        List<Place> places = new ArrayList<>();
        EscortPlanner.placeEscorts(shape, new ArrayList<>(role.getPositions()),
                    ConvoyEscortFollower.escortDistance(role), placed, Map.of(), board)
              .forEach((unitId, place) -> places.add(new Place(unitId, standing.get(unitId), place.position(),
                    place.anchor(), place.hex())));
        return places;
    }

    private static List<Entity> onBoard(List<Entity> units, int forceId, Board board) {
        List<Entity> found = new ArrayList<>();
        for (Entity unit : units) {
            if ((unit.getForceId() == forceId) && ConvoyTracker.isOnBoardAndAlive(unit)
                  && (unit.getBoardId() == board.getBoardId())) {
                found.add(unit);
            }
        }
        return found;
    }
}
