/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardTagProjection.hexPoint;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardTagProjection.stagePoint;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.TimeUtils;
import megamek.common.board.Coords;
import megamek.common.game.Game;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.logging.MMLogger;

/** The battle's walk-on edges and arrival notices, timed against the movement actually playing on this board. */
final class GpuBattleCues {
    private static final MMLogger LOGGER = MMLogger.create(GpuBattleCues.class);
    private static final long ARRIVAL_SETTLE_MILLIS = 300;
    /** How long an idle board waits for a move's replay before marking the unit where it stands anyway. */
    private static final long MOVE_REPLAY_WAIT = 1000;

    private final GpuPlaybackHistory history;
    private long generation;
    private final List<GpuArrivalCues.Arrival> notices = new ArrayList<>();
    private final Map<Integer, Long> offBoardSince = new HashMap<>();
    private final Map<Integer, Long> arrivalStarts = new HashMap<>();
    private static final long DRIVE_IN_MILLIS = 800;
    private final Map<Integer, Long> driveInStarts = new HashMap<>();
    private int walkOnShown = Entity.NONE;
    private final Set<Integer> knownUnits = new HashSet<>();

    /** The first position and facing of this movement phase, and whether the unit is done now. */
    private record MovementStart(Coords position, int facing, boolean done) { }

    private final Map<Integer, MovementStart> movementUnits = new HashMap<>();
    private final Map<Integer, GpuArrivalCues.Kind> unmarkedMoves = new HashMap<>();
    private final Map<Integer, Long> moveIdleSince = new HashMap<>();
    private final Set<Integer> moveReplayed = new HashSet<>();

    GpuBattleCues(GpuPlaybackHistory history) {
        this.history = history;
    }

    long materializeStart(int id) { return arrivalStarts.getOrDefault(id, 0L); }
    List<GpuArrivalCues.Arrival> notices() { return notices; }

    /** The local player's walk-on starts when the plan places the unit. Other arrivals use movement playback. */
    void trackDriveIns(GpuBattleStatus.Snapshot status, int placed) {
        if (!status.phase().isMovement()) {
            walkOnShown = Entity.NONE;
            driveInStarts.clear();
            return;
        }
        long now = TimeUtils.millis();
        driveInStarts.values().removeIf(start -> now - start > DRIVE_IN_MILLIS);
        if (placed != Entity.NONE && placed != walkOnShown) {
            driveInStarts.put(placed, now);
        } else if (placed == Entity.NONE && walkOnShown != Entity.NONE) {
            driveInStarts.remove(walkOnShown);
        }
        walkOnShown = placed;
    }

    boolean arriving() { return !driveInStarts.isEmpty() || !arrivalStarts.isEmpty(); }

    /** A walk-on starts in the neighbouring hex beyond the edge, with the same gait as a replayed walk. */
    UnitPlacement walkOn(BoardScene scene, BoardScene.Unit unit, UnitPlacement travel) {
        Long start = driveInStarts.get(unit.id());
        if (start == null || travel.motion() != null && travel.motion().isMoving()) { return travel; }
        float progress = MathUtils.clamp((TimeUtils.millis() - start) / (float) DRIVE_IN_MILLIS, 0, 1);
        float remaining = 1 - Interpolation.pow2Out.apply(progress);
        if (remaining <= 0) { return travel; }
        var at = unit.location();
        var beyond = GpuBoardSource.offBoardBehind(at.coords(), Math.round(at.facing()), coords -> scene.tile(coords) != null);
        if (beyond == null) { return travel; }
        var back = BoardGeometry.center(beyond, 0).sub(BoardGeometry.center(at.coords(), 0));
        travel.position().add(back.x * remaining, back.y * remaining, 0);
        float heading = MathUtils.atan2(-back.x, -back.y) * MathUtils.radiansToDegrees;
        var sample = new UnitMotion.Sample(true, EntityMovementType.MOVE_WALK, 1 - remaining,
              (1 - remaining) * back.len() / BoardGeometry.height(), 0, MathUtils.cosDeg(heading - travel.facing()),
              heading, 0, null);
        return new UnitPlacement(travel.position(), travel.facing(), sample, travel.motion(), travel.placement());
    }

    void track(long boardGeneration, GpuBattleStatus.Snapshot status, boolean busy) {
        boolean changed = generation != boardGeneration;
        generation = boardGeneration;
        if (changed || !status.phase().isDeployment()) {
            offBoardSince.clear();
            arrivalStarts.clear();
            knownUnits.clear();
        }
        if (changed || !status.phase().isMovement()) {
            walkOnShown = Entity.NONE;
            driveInStarts.clear();
            movementUnits.clear();
            unmarkedMoves.clear();
            moveIdleSince.clear();
            moveReplayed.clear();
        }
        if (changed || !status.phase().isMovement() && !status.phase().isDeployment()) { notices.clear(); }
        long now = TimeUtils.millis();
        notices.removeIf(notice -> now - notice.start() > GpuBattleView.ARRIVAL_NOTICE_MILLIS
              || !visible(GpuHudState.unit(status, notice.id())));
        if (status.phase().isDeployment()) { deployments(status, now); }
        if (status.phase().isMovement()) { moves(status, now, busy); }
    }

    /** Only a newly deployed unit materializes. Ignore a briefly missing position and an arrival still in progress. */
    private void deployments(GpuBattleStatus.Snapshot status, long now) {
        arrivalStarts.values().removeIf(start -> now - start > GpuUnitShader.Shown.MATERIALIZE_MILLIS);
        boolean primed = !knownUnits.isEmpty();
        for (GpuBattleStatus.UnitStatus listed : status.units()) {
            int id = listed.id();
            // Other players' units are listed only once they stand on the board.
            boolean appeared = knownUnits.add(id) && primed && listed.side() != GpuBattleStatus.Side.OWN;
            if (listed.position() == null) {
                offBoardSince.putIfAbsent(id, now);
                continue;
            }
            Long since = appeared ? Long.valueOf(0) : offBoardSince.remove(id);
            if (since == null || now - since < ARRIVAL_SETTLE_MILLIS || arrivalStarts.containsKey(id)) {
                continue;
            }
            arrivalStarts.put(id, now);
            LOGGER.debug("[GpuDeploy] {} ({}) materializes at {}", listed.name(), id, listed.position());
            if (visible(listed)) { notice(listed, now, GpuArrivalCues.Kind.DEPLOYED); }
        }
    }

    private static boolean visible(GpuBattleStatus.UnitStatus unit) {
        return unit != null && unit.side() != GpuBattleStatus.Side.OWN && !unit.sensorContact() && unit.position() != null;
    }

    private void notice(GpuBattleStatus.UnitStatus unit, long now, GpuArrivalCues.Kind kind) {
        notices.removeIf(notice -> notice.id() == unit.id());
        notices.add(new GpuArrivalCues.Arrival(unit.id(), unit.side(), unit.label().isEmpty() ? unit.name() : unit.label(),
              unit.position(), unit.boardId(), now, kind));
    }

    /** A hold shows immediately. A move or walk-on waits for its own replay, including the steps after entry. */
    private void moves(GpuBattleStatus.Snapshot status, long now, boolean busy) {
        boolean primed = !movementUnits.isEmpty();
        boolean walkOn = Game.rulesManager.getRulesGame().isWalkOnDeployment();
        for (GpuBattleStatus.UnitStatus listed : status.units()) {
            int id = listed.id();
            MovementStart start = movementUnits.get(id);
            if (start == null) {
                movementUnits.put(id, new MovementStart(listed.position(), listed.facing(), listed.done()));
                if (primed && walkOn && visible(listed)) {
                    unmarkedMoves.put(id, GpuArrivalCues.Kind.DEPLOYED);
                }
            } else if (start.done() != listed.done()) {
                movementUnits.put(id, new MovementStart(start.position(), start.facing(), listed.done()));
                if (listed.done() && visible(listed)) {
                    boolean held = listed.position().equals(start.position()) && listed.facing() == start.facing();
                    unmarkedMoves.putIfAbsent(id, held ? GpuArrivalCues.Kind.HELD : GpuArrivalCues.Kind.MOVED);
                }
            }
        }
        if (unmarkedMoves.isEmpty()) { return; }
        for (var iterator = unmarkedMoves.entrySet().iterator(); iterator.hasNext(); ) {
            var pending = iterator.next();
            int id = pending.getKey();
            var unit = GpuHudState.unit(status, id);
            if (visible(unit)) {
                if (history.isMoving(id)) {
                    moveReplayed.add(id);
                    continue;
                }
                // Once its own replay ends, mark it even though another unit may still be moving.
                if (pending.getValue() != GpuArrivalCues.Kind.HELD && !moveReplayed.contains(id)) {
                    if (busy) {
                        moveIdleSince.put(id, 0L);
                        continue;
                    }
                    long since = moveIdleSince.merge(id, now, (was, idle) -> was == 0 ? idle : was);
                    if (now - since < MOVE_REPLAY_WAIT) { continue; }
                }
                notice(unit, now, pending.getValue());
            }
            iterator.remove();
            moveIdleSince.remove(id);
            moveReplayed.remove(id);
        }
    }

    /** Project against the displayed terrain and camera. A point behind the camera still gives the edge direction. */
    void project(GpuHud hud, BoardScene scene, GpuBattleStatus.Snapshot status, BoardCamera board) {
        if (scene == null || status == null) {
            hud.arrivals(List.of());
            hud.incoming(List.of());
            return;
        }
        var camera = board.camera;
        float stage = hud.stage().getWidth() / camera.viewportWidth;
        List<GpuArrivalCues.Cue> arrivals = notices.isEmpty() ? List.of() : new ArrayList<>(notices.size());
        for (var arrival : notices) {
            if (arrival.boardId() == scene.boardId() && scene.tile(arrival.hex()) != null) {
                arrivals.add(new GpuArrivalCues.Cue(arrival, stagePoint(camera, stage, hexPoint(scene, arrival.hex()))));
            }
        }
        hud.arrivals(arrivals);
        var edges = status.phase().isLounge() ? List.<GpuIncomingCues.Edge>of()
              : GpuIncomingCues.edges(status, scene.width(), scene.height());
        if (edges.isEmpty()) {
            hud.incoming(List.of());
            return;
        }
        List<GpuIncomingCues.Cue> incoming = new ArrayList<>(edges.size());
        Coords middle = new Coords(scene.width() / 2, scene.height() / 2);
        Vector3 centre = new Vector3(BoardGeometry.centerX(middle), BoardGeometry.centerY(middle), 0);
        float step = Math.abs(BoardGeometry.centerX(new Coords(1, 0)) - BoardGeometry.centerX(new Coords(0, 0)));
        for (GpuIncomingCues.Edge edge : edges) {
            if (scene.tile(edge.hex()) == null) { continue; }
            // Just outside the board beyond the edge hex, so the plate does not cover the strip it marks.
            Vector3 hex = hexPoint(scene, edge.hex());
            Vector3 out = new Vector3(hex.x - centre.x, hex.y - centre.y, 0).nor().scl(step * 1.4f);
            incoming.add(new GpuIncomingCues.Cue(edge, stagePoint(camera, stage, hex.add(out))));
        }
        hud.incoming(incoming);
    }
}
