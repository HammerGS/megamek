/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import megamek.client.lobby.LobbyCommands;
import megamek.client.lobby.LobbyForces;
import megamek.client.lobby.LobbyForces.Formation;
import megamek.client.lobby.LobbyForces.Row;
import megamek.client.lobby.LobbySession;
import megamek.common.force.Force;
import megamek.common.force.Forces;
import megamek.common.units.Entity;

/**
 * The native lobby's unit and formation actions that its forces column runs itself, on the Swing thread: dropping
 * dragged units and formations, moving one up or down, configuring a unit, and deleting. They follow the old Swing lobby's
 * force tree's drop rules and use the lobby's commands ({@link LobbyCommands}), whose checks refuse what
 * the local player may not do. It needs neither OpenGL nor Swing components, so it can be tested on its own. The unit
 * menu itself is {@link megamek.client.lobby.LobbyUnitMenu}.
 */
final class LobbyForcesController {

    /**
     * Where dragged units or formations are dropped: on empty space, a formation or a unit, or between two rows of the
     * dragged one's own list, which moves it to a place in that list.
     */
    enum TargetKind {
        NONE, FORMATION, UNIT, PLACE
    }

    /**
     * A drop target.
     *
     * @param id the formation's or unit's id, or for {@link TargetKind#PLACE} the place in its list, 0 being the
     *           first; ignored for {@link TargetKind#NONE}
     */
    record Target(TargetKind kind, int id) {
        static final Target NONE = new Target(TargetKind.NONE, -1);

        static Target formation(int id) {
            return new Target(TargetKind.FORMATION, id);
        }

        static Target unit(int id) {
            return new Target(TargetKind.UNIT, id);
        }

        static Target place(int place) {
            return new Target(TargetKind.PLACE, place);
        }
    }

    private final LobbySession session;
    private final LobbyCommands commands;

    LobbyForcesController(LobbySession session, LobbyCommands commands) {
        this.session = session;
        this.commands = commands;
    }

    /**
     * Whether units or formations may be dropped on {@code target}, as the Swing force tree allows it: either units or
     * formations, never both or neither, and formations only one at a time onto another formation or onto empty space.
     */
    static boolean accepts(Collection<Integer> unitIds, Collection<Integer> formationIds, Target target) {
        if (unitIds.isEmpty() == formationIds.isEmpty()) {
            return false;
        }
        if (target.kind() == TargetKind.PLACE) {
            return unitIds.size() + formationIds.size() == 1 && target.id() >= 0;
        }
        if (!formationIds.isEmpty()) {
            return target.kind() == TargetKind.NONE
                  || (target.kind() == TargetKind.FORMATION && formationIds.size() == 1
                  && !formationIds.contains(target.id()));
        }
        return true;
    }

    /**
     * Drops units or formations on {@code target}: units dropped on a formation or on a unit in one join it, dropped on
     * empty space or a unit in none they leave their formation; a formation dropped on another becomes part of it, and
     * dropped on empty space becomes a top-level formation. A single unit or formation dropped on a place moves there
     * in its list.
     *
     * @return whether anything was asked of the server
     */
    boolean drop(Collection<Integer> unitIds, Collection<Integer> formationIds, Target target) {
        if (!accepts(unitIds, formationIds, target)) {
            return false;
        }
        Forces forces = session.game().getForces();
        if (target.kind() == TargetKind.PLACE) {
            List<Force> formations = formations(formationIds);
            List<Entity> units = units(unitIds);
            if (!formations.isEmpty()) {
                commands.forceMoveTo(formations.getFirst(), target.id());
            } else if (!units.isEmpty()) {
                commands.forceMoveTo(units.getFirst(), target.id());
            } else {
                return false;
            }
            return true;
        }
        if (!formationIds.isEmpty()) {
            if (target.kind() == TargetKind.NONE) {
                commands.forcePromote(formationIds);
            } else {
                commands.forceAttach(formationIds.iterator().next(), target.id());
            }
            return true;
        }
        List<Entity> units = units(unitIds);
        if (units.isEmpty()) {
            return false;
        }
        int formation = switch (target.kind()) {
            case NONE, PLACE -> Force.NO_FORCE;
            case FORMATION -> target.id();
            case UNIT -> session.game().getEntity(target.id()) instanceof Entity onto ? onto.getForceId()
                  : Force.NO_FORCE;
        };
        if (formation == Force.NO_FORCE || forces == null || !forces.contains(formation)) {
            if (units.stream().noneMatch(Entity::partOfForce)) {
                return false;
            }
            commands.forceRemoveEntity(units);
        } else {
            commands.forceAddEntity(units, formation);
        }
        return true;
    }

    /** Moves a single unit or formation one place up or down within its formation. */
    void move(Collection<Integer> unitIds, Collection<Integer> formationIds, boolean up) {
        commands.forceMove(formations(formationIds), units(unitIds), up);
    }

    /**
     * Returns the place in its own list that a drop in a gap between the shown rows moves the one dragged unit or
     * formation to, as the Swing force tree reorders: a unit among its formation's units, a sub-formation among its
     * parent's sub-formations, a top-level formation among its owner's top-level formations. A unit in no formation
     * has no order to change.
     *
     * @param shown the formations, for a top-level formation's owner
     * @param rows  the rows the formations view shows, in order, without those a folded formation hides
     * @param gap   the gap the drop lands in: 0 above the first row, {@code rows.size()} below the last
     *
     * @return the place, 0 being the first, or -1 when the gap is not between two rows of the dragged one's list, or
     *       more or other than one unit or formation is dragged
     */
    static int place(LobbyForces shown, List<Row> rows, Collection<Integer> unitIds, Collection<Integer> formationIds,
          int gap) {
        if (unitIds.size() + formationIds.size() != 1 || gap < 0 || gap > rows.size()) {
            return -1;
        }
        boolean formation = !formationIds.isEmpty();
        int id = formation ? formationIds.iterator().next() : unitIds.iterator().next();
        int draggedIndex = -1;
        for (int index = 0; index < rows.size() && draggedIndex < 0; index++) {
            Row row = rows.get(index);
            if (formation ? row.formationId() == id : !row.formation() && row.unitId() == id) {
                draggedIndex = index;
            }
        }
        if (draggedIndex < 0) {
            return -1;
        }
        Row dragged = rows.get(draggedIndex);
        if (!formation && dragged.parentId() == Force.NO_FORCE) {
            return -1;
        }
        int owner = ownerOf(shown, dragged);
        List<Integer> siblings = new ArrayList<>();
        for (int index = 0; index < rows.size(); index++) {
            Row row = rows.get(index);
            if (row.formation() == formation && row.parentId() == dragged.parentId()
                  && (dragged.parentId() != Force.NO_FORCE || ownerOf(shown, row) == owner)) {
                siblings.add(index);
            }
        }
        int insert = siblings.indexOf(gap);
        if (insert < 0 && end(rows, siblings.getLast()) == gap) {
            insert = siblings.size();
        }
        if (insert < 0) {
            return -1;
        }
        return placeAfterMove(insert, siblings.indexOf(draggedIndex));
    }

    /** The owner of a formation's row, or -1 for a unit's row or an unknown formation. */
    private static int ownerOf(LobbyForces shown, Row row) {
        return row.formation() && shown.formation(row.formationId()) instanceof Formation formation
              ? formation.ownerId() : -1;
    }

    /** The row after the one at {@code index} and every row shown below it in the tree. */
    private static int end(List<Row> rows, int index) {
        int depth = rows.get(index).depth();
        int end = index + 1;
        while (end < rows.size() && rows.get(end).depth() > depth) {
            end++;
        }
        return end;
    }

    /**
     * Returns the place an item ends up in when it is moved within its own list, given the insertion point counted in
     * that list before the move. An insertion point below the item's own place counts the item itself, so the place
     * is one less.
     *
     * @param insertIndex  the insertion point, 0 meaning above the first item
     * @param currentIndex the item's place before the move
     *
     * @return the item's place after the move, 0 being the first
     */
    static int placeAfterMove(int insertIndex, int currentIndex) {
        return (insertIndex > currentIndex) ? (insertIndex - 1) : insertIndex;
    }

    /** Opens the unit's configuration, as a double click in the Swing lobby does, when the local player may edit it. */
    boolean configure(int unitId) {
        if (session.game().getEntity(unitId) instanceof Entity entity && commands.isEditable(entity)) {
            commands.customizeMek(entity);
            return true;
        }
        return false;
    }

    /** Deletes the units and formations, the formations with their units, after asking. */
    void delete(Collection<Integer> unitIds, Collection<Integer> formationIds) {
        List<Entity> units = units(unitIds);
        List<Force> formations = formations(formationIds);
        if (!units.isEmpty() || !formations.isEmpty()) {
            commands.delete(formations, units, true);
        }
    }

    private List<Entity> units(Collection<Integer> ids) {
        List<Entity> units = new ArrayList<>();
        for (int id : ids) {
            if (session.game().getEntity(id) instanceof Entity entity) {
                units.add(entity);
            }
        }
        return units;
    }

    private List<Force> formations(Collection<Integer> ids) {
        Forces forces = session.game().getForces();
        List<Force> formations = new ArrayList<>();
        for (int id : ids) {
            if (forces != null && forces.contains(id)) {
                formations.add(forces.getForce(id));
            }
        }
        return formations;
    }
}
