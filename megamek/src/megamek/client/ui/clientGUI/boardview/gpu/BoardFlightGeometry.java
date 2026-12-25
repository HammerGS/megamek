/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardActionGeometry.*;
import static megamek.client.ui.clientGUI.boardview.gpu.BoardOrderGeometry.disc;
import static megamek.client.ui.clientGUI.boardview.gpu.BoardOrderGeometry.point;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.MINT;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuMoveRoute.onGround;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.Triangle;
import megamek.common.board.Coords;
import megamek.common.enums.MoveStepType;
import org.megamek.render.math.Color;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/**
 * What a flight's plan marks beyond its route, shared by both board views: the hexes its velocity still owes, or the
 * ground a previewed or planned landing takes. Distances are in hex radii.
 */
final class BoardFlightGeometry {
    /** A flight's thrust turns and its way off the map: the HUD's amber. */
    static final Color AMBER = new Color(1, .72f, .30f, 1);

    private BoardFlightGeometry() { }

    record Projection(Coords hex, Vector3 ground, Vector3 air) { }

    /** Project only movement the board draws, never the movement envelope or a guessed continuation for a VTOL. */
    static List<Projection> track(BoardScene scene, BoardSurface.Cache surfaces, GpuMovePlan.Snapshot move,
          BoardScene.Unit moving, GpuMoveRoute drawn) {
        GpuFlight flight = move.traits().flight();
        if (flight != null && (flight.scale() <= 1 || flight.space() != null || flight.actions().run() != null
              || flight.actions().landing().shown() != null)) {
            return List.of();
        }
        if (flight == null && (drawn == null || !move.traits().elevates())) { return List.of(); }

        // Turns and changes of elevation can repeat a hex. Keep one marker, at the last height there.
        var levels = new LinkedHashMap<Coords, Float>();
        if (drawn != null) {
            for (var step : move.route().isEmpty() ? move.hover() : move.route()) {
                if (step.boardId() != scene.boardId()) { continue; }
                if (step.airborne() && step.band() != GpuMovePlan.Band.JUMP) {
                    levels.put(step.coords(), step.level());
                } else {
                    levels.remove(step.coords());
                }
            }
        }
        if (flight != null) {
            var from = origin(scene, moving, move.route());
            if (scene.tile(from.coords()) != null) {
                for (var hex : flight.owed()) {
                    if (hex.boardId() != scene.boardId() || scene.tile(hex.coords()) == null) { break; }
                    levels.put(hex.coords(), from.elevation());
                }
            }
        }
        levels.remove(moving.location().coords());
        List<Projection> track = new ArrayList<>();
        levels.forEach((hex, level) -> {
            var tile = scene.tile(hex);
            if (tile == null || level <= tile.elevation()) { return; }
            var ground = GpuMoveRoute.on(scene, surfaces, tile, BoardGeometry.center(hex, 0), GpuMoveRoute.LIFT);
            var air = BoardGeometry.center(hex, level).add(0, 0, GpuMoveRoute.LIFT * BoardGeometry.width() / 2);
            if (air.z > ground.z) { track.add(new Projection(hex, ground, air)); }
        });
        return track;
    }

    /** Neutral hollow pips are references, not turn gates or legal destination outlines. */
    static void guide(BoardScene scene, BoardSurface.Cache surfaces, List<Projection> track, Coords hover,
          Camera camera, Triangle sink) {
        float radius = BoardGeometry.width() / 2;
        for (var point : track) {
            var lower = BoardCamera.project(camera, point.ground());
            var upper = BoardCamera.project(camera, point.air());
            if (lower == null || upper == null) { continue; }
            float pixel = BoardCamera.worldUnitsPerPixel(camera, point.ground()) / radius;
            // Fade as the two positions coincide, including in perspective away from the orbit pivot.
            float opacity = Math.clamp((lower.dst(upper) * pixel - .12f) / .45f, 0f, 1f);
            if (opacity == 0) { continue; }
            var tile = scene.tile(point.hex());
            float width = Math.clamp(1.6f * pixel, .028f, .09f);
            if (point.hex().equals(hover)) {
                Color white = alpha(Color.WHITE, .95f * opacity);
                segment(sink, point.ground(), point.air(), width * .45f, alpha(Color.WHITE, .7f * opacity));
                ring(scene, surfaces, sink, tile, width, .72f, 0, white, point.air().z);
                disc(sink, point.ground(), .09f, 12, white);
            } else {
                ring(scene, surfaces, sink, tile, width * 2, .81f - width / 2, 0,
                      alpha(Color.BLACK, .42f * opacity), point.ground().z);
                ring(scene, surfaces, sink, tile, width, .81f, 0,
                      alpha(Color.WHITE, .72f * opacity), point.ground().z);
            }
        }
    }

    /** Nothing without a flight. {@code markers} take what lies over the line in {@code sink}. */
    static void draw(BoardScene scene, BoardSurface.Cache surfaces, GpuMovePlan.Snapshot move, boolean tactical,
          Triangle sink, Triangle markers) {
        GpuFlight flight = move.traits().flight();
        BoardScene.Unit moving = flight != null && GpuMovePlan.drawsRoute(move) ? unit(scene, move.entityId()) : null;
        if (moving == null) { return; }
        GpuFlightActions.Landing landing = flight.actions().landing();
        MoveStepType shown = landing.shown();
        GpuGroundRun.View run = flight.actions().run();
        if (run != null && run.preview().boardId() == scene.boardId()) {
            for (Coords cell : run.preview().hexes()) {
                if (scene.tile(cell) != null) {
                    outline(scene, surfaces, markers, Set.of(cell), tactical ? .05f : .07f, false,
                          alpha(AMBER, run.pinned() ? 1f : .8f));
                }
            }
            for (Coords cell : run.exposed()) {
                if (scene.tile(cell) != null) {
                    outline(scene, surfaces, markers, Set.of(cell), tactical ? .06f : .09f, false, GpuBoardMarks.CORAL);
                }
            }
        } else if (flight.vector()) {
            GpuFlight.Space space = flight.space();
            float level = moving.location().elevation();
            if (space.changed()) {
                comparison(scene, surfaces, space, level, sink, markers);
            }
            if (space.offBoard()) {
                Vector3 from = vectorPoint(moving.location().coords(), level);
                Vector3 end = vectorPoint(space.end(), level);
                dashed(sink, from, end, GpuBoardMarks.CORAL);
            }
        } else if (shown != null) {
            strip(scene, surfaces, markers, landing.approach(shown == MoveStepType.VERTICAL_LAND), tactical);
        } else {
            owed(scene, surfaces, sink, markers, moving, move.route(), flight, tactical);
        }
    }

    private static Vector3 vectorPoint(Coords hex, float level) {
        return BoardGeometry.center(hex, level).add(0, 0, BoardTacticalGeometry.HEX_PLANE_CLEARANCE);
    }

    /** Keep the net change parallel to its actual direction but outside both endpoint hexes. */
    record ThrustArrow(Vector3 from, Vector3 to, Vector3 offset) { }

    static ThrustArrow thrustArrow(GpuFlight.Space space, float level) {
        var plan = space.plan();
        Vector3 start = vectorPoint(plan.origin(), level);
        Vector3 from = vectorPoint(plan.unpowered(), level);
        Vector3 to = vectorPoint(space.end(), level);
        Vector3 offset = new Vector3(to.y - from.y, from.x - to.x, 0).nor().scl(BoardGeometry.width() * .61f);
        if (offset.dot(start.sub(from)) > 0) {
            offset.scl(-1);
        }
        return new ThrustArrow(from.add(offset), to.add(offset), offset);
    }

    private static void comparison(BoardScene scene, BoardSurface.Cache surfaces, GpuFlight.Space space, float level,
          Triangle sink, Triangle markers) {
        var plan = space.plan();
        var arrow = thrustArrow(space, level);
        if (!plan.origin().equals(plan.unpowered())) {
            Vector3 start = vectorPoint(plan.origin(), level);
            Vector3 coast = vectorPoint(plan.unpowered(), level);
            // Separate coincident tracks when accelerating or braking along the existing drift.
            if (Math.abs(arrow.offset().dot(coast.cpy().sub(start).nor())) < .001f) {
                start.mulAdd(arrow.offset(), -.12f);
                coast.mulAdd(arrow.offset(), -.12f);
            }
            dashed(sink, start, coast, AMBER);
            outline(scene, surfaces, markers, Set.of(plan.unpowered()), .027f, true, AMBER);
        }
        float radius = BoardGeometry.width() / 2;
        Vector3 direction = arrow.to().cpy().sub(arrow.from()).nor();
        Vector3 base = arrow.to().cpy().mulAdd(direction, -.24f * radius);
        segment(markers, arrow.from(), base, .023f, Color.WHITE);
        markers.triangle(arrow.to(), base.cpy().mulAdd(arrow.offset(), .095f),
              base.cpy().mulAdd(arrow.offset(), -.095f), Color.WHITE, 1);
    }

    private static void dashed(Triangle sink, Vector3 from, Vector3 end, Color color) {
        float length = from.dst(end) / (BoardGeometry.width() / 2);
        for (float d = 0; d < length; d += .44f) {
            segment(sink, from.cpy().lerp(end, d / length), from.cpy().lerp(end, Math.min(1, (d + .27f) / length)),
                  .029f, color);
        }
    }

    /**
     * Preview the runway or vertical landing pad instead of the owed hexes. Mark the first obstruction separately.
     */
    private static void strip(BoardScene scene, BoardSurface.Cache surfaces, Triangle markers,
          GpuFlightActions.Approach approach, boolean tactical) {
        Set<Coords> hexes = new HashSet<>();
        for (Coords coords : approach.hexes()) {
            if (scene.tile(coords) != null) {
                hexes.add(coords);
            }
        }
        if (!hexes.isEmpty()) {
            boolean clear = approach.able();
            outline(scene, surfaces, markers, hexes, tactical ? .03f : .05f, false,
                  alpha(clear ? MINT : AMBER, clear ? .9f : .65f));
            if (!clear && approach.blocked() != null && hexes.contains(approach.blocked())) {
                outline(scene, surfaces, markers, Set.of(approach.blocked()), tactical ? .05f : .08f, false,
                      GpuBoardMarks.CORAL);
            }
        }
    }

    private static BoardScene.Waypoint origin(BoardScene scene, BoardScene.Unit moving, List<GpuMovePlan.Step> route) {
        return route.isEmpty() || route.getLast().boardId() != scene.boardId()
              ? moving.location()
              : new BoardScene.Waypoint(route.getLast().coords(), route.getLast().level(), route.getLast().facing());
    }

    /**
     * A flight's owed hexes: the hexes straight ahead its velocity still carries it, from the route's end (or the
     * unit) at its level. Hexes where it may not turn yet are a dotted line; where it may turn every hex, a thin solid
     * line, amber for turns paid in thrust. A gate (stubs toward the left and right turns) marks the first hex it may
     * turn and each free turn, mint; where the line leaves the map an amber head points off it.
     */
    private static void owed(BoardScene scene, BoardSurface.Cache surfaces, Triangle sink, Triangle markers,
          BoardScene.Unit moving, List<GpuMovePlan.Step> route, GpuFlight flight, boolean tactical) {
        BoardScene.Waypoint from = origin(scene, moving, route);
        if (scene.tile(from.coords()) == null) {
            return;
        }
        List<BoardScene.Waypoint> points = new ArrayList<>(List.of(from));
        List<GpuFlight.Mark> marks = new ArrayList<>(List.of(flight.turnLeft().free() || flight.turnRight().free()
              ? GpuFlight.Mark.FREE
              : flight.turnLeft().able() || flight.turnRight().able() ? GpuFlight.Mark.THRUST : GpuFlight.Mark.NONE));
        for (GpuFlight.Owed hex : flight.owed()) {
            if (hex.boardId() != scene.boardId() || scene.tile(hex.coords()) == null) {
                break;
            }
            points.add(new BoardScene.Waypoint(hex.coords(), from.elevation(), hex.facing()));
            marks.add(hex.mark());
        }
        float radius = BoardGeometry.width() / 2;
        List<Vector3> at = new ArrayList<>();
        for (BoardScene.Waypoint point : points) {
            Vector3 center = BoardGeometry.center(point.coords(), point.elevation());
            at.add(tactical || onGround(scene, point)
                  ? GpuMoveRoute.on(scene, surfaces, scene.tile(point.coords()), center, GpuMoveRoute.LIFT)
                  : center.add(0, 0, GpuMoveRoute.LIFT * radius));
        }
        Color dot = alpha(Color.WHITE, .6f);
        float dotSize = tactical ? 1.5f * PIXEL : .035f;
        float gap = tactical ? 9 * PIXEL : .3f;
        float line = tactical ? PIXEL : .018f;
        boolean gated = marks.getFirst() != GpuFlight.Mark.NONE;
        for (int i = 1; i < at.size(); i++) {
            Vector3 a = at.get(i - 1);
            Vector3 b = at.get(i);
            if (flight.space() != null) {
                dashed(sink, a, b, AMBER);
                outline(scene, surfaces, markers, Set.of(points.get(i).coords()), .02f, true, alpha(AMBER, .8f));
                continue;
            }
            float length = a.dst(b) / radius;
            boolean draped = tactical || onGround(scene, points.get(i - 1)) && onGround(scene, points.get(i));
            GpuFlight.Mark mark = marks.get(i);
            float start = i == 1 ? .2f : 0;
            if (mark == GpuFlight.Mark.NONE || marks.get(i - 1) == GpuFlight.Mark.NONE) {
                for (float d = start; d < length; d += gap) {
                    disc(sink, GpuMoveRoute.above(scene, surfaces, a, b, d / length, draped), dotSize, 8, dot);
                }
            } else {
                Color color = alpha(mark == GpuFlight.Mark.FREE && marks.get(i - 1) == GpuFlight.Mark.FREE
                      ? MINT : AMBER, .8f);
                Vector3 previous = GpuMoveRoute.above(scene, surfaces, a, b, start / length, draped);
                for (float d = start + gap; ; d += gap) {
                    Vector3 next = GpuMoveRoute.above(scene, surfaces, a, b, Math.min(d, length) / length, draped);
                    segment(sink, previous, next, line, color);
                    previous = next;
                    if (d >= length) {
                        break;
                    }
                }
            }
            if (mark != GpuFlight.Mark.NONE && (!gated || mark == GpuFlight.Mark.FREE)) {
                gated = true;
                gate(markers, b, points.get(i).facing(), mark == GpuFlight.Mark.FREE ? MINT : AMBER, tactical);
            }
        }
        GpuFlight.Exit exit = flight.exit();
        if (exit != null && exit.from().equals(points.getLast().coords())) {
            Vector3 center = at.getLast();
            float angle = points.getLast().facing() * 60 * MathUtils.degreesToRadians;
            Vector3 ahead = new Vector3(MathUtils.sin(angle), MathUtils.cos(angle), 0).scl(radius);
            Vector3 across = new Vector3(ahead.y, -ahead.x, 0);
            markers.triangle(point(center, ahead, 1.05f, across, 0), point(center, ahead, .6f, across, .26f),
                  point(center, ahead, .6f, across, -.26f), AMBER, AMBER.a);
        }
    }

    /**
     * A turn gate at {@code center}: two short stubs from the hex toward the hexes a left and a right turn would face
     * from {@code facing}, where a flight may turn.
     */
    private static void gate(Triangle sink, Vector3 center, float facing, Color color, boolean tactical) {
        float width = tactical ? 2 * PIXEL : .045f;
        for (int side : new int[] { 1, -1 }) {
            float angle = (facing + side) * 60 * MathUtils.degreesToRadians;
            Vector3 toward = new Vector3(MathUtils.sin(angle), MathUtils.cos(angle), 0).scl(BoardGeometry.width() / 2);
            segment(sink, new Vector3(center).mulAdd(toward, .16f), new Vector3(center).mulAdd(toward, .62f), width,
                  color);
        }
        disc(sink, center, tactical ? 3 * PIXEL : .085f, 12, color);
    }
}
