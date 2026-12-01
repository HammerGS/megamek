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
package megamek.common.game;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.annotation.Nullable;
import megamek.client.bot.princess.ArtilleryCommandAndControl.ArtilleryOrder;
import megamek.client.bot.princess.ArtilleryCommandAndControl.SpecialAmmo;
import megamek.common.board.Coords;

/**
 * The orders a Princess bot is following that are not part of its behavior settings, sent through
 * {@link megamek.common.net.enums.PacketCommand#PRINCESS_STATUS} after every change so that allied players can see
 * them. The settings themselves travel through {@link megamek.common.net.enums.PacketCommand#PRINCESS_SETTINGS}.
 *
 * <p>Sent over the network only; it is never part of a savegame. The collections are copied into {@link HashSet}s,
 * {@link HashMap}s and {@link ArrayList}s because the network filter
 * ({@link megamek.common.net.marshalling.SanityInputFilter}) rejects the JDK's immutable collections.</p>
 *
 * @param holdingPosition {@code true} while the bot's units hold their position
 * @param tagTargets      the enemy units the bot has been asked to TAG
 * @param strategicHexes  the hexes the bot moves to and attacks
 * @param waypoints       each unit's waypoints, by unit id, in the order the unit goes to them; units without
 *                        waypoints are left out
 * @param artillery       the orders of the bot's artillery
 */
public record BotStatus(boolean holdingPosition, Set<Integer> tagTargets, Set<Coords> strategicHexes,
      Map<Integer, List<Coords>> waypoints, Artillery artillery) implements Serializable {

    @Serial
    private static final long serialVersionUID = 3L;

    /**
     * The orders of a bot's artillery.
     *
     * @param order     the standing order
     * @param ammo      the ammo a fire mission or counter-battery fire uses
     * @param targets   a fire mission's hexes, in the order they were given; empty for the other orders
     * @param scoot     {@code true} while its guns on the board pull back when an enemy gets close
     * @param scootHex  the hex they pull back to, or null to pull back on their own
     */
    public record Artillery(ArtilleryOrder order, SpecialAmmo ammo, List<Coords> targets, boolean scoot,
          @Nullable Coords scootHex) implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        /** The orders of artillery left to itself: fire at will, no shoot-and-scoot. */
        public static final Artillery NONE = new Artillery(ArtilleryOrder.AUTO, SpecialAmmo.STANDARD, List.of(), false,
              null);

        public Artillery {
            targets = new ArrayList<>(targets);
        }

        /** @return these orders with {@code order} on {@code targets}, firing {@code ammo} */
        public Artillery withOrder(ArtilleryOrder order, SpecialAmmo ammo, List<Coords> targets) {
            return new Artillery(order, ammo, order.isAimed() ? targets : List.of(), scoot, scootHex);
        }

        /** @return these orders with shoot-and-scoot on or off */
        public Artillery withScoot(boolean scoot) {
            return new Artillery(order, ammo, targets, scoot, scootHex);
        }

        /** @return these orders pulling back to {@code scootHex}, or on their own for null */
        public Artillery withScootHex(@Nullable Coords scootHex) {
            return new Artillery(order, ammo, targets, scoot, scootHex);
        }
    }

    /** The status of a bot that has not reported: no standing orders. */
    public static final BotStatus NONE = new BotStatus(false, Set.of(), Set.of());

    public BotStatus {
        tagTargets = new HashSet<>(tagTargets);
        strategicHexes = new HashSet<>(strategicHexes);
        Map<Integer, List<Coords>> copy = new HashMap<>();
        waypoints.forEach((unitId, hexes) -> {
            if (!hexes.isEmpty()) {
                copy.put(unitId, new ArrayList<>(hexes));
            }
        });
        waypoints = copy;
        if (artillery == null) {
            artillery = Artillery.NONE;
        }
    }

    /** A status with no artillery orders. */
    public BotStatus(boolean holdingPosition, Set<Integer> tagTargets, Set<Coords> strategicHexes,
          Map<Integer, List<Coords>> waypoints) {
        this(holdingPosition, tagTargets, strategicHexes, waypoints, Artillery.NONE);
    }

    /** A status with no waypoints and no artillery orders. */
    public BotStatus(boolean holdingPosition, Set<Integer> tagTargets, Set<Coords> strategicHexes) {
        this(holdingPosition, tagTargets, strategicHexes, Map.of());
    }

    /** @return this status with {@code holdingPosition} as its hold */
    public BotStatus withHold(boolean holdingPosition) {
        return new BotStatus(holdingPosition, tagTargets, strategicHexes, waypoints, artillery);
    }

    /** @return this status with {@code artillery} as its artillery orders */
    public BotStatus withArtillery(Artillery artillery) {
        return new BotStatus(holdingPosition, tagTargets, strategicHexes, waypoints, artillery);
    }

    /**
     * @param unitId a unit of the bot
     *
     * @return the unit's waypoints in order, empty when it has none
     */
    public List<Coords> waypointsOf(int unitId) {
        return waypoints.getOrDefault(unitId, List.of());
    }
}
