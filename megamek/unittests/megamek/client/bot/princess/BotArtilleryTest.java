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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.client.bot.princess.ArtilleryCommandAndControl.SpecialAmmo;
import megamek.common.OffBoardDirection;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.equipment.AmmoMounted;
import megamek.common.equipment.EquipmentType;
import megamek.common.equipment.Mounted;
import megamek.common.equipment.WeaponMounted;
import megamek.common.game.Game;
import megamek.common.units.Crew;
import megamek.common.units.CrewType;
import megamek.common.units.Tank;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the bot order panels and Princess read from a bot's artillery. */
class BotArtilleryTest {

    private Game game;

    @BeforeAll
    static void initializeEquipment() {
        EquipmentType.initializeTypes();
    }

    @BeforeEach
    void setUp() {
        game = new Game();
        game.addPlayer(0, new Player(0, "Gunners"));
    }

    @Test
    void aGunIsReadyOnlyWhileItIsIntactAndHasShotsLeft() throws Exception {
        Tank battery = tank();
        AmmoMounted ammo = gun(battery);
        assertEquals(1, BotArtillery.readyGuns(battery));

        ammo.setShotsLeft(0);
        assertEquals(0, BotArtillery.readyGuns(battery), "a gun without ammo cannot fire");

        ammo.setShotsLeft(5);
        battery.getWeaponList().getFirst().setDestroyed(true);
        assertEquals(0, BotArtillery.readyGuns(battery), "a destroyed gun cannot fire");
        assertTrue(BotArtillery.gunNames(List.of(battery)).isEmpty());
    }

    @Test
    void aVolleyReachesAsManyHexesAsTheBestArmedUnitHasReadyGuns() throws Exception {
        Tank single = tank();
        gun(single);
        Tank pair = tank();
        gun(pair);
        gun(pair);

        assertEquals(2, BotArtillery.maxVolleyHexes(List.of(single, pair)));
        assertEquals(3, BotArtillery.gunNames(List.of(single, pair)).size());
    }

    @Test
    void loadedAmmoCountsTheShotsLeftOfEveryReadyGun() throws Exception {
        Tank first = tank();
        AmmoMounted firstAmmo = gun(first);
        Tank second = tank();
        AmmoMounted secondAmmo = gun(second);

        assertEquals(Map.of(SpecialAmmo.STANDARD, firstAmmo.getUsableShotsLeft() + secondAmmo.getUsableShotsLeft()),
              BotArtillery.loadedAmmo(List.of(first, second), false));
    }

    @Test
    void counterBatteryFireLeavesOutUtilityRoundsAndHoming() {
        assertEquals(Set.of(SpecialAmmo.STANDARD, SpecialAmmo.CLUSTER),
              BotArtillery.counterBatteryAmmo(List.of(SpecialAmmo.STANDARD, SpecialAmmo.SMOKE, SpecialAmmo.FLARE,
                    SpecialAmmo.HOMING, SpecialAmmo.CLUSTER)));
    }

    @Test
    void onlyGunsOnTheBoardCanScoot() throws Exception {
        Tank battery = tank();
        gun(battery);
        battery.setOffBoard(10, OffBoardDirection.NORTH);

        assertTrue(BotArtillery.hasArtillery(List.of(battery)));
        assertFalse(BotArtillery.canScoot(List.of(battery)));

        Tank onBoard = tank();
        gun(onBoard);
        assertTrue(BotArtillery.canScoot(List.of(battery, onBoard)));
    }

    private Tank tank() {
        Tank tank = new Tank();
        tank.setGame(game);
        tank.setId(game.getNextEntityId());
        tank.setChassis("Test Tank");
        tank.setOwner(game.getPlayer(0));
        tank.setCrew(new Crew(CrewType.CREW));
        tank.setPosition(new Coords(5, 5));
        tank.setDeployed(true);
        game.addEntity(tank);
        return tank;
    }

    private static AmmoMounted gun(Tank battery) throws Exception {
        WeaponMounted weapon = (WeaponMounted) Mounted.createMounted(battery, EquipmentType.get("ISLongTom"));
        battery.addEquipment(weapon, Tank.LOC_FRONT, false);
        AmmoMounted ammo = (AmmoMounted) Mounted.createMounted(battery, EquipmentType.get("ISLongTom Ammo"));
        battery.addEquipment(ammo, Tank.LOC_BODY, false);
        weapon.setLinked(ammo);
        return ammo;
    }
}
