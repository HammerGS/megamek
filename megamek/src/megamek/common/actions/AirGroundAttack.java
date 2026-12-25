/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.common.actions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import megamek.MMConstants;
import megamek.common.HexTarget;
import megamek.common.Report;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.MoveStepType;
import megamek.common.equipment.AmmoMounted;
import megamek.common.equipment.AmmoType;
import megamek.common.equipment.BombMounted;
import megamek.common.equipment.WeaponMounted;
import megamek.common.equipment.WeaponType;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Aero;
import megamek.common.units.AeroSpaceFighter;
import megamek.common.units.BuildingTarget;
import megamek.common.units.Entity;
import megamek.common.units.EntityVisibilityUtils;
import megamek.common.units.IAero;
import megamek.common.units.IBomber;
import megamek.common.units.Infantry;
import megamek.common.units.LandAirMek;
import megamek.common.units.Mek;
import megamek.common.units.SmallCraft;
import megamek.common.units.Targetable;
import megamek.common.units.Terrains;
import megamek.common.units.UnitLocation;
import megamek.common.weapons.bayWeapons.LaserBayWeapon;
import megamek.common.weapons.bayWeapons.PPCBayWeapon;
import megamek.common.weapons.bayWeapons.PulseLaserBayWeapon;

/**
 * TW pp. 84, 242-246. An aircraft declares one run with its movement. The server, not the sender, expands
 * strafing hexes into targets and bomb mounts into payloads. Equipment numbers refer to the declaring aircraft.
 */
public record AirGroundAttack(Kind kind, int boardId, List<Coords> hexes, int targetType, int targetId,
      List<Integer> weapons, List<List<Integer>> bombs) implements MovementAttack {
    public enum Kind {
        STRAFE(1, 3, 5, 0),
        STRIKE(2, 5, 1, 1),
        ALTITUDE(1, Integer.MAX_VALUE, 10, 0),
        DIVE(MMConstants.DIVE_BOMB_MIN_ALTITUDE, MMConstants.DIVE_BOMB_MAX_ALTITUDE, 1, 2);

        public final int minimum, maximum, length, loss;

        Kind(int minimum, int maximum, int length, int loss) {
            this.minimum = minimum;
            this.maximum = maximum;
            this.length = length;
            this.loss = loss;
        }

        public boolean bombing() {
            return this == DIVE || this == ALTITUDE;
        }

        public boolean at(int altitude) {
            return altitude >= minimum && altitude <= maximum;
        }
    }

    /** The public part of the declaration. The target, weapons and payload remain in the server's order. */
    public record Footprint(Kind kind, List<Coords> hexes) implements java.io.Serializable {
        public Footprint {
            Objects.requireNonNull(kind);
            hexes = List.copyOf(hexes);
        }

        /** Match the whole run, not an earlier visit to the same hex. */
        public int launchIndex(List<Coords> track, Coords cell) {
            int start = Collections.indexOfSubList(track, hexes);
            int offset = hexes.indexOf(cell);
            if (start < 0 || offset < 0) { return -1; }
            return Math.max(0, start + offset - (kind.bombing() ? 0 : 1));
        }
    }

    public AirGroundAttack {
        Objects.requireNonNull(kind);
        hexes = List.copyOf(hexes);
        weapons = List.copyOf(weapons);
        bombs = bombs.stream().map(List::copyOf).toList();
    }

    public static boolean available(Entity actor, MovePath path) {
        return actor instanceof IAero aero && actor.isAirborneAeroOnGroundMap()
              && (actor instanceof AeroSpaceFighter || actor instanceof SmallCraft || actor instanceof LandAirMek)
              && !aero.isOutControlTotal() && !aero.isFlyingOff()
              && !actor.isDropping() && !actor.isEvading() && !actor.isDestroyed() && !actor.isDoomed()
              && path.getFinalAltitude() > 0 && !path.contains(MoveStepType.EVADE)
              && !path.contains(MoveStepType.RAM) && !path.contains(MoveStepType.LAND)
              && !path.contains(MoveStepType.VERTICAL_LAND) && !path.contains(MoveStepType.FLEE)
              && !path.contains(MoveStepType.RECOVER) && !path.contains(MoveStepType.JOIN)
              && !path.contains(MoveStepType.LAUNCH) && !path.contains(MoveStepType.UNDOCK)
              && path.getFinalBoardId() == actor.getBoardId()
              && (path.getFlightPathHex() == null || path.getFlightPathHex().isNoLocation());
    }

    /** Turns and altitude changes in place do not add a second target hex. */
    public static List<Coords> track(MovePath path) {
        List<Coords> cells = new ArrayList<>();
        Entity actor = path.getEntity();
        for (Coords position : actor.getPassedThrough()) {
            append(cells, position);
        }
        append(cells, actor.getPosition());
        for (var step : path.getStepVector()) {
            if (step.getBoardId() == path.getFinalBoardId()) {
                append(cells, step.getPosition());
            }
        }
        return List.copyOf(cells);
    }

    private static void append(List<Coords> cells, Coords position) {
        if (position != null && (cells.isEmpty() || !position.equals(cells.getLast()))) {
            cells.add(position);
        }
    }

    public static List<Coords> run(List<Coords> track, Coords first, Kind kind, int length) {
        int start = track.indexOf(first);
        if (start < 0 || length < 1) {
            return List.of();
        }
        int end = start + 1;
        while (end < track.size() && end - start < Math.min(length, kind.length)) {
            Coords prev = track.get(end - 1);
            Coords next = track.get(end);
            if (prev.distance(next) != 1 || (end > start + 1 && kind == Kind.STRAFE
                  && prev.direction(next) != first.direction(track.get(start + 1)))
                  || track.subList(start, end).contains(next)) {
                break;
            }
            end++;
        }
        return List.copyOf(track.subList(start, end));
    }

    public static boolean strafingWeapon(WeaponType type) {
        return (type.hasFlag(WeaponType.F_DIRECT_FIRE) && type.hasAnyFlag(WeaponType.F_LASER, WeaponType.F_PPC))
              || type.hasFlag(WeaponType.F_FLAMER) || type instanceof LaserBayWeapon
              || type instanceof PPCBayWeapon || type instanceof PulseLaserBayWeapon;
    }

    public static boolean inArc(Entity actor, WeaponMounted weapon) {
        if (actor.isSpheroid()) {
            return weapon.getLocation() == Aero.LOC_AFT || weapon.isRearMounted();
        }
        return !weapon.isRearMounted() && (actor instanceof LandAirMek
              ? weapon.getLocation() != Mek.LOC_LEFT_LEG && weapon.getLocation() != Mek.LOC_RIGHT_LEG
              : weapon.getLocation() != Aero.LOC_AFT);
    }

    public static List<WeaponMounted> mounts(Entity actor, Kind kind) {
        if (actor.isSpheroid() && kind != Kind.STRIKE) {
            return List.of();
        }
        return actor.getWeaponList().stream().filter(WeaponMounted::canFire).filter(weapon -> {
            WeaponType type = weapon.getType();
            if (kind.bombing()) {
                return !(actor instanceof SmallCraft) && actor.isBomber()
                      && type.hasFlag(kind == Kind.DIVE ? WeaponType.F_DIVE_BOMB
                      : WeaponType.F_ALT_BOMB);
            }
            return inArc(actor, weapon) && !type.hasAnyFlag(WeaponType.F_AUTO_TARGET, WeaponType.F_DIVE_BOMB,
                  WeaponType.F_ALT_BOMB, WeaponType.F_SPACE_BOMB, WeaponType.F_ARTILLERY, WeaponType.F_TAG)
                  && (kind != Kind.STRAFE || (strafingWeapon(type) && type.getAmmoType() == AmmoType.AmmoTypeEnum.NA))
                  && (type.getAmmoType() == AmmoType.AmmoTypeEnum.NA || weapon.isWeaponGroup()
                        || actor.usesWeaponBays() || (weapon.getLinkedAmmo() != null
                              && weapon.getLinkedAmmo().hasUsableShotsLeft()));
        }).toList();
    }

    public static List<Targetable> targets(Game game, int boardId, Coords cell, boolean strafe) {
        List<Targetable> targets = new ArrayList<>();
        if (strafe) {
            targets.add(new HexTarget(cell, boardId, Targetable.TYPE_HEX_CLEAR));
        }
        if (game.hasBuildingAt(cell, boardId)) {
            targets.add(new BuildingTarget(cell, game.getBoard(boardId), false));
        }
        for (Entity unit : game.getEntitiesVector(cell, boardId)) {
            if (!unit.isAirborne() && !unit.isDestroyed() && unit.getTransportId() == Entity.NONE
                  && !(strafe && unit instanceof Infantry && Compute.isInBuilding(game, unit))) {
                targets.add(unit);
            }
        }
        if (!strafe && game.getBoard(boardId).getHex(cell).containsTerrain(Terrains.WOODS)) {
            targets.add(new HexTarget(cell, boardId, Targetable.TYPE_HEX_CLEAR));
        }
        return targets;
    }

    @Override
    public boolean canDeclare(MovePath path) {
        Entity actor = path.getEntity();
        return available(actor, path) && path.isMoveLegal()
              && ((IAero) actor).checkStall(path).getValue() == TargetRoll.CHECK_FALSE
              && !(actor.isSpheroid() && path.getMpUsed() == 0 && path.getFinalNDown() == 0)
              && validFor(actor, path.getFinalAltitude(), track(path));
    }

    @Override
    public boolean canCommit(Entity actor, MovePath path) {
        return available(actor, path) && actor.getAltitude() == path.getFinalAltitude()
              && path.getFinalVelocityLeft() <= 0 && validFor(actor, actor.getAltitude(), actor.getPassedThrough());
    }

    @Override
    public List<Report> commit(Entity actor) {
        actor.setGroundAttack(new Footprint(kind, hexes));
        int message = switch (kind) {
            case STRAFE -> 9614;
            case STRIKE -> 9615;
            case ALTITUDE -> 9616;
            case DIVE -> 9617;
        };
        Report declaration = new Report(message).with(actor)
              .add(String.join(", ", hexes.stream().map(Coords::getBoardNum).toList()));
        if (kind.loss == 0) {
            return List.of(declaration);
        }
        actor.setAltitude(actor.getAltitude() - kind.loss);
        ((IAero) actor).setAltLossThisRound(kind.loss);
        return List.of(declaration, new Report(9095).with(actor).add(kind.loss));
    }

    /** Replay from the approach to this particular hex, or directly overhead for a bomb release. */
    public static UnitLocation launch(Entity actor, Coords cell) {
        List<Coords> track = actor.getPassedThrough();
        Footprint run = actor.getGroundAttack();
        int index = run == null ? -1 : run.launchIndex(track, cell);
        if (index < 0 || !(actor instanceof IAero aero)) {
            return null;
        }
        Coords approach = track.get(run.kind().bombing() ? Math.max(0, index - 1) : index);
        int facing = !approach.equals(cell) ? approach.direction(cell)
              : index + 1 < track.size() ? cell.direction(track.get(index + 1)) : actor.getFacing();
        var form = new UnitLocation.Form(actor.getConversionMode(), actor.getMovementMode(), actor.getTilesetModeString(),
              actor.isAero(), true, actor.getAltitude() + aero.getAltLossThisRound());
        return new UnitLocation(actor.getId(), track.get(index), facing, actor.getElevation(), actor.getBoardId(),
              actor.getProneCause(), form);
    }

    @Override
    public boolean canFire(Entity actor) {
        return actor instanceof IAero aero && actor.isAirborne() && !aero.isOutControlTotal()
              && validFor(actor, actor.getAltitude() + aero.getAltLossThisRound(), actor.getPassedThrough());
    }

    public static boolean strikeTarget(Entity actor, Targetable target) {
        return !(target instanceof Entity unit) || ((actor.isEnemyOf(unit)
              || actor.getGame().getOptions().booleanOption(OptionsConstants.BASE_FRIENDLY_FIRE))
              && EntityVisibilityUtils.detectedOrHasVisual(actor.getOwner(), actor.getGame(), unit)
              && !EntityVisibilityUtils.onlyDetectedBySensors(actor.getOwner(), unit));
    }

    private boolean validFor(Entity actor, int altitude, List<Coords> track) {
        if (actor.getBoardId() != boardId || !kind.at(altitude) || hexes.isEmpty() || hexes.size() > kind.length
              || Collections.indexOfSubList(track, hexes) < 0 || !hexes.equals(run(hexes, hexes.getFirst(), kind,
                    hexes.size())) || hexes.stream().anyMatch(c -> !actor.getGame().getBoard(boardId).contains(c))) {
            return false;
        }
        List<WeaponMounted> allowed = mounts(actor, kind);
        if (kind.bombing()) {
            if (!weapons.isEmpty() || allowed.size() < hexes.size() || bombs.size() != hexes.size()) {
                return false;
            }
            List<BombMounted> stores = actor.getBombs(AmmoType.F_GROUND_BOMB);
            var used = new HashSet<Integer>();
            int internal = 0;
            for (List<Integer> drop : bombs) {
                if (drop.isEmpty() || (kind == Kind.ALTITUDE && drop.size() > 2)) {
                    return false;
                }
                for (int id : drop) {
                    if (!used.add(id) || !(actor.getEquipment(id) instanceof BombMounted bomb)
                          || !stores.contains(bomb)) {
                        return false;
                    }
                    if (bomb.isInternalBomb()) {
                        internal++;
                    }
                }
            }
            return internal == 0 || (actor instanceof IBomber bomber && internal + bomber.getUsedInternalBombs() <= 6);
        }
        if (!bombs.isEmpty() || weapons.isEmpty() || new HashSet<>(weapons).size() != weapons.size()
              || weapons.stream().anyMatch(id -> !allowed.contains(actor.getEquipment(id)))) {
            return false;
        }
        if (kind == Kind.STRAFE) {
            return altitude != 1 || !hexes.contains(track.getFirst());
        }
        return targets(actor.getGame(), boardId, hexes.getFirst(), false).stream()
              .anyMatch(target -> target.getTargetType() == targetType && target.getId() == targetId
                    && strikeTarget(actor, target));
    }

    @Override
    public List<WeaponAttackAction> attacks(Entity actor) {
        Game game = actor.getGame();
        List<WeaponAttackAction> shots = new ArrayList<>();
        if (kind.bombing()) {
            var racks = mounts(actor, kind);
            for (int i = 0; i < hexes.size(); i++) {
                HexTarget target = new HexTarget(hexes.get(i), boardId, Targetable.TYPE_HEX_AERO_BOMB);
                var shot = new WeaponAttackAction(actor.getId(), target.getTargetType(), target.getId(),
                      racks.get(i).getEquipmentNum());
                for (int id : bombs.get(i)) {
                    BombMounted bomb = (BombMounted) actor.getEquipment(id);
                    shot.getBombPayloads().get(bomb.isInternalBomb() ? "internal" : "external")
                          .addBombs(bomb.getType().getBombType(), 1);
                }
                shots.add(shot);
            }
        } else {
            boolean strafe = kind == Kind.STRAFE;
            List<Targetable> targets = strafe ? hexes.stream().flatMap(c -> targets(game, boardId, c, true).stream())
                  .toList() : List.of(game.getTarget(targetType, targetId));
            // Resolve each hex's guns together so one strafing pass doesn't restart for every weapon.
            for (Targetable target : targets) {
                for (int id : weapons) {
                    WeaponMounted mount = (WeaponMounted) actor.getEquipment(id);
                    var shot = new WeaponAttackAction(actor.getId(), target.getTargetType(), target.getId(), id);
                    shot.setStrafing(strafe);
                    shot.setStrafingFirstShot(strafe && target == targets.getFirst());
                    AmmoMounted ammo = mount.getLinkedAmmo();
                    if (ammo != null) {
                        shot.setAmmoId(ammo.getEquipmentNum());
                        shot.setAmmoCarrier(ammo.getEntity().getId());
                        shot.setAmmoMunitionType(ammo.getType().getMunitionType());
                    }
                    shots.add(shot);
                }
            }
        }
        return shots;
    }
}
