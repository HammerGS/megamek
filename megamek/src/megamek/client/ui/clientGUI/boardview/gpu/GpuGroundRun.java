/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.text;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import jakarta.annotation.Nullable;
import megamek.common.actions.AirGroundAttack;
import megamek.common.actions.AirGroundAttack.Kind;
import megamek.common.board.Coords;
import megamek.common.equipment.AmmoType;
import megamek.common.equipment.BombMounted;
import megamek.common.equipment.Mounted;
import megamek.common.equipment.WeaponMounted;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Entity;
import megamek.common.units.IAero;
import megamek.common.units.Targetable;

/** EDT-side ground attack picker. Hover changes only the illustrated run, never the submitted order. */
final class GpuGroundRun {
    enum Edit { SHORTER, LONGER, NEXT_TARGET, NEXT_ITEM, TOGGLE }

    record View(Kind kind, int length, int limit, String target, int choices, String item, String store,
          boolean selected, int items, String summary, String altitude, String note, boolean warning,
          String plate, Set<Coords> exposed, AirGroundAttack preview, boolean pinned, boolean ready, String attackPhase) { }

    static String attackPhase(Game game) {
        boolean totalWarfare = OptionsConstants.RULES_TW.equals(game.getOptions().stringOption(OptionsConstants.RULES_SYSTEM));
        return text(totalWarfare ? "GroundRun.phase.weapon" : "GroundRun.phase.ranged");
    }

    private final List<Coords> track;
    private final int altitude;
    private final int actorId;
    private final List<Integer> selected = new ArrayList<>();
    private final List<List<Integer>> drops = new ArrayList<>();
    private Kind kind;
    private int length;
    private int target;
    private int item;
    private Coords pin;
    private View shown;

    GpuGroundRun(MovePath path) {
        track = AirGroundAttack.track(path);
        actorId = path.getEntity().getId();
        altitude = path.getFinalAltitude();
        mode(path.getEntity(), path.getEntity().isSpheroid() || altitude > 3 ? Kind.STRIKE : Kind.STRAFE);
    }

    boolean matches(MovePath path) {
        return actorId == path.getEntity().getId() && altitude == path.getFinalAltitude()
              && track.equals(AirGroundAttack.track(path));
    }

    void mode(Entity actor, Kind next) {
        kind = next;
        target = item = 0;
        selected.clear();
        drops.clear();
        var mounts = AirGroundAttack.mounts(actor, kind);
        var stores = actor.getBombs(AmmoType.F_GROUND_BOMB);
        length = kind == Kind.ALTITUDE ? Math.max(1, Math.min(kind.length, Math.min(stores.size(), mounts.size())))
              : kind.length;
        if (kind.bombing()) {
            for (int i = 0; i < length; i++) {
                var drop = new ArrayList<Integer>();
                if (i < stores.size()) {
                    drop.add(stores.get(i).getEquipmentNum());
                }
                drops.add(drop);
            }
        } else {
            mounts.forEach(w -> selected.add(w.getEquipmentNum()));
        }
        shown = null;
    }

    boolean pin(@Nullable Coords cell) {
        if (cell == null || !track.contains(cell)) {
            return false;
        }
        pin = cell;
        target = 0;
        shown = null;
        return true;
    }

    void edit(Edit edit, Entity actor) {
        if (shown == null) {
            return;
        }
        switch (edit) {
            case SHORTER, LONGER -> {
                length = Math.clamp(length + (edit == Edit.SHORTER ? -1 : 1), 1, shown.limit());
                target = 0;
            }
            case NEXT_TARGET -> target = (target + 1) % Math.max(1, shown.choices());
            case NEXT_ITEM -> item = (item + 1) % Math.max(1, shown.items());
            case TOGGLE -> {
                var items = items(actor);
                if (item >= items.size()) {
                    return;
                }
                Integer id = items.get(item).getEquipmentNum();
                List<Integer> active = kind.bombing() ? drops.get(target) : selected;
                if (!active.remove(id)) {
                    if (kind.bombing()) {
                        drops.forEach(drop -> drop.remove(id));
                        if (kind == Kind.ALTITUDE && active.size() == 2) {
                            active.removeLast();
                        }
                    }
                    active.add(id);
                }
            }
        }
        shown = null;
    }

    private List<? extends Mounted<?>> items(Entity actor) {
        return kind.bombing() ? actor.getBombs(AmmoType.F_GROUND_BOMB) : AirGroundAttack.mounts(actor, kind);
    }

    View capture(MovePath path, @Nullable Coords hover, GpuBattleStatus.Snapshot status) {
        Entity actor = path.getEntity();
        int board = path.getFinalBoardId();
        Coords start = pin != null ? pin : hover != null && track.contains(hover) ? hover : track.getFirst();
        List<Coords> cells = AirGroundAttack.run(track, start, kind, length);
        List<Targetable> targets = kind != Kind.STRIKE ? List.of()
              : AirGroundAttack.targets(actor.getGame(), board, start, false).stream()
                    .filter(t -> !(t instanceof Entity) || status.units().stream()
                          .anyMatch(u -> !u.sensorContact() && u.id() == t.getId()))
                    .filter(t -> AirGroundAttack.strikeTarget(actor, t)).toList();
        int choices = kind == Kind.ALTITUDE ? cells.size() : targets.size();
        target = Math.min(target, Math.max(0, choices - 1));
        Targetable aim = targets.isEmpty() ? null : targets.get(target);
        String label = aim == null ? cells.get(target).getBoardNum() : aim.getDisplayName();
        var items = items(actor);
        item = Math.min(item, Math.max(0, items.size() - 1));
        Mounted<?> mount = items.isEmpty() ? null : items.get(item);
        List<List<Integer>> payload = kind.bombing() ? drops.subList(0, cells.size()) : List.of();
        var order = new AirGroundAttack(kind, board, cells, aim == null ? -1 : aim.getTargetType(),
              aim == null ? Entity.NONE : aim.getId(), selected, payload);
        boolean on = mount != null && (kind.bombing() ? drops.get(target) : selected).contains(mount.getEquipmentNum());
        String name = mount == null ? text("GroundRun.none") : mount.getName();
        String store = "";
        if (mount != null) {
            store = text("GroundRun.item", item + 1, items.size());
            if (mount instanceof BombMounted bomb) {
                store += " " + text(bomb.isInternalBomb() ? "GroundRun.internal" : "GroundRun.external");
            }
        }
        int heat = items.stream().mapToInt(w -> w instanceof WeaponMounted weapon
              && selected.contains(w.getEquipmentNum()) ? weapon.getCurrentHeat() : 0).sum();
        int count = payload.stream().mapToInt(List::size).sum();
        String summary = kind.bombing() ? text("GroundRun.bombs", count, items.size())
              : text("GroundRun.weapons", selected.size(), heat);
        String height = text("GroundRun.altitude", altitude);
        if (kind.loss > 0 && kind.at(altitude)) {
            height += " \u2192 " + (altitude - kind.loss);
        }
        int descent = path.getFinalNDown() + kind.loss;
        if (descent > 2 && kind.at(altitude)) {
            var check = ((IAero) actor).checkDown(descent, path.getLastStepMovementType());
            height += "  " + text("GroundRun.control", check.getValueAsString());
        }
        Set<Coords> affected = new HashSet<>(cells);
        for (int i = 0; i < payload.size(); i++) {
            for (int id : payload.get(i)) {
                if (actor.getEquipment(id) instanceof BombMounted bomb && bomb.getType().getBlastRadius() > 0) {
                    affected.addAll(cells.get(i).allAtDistanceOrLess(bomb.getType().getBlastRadius()));
                }
            }
        }
        Set<Coords> exposed = new HashSet<>();
        int enemies = 0;
        int friends = 0;
        String friend = "";
        for (var unit : status.units()) {
            if (unit.boardId() != board || unit.sensorContact() || unit.destroyed() || unit.position() == null
                  || !affected.contains(unit.position()) || unit.id() == actorId
                  || (kind == Kind.STRIKE && (aim == null || aim.getTargetType() != Targetable.TYPE_ENTITY
                        || aim.getId() != unit.id()))) {
                continue;
            }
            Entity other = actor.getGame().getEntity(unit.id());
            if (other == null || other.isAirborne() || other.getTransportId() != Entity.NONE) {
                continue;
            }
            if (unit.side() == GpuBattleStatus.Side.ENEMY) {
                enemies++;
            } else {
                friends++;
                exposed.add(unit.position());
                friend = text("GroundRun.friend", unit.chassis(), unit.position().getBoardNum());
            }
        }
        String why = null;
        if (actor.isSpheroid() && kind != Kind.STRIKE) {
            why = text("GroundRun.spheroid");
        } else if (!kind.at(altitude)) {
            why = text("GroundRun.height", kind.minimum, kind.maximum);
        } else if (items.isEmpty() || (kind.bombing() && AirGroundAttack.mounts(actor, kind).isEmpty())) {
            why = text(kind.bombing() ? "GroundRun.noBombs" : "GroundRun.noWeapons");
        } else if (kind == Kind.STRIKE && aim == null) {
            why = text("GroundRun.noTarget");
        } else if (kind == Kind.STRAFE && altitude == 1 && cells.contains(track.getFirst())) {
            why = text("GroundRun.approach");
        } else if (!kind.bombing() && selected.isEmpty()) {
            why = text("GroundRun.selectWeapon");
        } else if (payload.stream().anyMatch(List::isEmpty)) {
            why = text("GroundRun.emptyDrop", cells.get(payload.indexOf(List.of())).getBoardNum());
        } else if (!path.isMoveLegal()) {
            why = text("GroundRun.finish");
        } else if (!order.canDeclare(path)) {
            why = text("AirGroundAttack.changed");
        }
        String note = why != null ? why : friends > 0 ? friend
              : text(pin == null ? "GroundRun.pick" : "GroundRun.pinned", start.getBoardNum());
        String plate = text("GroundRun.plate", enemies, friends);
        shown = new View(kind, length, kind.bombing() ? drops.size() : kind.length, label, choices, name, store, on,
              items.size(), summary, height, note, why != null || friends > 0, plate, Set.copyOf(exposed), order,
              pin != null, pin != null && why == null, attackPhase(actor.getGame()));
        return shown;
    }

    boolean confirms(View view, MovePath path) {
        return view.equals(shown) && view.ready() && matches(path) && view.preview().canDeclare(path);
    }
}
