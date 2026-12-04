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
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import megamek.client.bot.princess.ArtilleryCommandAndControl.SpecialAmmo;
import megamek.common.Player;
import megamek.common.equipment.AmmoMounted;
import megamek.common.equipment.WeaponMounted;
import megamek.common.equipment.WeaponType;
import megamek.common.units.Entity;

/**
 * What a bot's artillery can do, read from its units: the guns ready to fire, the ammo they carry, how many hexes a
 * volley reaches and whether shoot-and-scoot can move any of them. Princess and the bot order panels share it.
 */
public final class BotArtillery {
    private BotArtillery() { }

    /** @return the unit's artillery weapons that are not destroyed and have ammo with shots left */
    public static int readyGuns(Entity unit) {
        int ready = 0;
        for (WeaponMounted weapon : unit.getWeaponList()) {
            if (weapon.getType().hasFlag(WeaponType.F_ARTILLERY) && !weapon.isDestroyed()
                  && unit.getAmmo(weapon).stream().anyMatch(ammo -> ammo.getUsableShotsLeft() > 0)) {
                ready++;
            }
        }
        return ready;
    }

    /** @return the names of the units' artillery weapons that are not destroyed, unit by unit */
    public static List<String> gunNames(Collection<Entity> units) {
        List<String> names = new ArrayList<>();
        for (Entity unit : units) {
            for (WeaponMounted weapon : unit.getWeaponList()) {
                if (weapon.getType().hasFlag(WeaponType.F_ARTILLERY) && !weapon.isDestroyed()) {
                    names.add(weapon.getShortName());
                }
            }
        }
        return names;
    }

    /** @return true when any of the units carries an artillery weapon, on or off the board */
    public static boolean hasArtillery(Collection<Entity> units) {
        return units.stream().anyMatch(Entity::hasArtillery);
    }

    /**
     * @param nukesAllowed whether the game allows nukes; Davy Crockett rounds count only then
     *
     * @return the shots left of each ammo the units' artillery carries, in {@link SpecialAmmo} order
     */
    public static Map<SpecialAmmo, Integer> loadedAmmo(Collection<Entity> units, boolean nukesAllowed) {
        Map<SpecialAmmo, Integer> loaded = new EnumMap<>(SpecialAmmo.class);
        for (Entity unit : units) {
            for (WeaponMounted weapon : unit.getWeaponList()) {
                if (!weapon.getType().hasFlag(WeaponType.F_ARTILLERY) || weapon.isDestroyed()) {
                    continue;
                }
                for (AmmoMounted ammo : unit.getAmmo(weapon)) {
                    SpecialAmmo kind = SpecialAmmo.forMunitions(ammo.getType().getMunitionType());
                    if (ammo.getUsableShotsLeft() > 0 && (kind != SpecialAmmo.DAVY_CROCKETT || nukesAllowed)) {
                        loaded.merge(kind, ammo.getUsableShotsLeft(), Integer::sum);
                    }
                }
            }
        }
        return loaded;
    }

    /**
     * @return the loaded ammo that can silence an enemy battery: no utility rounds, and no homing, which has no
     *       off-board spotter to guide it
     */
    public static Set<SpecialAmmo> counterBatteryAmmo(Collection<SpecialAmmo> loaded) {
        return loaded.stream().filter(ammo -> ammo != SpecialAmmo.HOMING && !ammo.isUtility())
              .collect(Collectors.toCollection(() -> EnumSet.noneOf(SpecialAmmo.class)));
    }

    /** @return the most ready guns on one unit: how many hexes a volley can fire on, since each gun fires once */
    public static int maxVolleyHexes(Collection<Entity> units) {
        return units.stream().mapToInt(BotArtillery::readyGuns).max().orElse(0);
    }

    /** @return true when a unit on the board has a ready gun, so shoot-and-scoot has something to move */
    public static boolean canScoot(Collection<Entity> units) {
        return units.stream().anyMatch(unit -> !unit.isOffBoard() && readyGuns(unit) > 0);
    }

    /** @return true when {@code bot}'s team has seen an enemy battery fire from off the board */
    public static boolean hasObservedEnemyBattery(Collection<Entity> units, Player bot) {
        return units.stream().anyMatch(unit -> unit.isOffBoard() && unit.getOwner() != null
              && unit.getOwner().isEnemyOf(bot) && unit.isOffBoardObserved(bot.getTeam()));
    }
}
