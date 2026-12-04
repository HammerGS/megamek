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
import java.util.Collection;
import java.util.List;

import jakarta.annotation.Nullable;
import megamek.common.Player;

/**
 * A request for victory (the /victory command) as the server tells its clients: the player who asked, or the team when
 * it is not {@link Player#TEAM_NONE}, the round at whose end the battle ends, the opponents who must concede and those
 * who have. A request that lapsed is gone: its round ended without every opponent conceding.
 */
public record VictoryRequest(int playerId, int team, int round, List<Integer> opponents, List<Integer> conceded,
      boolean lapsed) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public VictoryRequest {
        opponents = List.copyOf(opponents);
        conceded = List.copyOf(conceded);
    }

    /** The game's pending request, null without one. */
    public static @Nullable VictoryRequest of(Game game) {
        if (!game.isForceVictory()) {
            return null;
        }
        List<Player> opponents = opponents(game.getPlayersList(), game.getVictoryPlayerId(), game.getVictoryTeam());
        return new VictoryRequest(game.getVictoryPlayerId(), game.getVictoryTeam(), game.getRoundCount(),
              opponents.stream().map(Player::getId).toList(),
              opponents.stream().filter(Player::admitsDefeat).map(Player::getId).toList(), false);
    }

    /** The players who must concede to {@code victor}'s request: everyone outside the victor's team, observers apart. */
    public static List<Player> opponentsOf(Collection<Player> players, Player victor) {
        return victor.getTeam() == Player.TEAM_NONE
              ? opponents(players, victor.getId(), Player.TEAM_NONE)
              : opponents(players, Player.PLAYER_NONE, victor.getTeam());
    }

    private static List<Player> opponents(Collection<Player> players, int playerId, int team) {
        return players.stream()
              .filter(player -> !player.isObserver())
              .filter(player -> playerId == Player.PLAYER_NONE || player.getId() != playerId)
              .filter(player -> team == Player.TEAM_NONE || player.getTeam() != team)
              .toList();
    }

    /** Whether {@code player} asked for this victory, or is on the team that did. */
    public boolean isBy(Player player) {
        return team == Player.TEAM_NONE ? player.getId() == playerId : player.getTeam() == team;
    }

    /** The opponents who haven't conceded. */
    public List<Integer> holdouts() {
        return opponents.stream().filter(id -> !conceded.contains(id)).toList();
    }

    /** This request, lapsed at the end of its round. */
    public VictoryRequest lapse() {
        return new VictoryRequest(playerId, team, round, opponents, conceded, true);
    }
}
