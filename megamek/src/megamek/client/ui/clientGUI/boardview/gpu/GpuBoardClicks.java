/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.event.InputEvent;
import java.util.List;

import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import org.megamek.render.math.Ray;

/** Resolve a primary board click against the presented frame. The source owns command execution on Swing. */
final class GpuBoardClicks {
    static final long DOUBLE_CLICK_MILLIS = 400;
    private final GpuBoardSource source;
    private final GpuHudState state;
    private int publishedFocus = Entity.NONE;
    private int publishedCard = Entity.NONE;
    private int publishedOwnCard = Entity.NONE;
    private int pendingSelect = Entity.NONE;
    private Coords clickedHex;
    private long clickedAt, generation;
    private List<BoardScene.Unit> roster;
    private Coords stackHex;
    private List<Integer> occupants;

    GpuBoardClicks(GpuBoardSource source, GpuHudState state) {
        this.source = source;
        this.state = state;
    }

    void update(BoardSource.Frame frame, boolean playbackBusy) {
        update(frame, playbackBusy, source.dialog() != null);
        updateDeploymentPreview(frame.status());
    }

    /** Suppress the ghost when selection is cleared or the card shows another own unit that cannot deploy. */
    void updateDeploymentPreview(GpuBattleStatus.Snapshot status) {
        source.holdDeploymentPreview(state.turnLocked(status) || inspectingOtherOwn(status));
    }

    /** Publish a change of focus once. A pending dialog defers automatic selection until the turn can accept it. */
    void update(BoardSource.Frame frame, boolean playbackBusy, boolean dialog) {
        if (frame.scene() == null || frame.scene().units() != roster) { roster = null; }
        int select = state.update(frame, playbackBusy);
        if (select != Entity.NONE) {
            pendingSelect = select;
        }
        if (pendingSelect != Entity.NONE && (!frame.status().myTurn() || state.focus() != pendingSelect)) {
            // The turn or the focus moved on first.
            pendingSelect = Entity.NONE;
        } else if (pendingSelect != Entity.NONE && !dialog && !playbackBusy) {
            // Not while a dialog is pending: the source's input guard would drop the command.
            source.selectUnit(pendingSelect);
            pendingSelect = Entity.NONE;
        }
        if (state.focus() != publishedFocus) {
            publishedFocus = state.focus();
            source.setFocusUnit(publishedFocus);
        }
        int card = state.cardUnit();
        if (card != publishedCard) {
            publishedCard = card;
            source.setCardUnit(card);
        }
        int ownCard = state.ownCardUnit();
        if (ownCard != publishedOwnCard) {
            publishedOwnCard = ownCard;
            source.setOwnCardUnit(ownCard);
        }
    }

    /** An outstanding gesture belongs to the actor and board on which it started. */
    static boolean sameTurn(BoardSource.Frame before, BoardSource.Frame after) {
        if (before == null || after == null) { return false; }
        var was = before.status();
        var now = after.status();
        return before.boardGeneration() == after.boardGeneration() && was.actorId() == now.actorId()
              && was.turnIndex() == now.turnIndex() && was.phase() == now.phase() && was.round() == now.round()
              && was.myTurn() == now.myTurn() && (before.scene() == after.scene()
              || before.scene() != null && after.scene() != null && before.scene().boardId() == after.scene().boardId());
    }

    /** Two plain left clicks on the same hex of the same board form a pair. A third starts a new pair. */
    boolean doubleClick(Coords coords, boolean plain, long boardGeneration) {
        return doubleClick(coords, plain, boardGeneration, System.currentTimeMillis());
    }

    boolean doubleClick(Coords coords, boolean plain, long boardGeneration, long now) {
        boolean second = plain && coords != null && coords.equals(clickedHex) && generation == boardGeneration
              && now >= clickedAt && now - clickedAt <= DOUBLE_CLICK_MILLIS;
        clickedHex = plain && !second ? coords : null;
        clickedAt = now;
        generation = boardGeneration;
        return second;
    }

    void cancelClick() { clickedHex = null; }

    /** A unit or marker owns the measurement height. The ring still marks the floor in its hex. */
    record Pick(Coords coords, int entityId, float floorZ, boolean onTerrain) {
        static final Pick NONE = new Pick(null, Entity.NONE, Float.NaN, false);

        float pointedZ() { return onTerrain ? floorZ : Float.NaN; }

        static Pick resolve(BoardScene scene, Ray ray, Coords coords, int entityId, boolean onTerrain,
              BoardGeometry.Hit floor, GpuBattleStatus.Snapshot status, UnitPlayback playback) {
            if (coords == null) { return NONE; }
            float z = floor != null && floor.coords().equals(coords)
                  ? ray.origin.z + ray.direction.z * (float) Math.sqrt(floor.distance()) : Float.NaN;
            if (entityId == Entity.NONE) { entityId = footprint(scene, coords, z, status, playback); }
            return new Pick(coords, entityId, z, onTerrain);
        }
    }

    /** Only a placed unit can intercept a terrain pick on its own floor. */
    private static int footprint(BoardScene scene, Coords coords, float floorZ, GpuBattleStatus.Snapshot status,
          UnitPlayback playback) {
        for (BoardScene.Unit unit : scene.units()) {
            if (!unit.footprint().contains(coords) || playback.destroyed(unit, playback.death(unit))
                  || UnitPlacement.placingPreview(unit, status)) { continue; }
            if (!scene.tile(coords).building() || Float.isNaN(floorZ)
                  || GpuLosResult.pointedLevel(floorZ) == Math.round(unit.location().elevation())) {
                return unit.id();
            }
        }
        return Entity.NONE;
    }

    /** A pending second point uses the first point's modifier even if Alt has been released. */
    static int clickModifiers(BoardSource.Frame frame, int modifiers) {
        return GpuBoardSource.isMeasurement(modifiers) ? modifiers : modifiers | frame.panels().los().pending();
    }

    boolean pickHex(BoardSource.Frame frame, Coords coords) {
        if (!picking(frame)) { return false; }
        source.players().pickHex(coords);
        return true;
    }

    /** In the local deployment turn, whether the card shows an own unit that is not the one being deployed. */
    private boolean inspectingOtherOwn(GpuBattleStatus.Snapshot status) {
        if (!status.myTurn() || !status.phase().isDeployment() || state.inspected == status.actorId()) {
            return false;
        }
        GpuBattleStatus.UnitStatus unit = state.presented(state.inspected);
        return unit != null && unit.side() == GpuBattleStatus.Side.OWN;
    }

    static boolean planning(BoardSource.Frame frame) {
        GpuBattleStatus.Snapshot status = frame.status();
        return status.myTurn() && status.phase().isMovement() && frame.panels().move().planner();
    }

    static boolean picking(BoardSource.Frame frame) {
        return frame.panels().players().pick() != null;
    }

    /** The open hex pick of a unit to set down beside its carrier, or null. */
    static GpuTransport.Pick unloadPick(BoardSource.Frame frame) {
        GpuTransport transport = frame.panels().move().traits().transport();
        return transport == null ? null : transport.pick();
    }

    /**
     * The unit a left click with this pick takes, which the board view's hover shows too (its cursor, outline, tag and
     * route preview): the unit {@link #boardUnit} gives, or the next of its hex's units ({@link #cycled}).
     */
    int clickedUnit(BoardSource.Frame frame, Coords coords, int unitId) {
        int taken = boardUnit(frame, coords, unitId);
        return taken == Entity.NONE || frame == null ? taken : cycled(frame, coords, taken);
    }

    /**
     * The unit a left click with this pick takes before a stack's turn ({@link #clickedUnit}). In the local planning
     * turn it is none, so the click plans the move there as in an empty hex, on a hex of the plan's envelope, the legal
     * end hexes the board highlights on the actor's board, other than the actor's own hex: a unit's model there as
     * well as the ground; on a transport the actor can board ({@link GpuMovePlan.Snapshot#mounts}); and on a hex
     * around a carrier picked for a unit to set down in. Otherwise it is the picked unit, which a click selects or
     * inspects.
     */
    int boardUnit(BoardSource.Frame frame, Coords coords, int unitId) {
        if (unitId == Entity.NONE || coords == null || frame == null || frame.scene() == null
              || !planning(frame) || state.turnLocked(frame.status())) {
            return unitId;
        }
        GpuTransport.Pick pick = unloadPick(frame);
        if (pick != null && (pick.open().contains(coords) || pick.blocked().containsKey(coords))) {
            return Entity.NONE;
        }
        GpuMovePlan.Snapshot move = frame.panels().move();
        GpuBattleStatus.Snapshot status = frame.status();
        GpuBattleStatus.UnitStatus actor = GpuHudState.unit(status, status.actorId());
        boolean destination = actor != null && actor.boardId() == frame.scene().boardId()
              && move.envelope().containsKey(coords) && !coords.equals(actor.position());
        return destination || move.mounts().contains(unitId) ? Entity.NONE : unitId;
    }

    /**
     * The unit a left click on {@code coords} takes instead of the picked {@code unitId}: while the unit the HUD shows
     * as taken (the fire orders' focused target, else the card's unit) stands in that hex, the next of the hex's units
     * after it, so repeated clicks on a stack select, inspect or focus its units in turn.
     * Only units the status lists take part, not the wrecks the board draws too, and while a click focuses
     * targets (the local FIRING turn) no sensor contact, which it cannot focus.
     */
    private int cycled(BoardSource.Frame frame, Coords coords, int unitId) {
        // The pointer can stay on this stack for many frames. Only membership is stable across HUD changes.
        if (frame.scene() == null || coords == null) { return unitId; }
        if (roster != frame.scene().units() || !coords.equals(stackHex)) {
            roster = frame.scene().units();
            stackHex = coords;
            occupants = GpuContextMenu.stack(frame.scene(), coords);
        }
        if (occupants.isEmpty() || occupants.size() == 1 && occupants.getFirst() == unitId) { return unitId; }
        GpuBattleStatus.Snapshot status = frame.status();
        boolean aiming = status.myTurn() && status.phase().isFiring() && !state.turnLocked(status);
        List<Integer> stack = occupants.stream().filter(id -> {
            GpuBattleStatus.UnitStatus unit = GpuHudState.unit(status, id);
            return unit != null && !(aiming && unit.sensorContact());
        }).toList();
        for (int shown : new int[] { frame.panels().fire().focus().key().unitId(), state.cardUnit() }) {
            int at = shown == Entity.NONE ? -1 : stack.indexOf(shown);
            if (at >= 0) {
                return stack.get((at + 1) % stack.size());
            }
        }
        return unitId;
    }

    /**
     * Apply phase gestures during a local turn and the selection rule outside it. A second click can confirm
     * a route or deployment when its destination matches the clicked hex.
     */
    void leftClick(BoardSource.Frame frame, Coords coords, int clicked, int modifiers, float pointedZ,
          boolean doubleClick) {
        GpuBattleStatus.Snapshot status = frame.status();
        GpuBattleStatus.UnitStatus unit = GpuHudState.unit(status, clicked);
        GpuHudData data = frame.panels();
        GamePhase phase = status.phase();
        boolean own = unit != null && unit.side() == GpuBattleStatus.Side.OWN;
        boolean shift = (modifiers & InputEvent.SHIFT_DOWN_MASK) != 0;
        boolean control = (modifiers & InputEvent.CTRL_DOWN_MASK) != 0;
        if (!status.myTurn() || state.turnLocked(status)) {
            // Outside the local turn, and in it with the selection cleared: a unit is selected or inspected, a hex
            // does nothing.
            if (unit != null) {
                select(frame, unit.id());
            }
        } else if (source.strategic()) {
            // SBF: a left click is MegaMek's board click on the hex, a formation's too
            source.click(coords, false, modifiers);
        } else if (planning(frame)) {
            if (shift) {
                source.moves().faceToward(coords, frame.scene().boardId());
            } else if (unit == null || control) {
                source.moves().planTo(coords, frame.scene().boardId(), control, pointedZ);
                if (doubleClick) {
                    source.moves().confirmAt(coords, frame.scene().boardId());
                }
            } else {
                select(frame, unit.id());
            }
        } else if (phase.isFiring() && shift) {
            // Shift+click twists the torso toward the hex, also one a unit stands in, as MegaMek's Shift+click does
            // (FiringDisplay.hexMoused): it selects and targets nothing, and the armed weapon stays armed.
            source.hover(coords, modifiers);
            source.click(coords, false, modifiers);
        } else if (phase.isFiring() && unit != null) {
            if (!own) { state.inspected = unit.id(); }
            if (own) {
                select(frame, unit.id());
            } else if (unit.sensorContact()) {
                // Not targetable (H19): the fire orders refuse it with their toast, and the armed weapon stays armed.
                source.fire().focusTarget(TargetKey.unit(unit.id()));
            } else {
                GpuContextMenu.focusTarget(source, state, TargetKey.unit(unit.id()));
            }
        } else if (phase.isFiring()) {
            // A hex: MegaMek's board click chooses its target, a building or a wooded hex too, and the armed weapon
            // fires at it once, as at an enemy.
            source.hover(coords, modifiers);
            source.fire().clickHex(coords, modifiers, state.armedWeapon);
            state.armedWeapon = -1;
        } else if (phase.isPhysical() && unit != null) {
            if (own) {
                select(frame, unit.id());
            } else {
                state.inspected = unit.id();
                if (data.physical().adjacentTargets().contains(unit.id())) {
                    source.physical().target(unit.id());
                }
            }
        } else if (phase.isDeployment() && inspectingOtherOwn(status)) {
            // The card shows an own unit that cannot deploy in this turn: a click places nothing, so MegaMek's current
            // unit is not placed unseen; a unit there is selected or inspected.
            if (unit != null) {
                select(frame, unit.id());
            }
        } else if (phase.isMovement() && data.move().active() && data.move().traits().flight() != null
              && data.move().traits().flight().actions().run() != null) {
            source.click(coords, false, 0);
        } else if (phase.isMovement() && shift && data.move().active() && data.move().traits().flight() != null) {
            // A flight turns toward the hex at its route's end, a spheroid in atmosphere too, whose MegaMek Turn (and
            // so its Shift+click) is disabled though it turns free.
            source.moves().faceToward(coords, frame.scene().boardId());
        } else if (phase.isMovement() && modifiers == 0 && own && clicked != status.actorId()
              && data.move().active() && data.move().traits().flight() != null && !data.move().traits().entering()
              && !data.move().cancellable()) {
            // An idle flight has no ground planner. Select before the synthetic drag starts a path to the unit.
            select(frame, clicked);
        } else {
            // Deployment, the targeting display's phases (D1), non-planner movement and every other tool of the turn.
            if (unit != null && !own) { state.inspected = unit.id(); }
            source.hover(coords, modifiers);
            source.click(coords, false, modifiers);
            if (doubleClick && phase.isDeployment()) {
                source.deployAt(coords);
            }
        }
    }

    /** Select the acting unit through the phase command, focus an own unit outside the turn, or inspect. */
    void select(BoardSource.Frame frame, int unitId) {
        GpuBattleStatus.Snapshot status = frame == null ? GpuBattleStatus.Snapshot.EMPTY : frame.status();
        GpuBattleStatus.UnitStatus unit = GpuHudState.unit(status, unitId);
        if (unit == null) {
            return;
        }
        state.clearLance();
        if (state.playbackBusy()) {
            state.inspected = unitId;
            return;
        }
        if (unit.side() == GpuBattleStatus.Side.OWN && !status.myTurn()) {
            state.restoreSelection();
            state.inspected = Entity.NONE;
            state.pick(unitId);
            return;
        }
        if (GpuDeployment.unpickable(status, unit)) {
            return;
        }
        boolean ready = acts(status, unit);
        // Only a selection ends a cleared one; an inspected unit leaves it cleared. With the selection cleared the
        // presented status has no actor, so MegaMek selects even its current unit again, afresh.
        state.inspected = ready ? Entity.NONE : unitId;
        if (ready) {
            state.restoreSelection();
        }
        if (ready && unitId != status.actorId()) {
            if (status.phase().isFiring()) {
                source.fire().selectUnit(unitId);
            } else {
                source.selectUnit(unitId);
            }
        }
    }

    /**
     * Whether {@link #select} makes the unit the actor: an own unit that can act now in the local DEPLOYMENT, MOVEMENT,
     * FIRING, TARGETING, OFFBOARD or PHYSICAL turn. The unit menus offer "Select" for it and "Inspect" for any other.
     */
    static boolean acts(GpuBattleStatus.Snapshot status, GpuBattleStatus.UnitStatus unit) {
        GamePhase phase = status.phase();
        return status.myTurn() && unit.side() == GpuBattleStatus.Side.OWN && unit.canActNow()
              && (phase.isFiring() || phase.isMovement() || phase.isPhysical() || phase.isTargeting()
              || phase.isOffboard() || phase.isDeployment());
    }
}
