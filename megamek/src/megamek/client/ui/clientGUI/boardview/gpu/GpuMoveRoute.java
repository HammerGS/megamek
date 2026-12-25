/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardActionGeometry.ring;
import static megamek.client.ui.clientGUI.boardview.gpu.BoardOrderGeometry.disc;
import static megamek.client.ui.clientGUI.boardview.gpu.BoardOrderGeometry.rgb;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.common.units.Entity;
import org.megamek.render.math.Color;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** The board-space marks of an existing plan. A camera move only changes their projection. */
record GpuMoveRoute(List<Leg> legs, List<Pin> pins, BoardScene.Waypoint destination, Ghost ghost,
      Vector3 center, Arrow arrow, GpuMovePlan.Band band, int hexes, float strength) {
    static final float LIFT = .07f;
    static final float DASH_LENGTH = .24f;
    static final float DASH_PERIOD = .42f;
    static final float DASH_WIDTH = .04f;
    static final float JUMP_DOT = .05f;
    static final float STEP_DOT = .085f;

    record Stroke(Vector3 from, Vector3 to, float distance) { }

    record Leg(Vector3 from, Vector3 to, GpuMovePlan.Band band, boolean draped, float travelled, float length,
          List<Stroke> strokes) {
        boolean jump() { return band == GpuMovePlan.Band.JUMP; }
    }

    record Arrow(Vector3 tip, Vector3 left, Vector3 notch, Vector3 right) { }
    record Pin(BoardScene.Tile tile, Vector3 center) { }

    record Ghost(BoardScene.Unit mover, BoardScene.Waypoint arrival) {
        /** Keep the drawn pose and stack offset. Board facings turn clockwise about the hex centre. */
        void place(Matrix4 result, Matrix4 pose) {
            var from = mover.location();
            result.setToTranslation(BoardGeometry.centerX(arrival.coords()), BoardGeometry.centerY(arrival.coords()),
                  arrival.elevation() * BoardGeometry.level()).rotate(Vector3.Z, (from.facing() - arrival.facing()) * 60)
                  .translate(-BoardGeometry.centerX(from.coords()), -BoardGeometry.centerY(from.coords()),
                        -from.elevation() * BoardGeometry.level()).mul(pose);
        }
    }

    /** Ordinary previews fade over units; an attack goes to the target itself, without a ghost on top of it. */
    static GpuMoveRoute build(BoardScene scene, BoardSurface.Cache surfaces, GpuMovePlan.Snapshot move,
          BoardScene.Unit moving, int hoveredUnit) {
        return build(scene, surfaces, move, moving, hoveredUnit, null);
    }

    static GpuMoveRoute build(BoardScene scene, BoardSurface.Cache surfaces, GpuMovePlan.Snapshot move,
          BoardScene.Unit moving, int hoveredUnit, GpuFacingRing.Preview preview) {
        boolean plotted = !move.route().isEmpty();
        boolean attacking = move.attacks().shown() != null;
        if (!plotted && !attacking && move.traits().flight() == null && preview != null && preview.aiming()) {
            return null;
        }
        List<GpuMovePlan.Step> steps = plotted ? move.route()
              : attacking || hoveredUnit == Entity.NONE ? move.hover() : List.of();
        GpuFlight flight = move.traits().flight();
        boolean vector = flight != null && flight.vector();
        if (vector) {
            // Vector steps turn or thrust at the origin. The actual travel is expanded only at submission.
            var end = flight.space().end();
            if (flight.space().offBoard() || scene.tile(end) == null
                  || end.equals(moving.location().coords()) && move.facing() == moving.location().facing()) {
                return null;
            }
            plotted = true;
            steps = List.of(new GpuMovePlan.Step(end, scene.boardId(), moving.location().elevation(),
                  move.facing(), GpuMovePlan.Band.WALK, true));
        }
        if (steps.isEmpty() || scene.tile(moving.location().coords()) == null) { return null; }
        List<BoardScene.Waypoint> points = new ArrayList<>(List.of(moving.location()));
        List<GpuMovePlan.Band> bands = new ArrayList<>();
        for (GpuMovePlan.Step step : steps) {
            if (step.boardId() != scene.boardId()
                  || step.coords().equals(points.getLast().coords()) && step.level() == points.getLast().elevation()
                  || scene.tile(step.coords()) == null) {
                continue;
            }
            BoardScene.Waypoint point = new BoardScene.Waypoint(step.coords(), step.level(), step.facing());
            // A jump is a single arc, even though the phase display supplies every hex it crosses.
            if (step.band() == GpuMovePlan.Band.JUMP && !bands.isEmpty() && bands.getLast() == GpuMovePlan.Band.JUMP) {
                points.set(points.size() - 1, point);
            } else {
                points.add(point);
                bands.add(step.band());
            }
        }
        var end = steps.getLast();
        int facing = plotted && move.facing() >= 0 ? move.facing() : end.facing();
        boolean ring = preview != null && preview.actor() == moving.id() && preview.at().equals(end.coords());
        if (ring) {
            facing = preview.facing();
        }
        var destination = points.getLast();
        var ghost = plotted && !attacking && end.boardId() == scene.boardId() && scene.tile(end.coords()) != null
              && !(ring && end.coords().equals(moving.location().coords()) && end.level() == moving.location().elevation())
              ? new Ghost(moving, new BoardScene.Waypoint(end.coords(), end.level(), facing)) : null;
        float radius = BoardGeometry.width() / 2;
        List<Leg> legs = new ArrayList<>(bands.size());
        int hexes = 0;
        float travelled = 0;
        Vector3 previous = null;
        for (int i = 0; !bands.isEmpty() && i < points.size(); i++) {
            var point = points.get(i);
            Vector3 at = BoardGeometry.center(point.coords(), point.elevation());
            boolean ground = onGround(scene, point);
            if (ground) { on(scene, surfaces, scene.tile(point.coords()), at, LIFT); }
            else { at.z += LIFT * radius; }
            if (i > 0) {
                var before = points.get(i - 1);
                hexes += Math.max(before.coords().distance(point.coords()),
                      Math.round(Math.abs(before.elevation() - point.elevation())));
                var band = bands.get(i - 1);
                float length = previous.dst(at) / radius;
                boolean draped = ground && onGround(scene, before);
                List<Stroke> strokes = vector ? List.of()
                      : strokes(scene, surfaces, previous, at, band, draped, travelled, length);
                legs.add(new Leg(previous, at, band, draped, travelled, length, strokes));
                travelled += length;
            }
            previous = at;
        }
        List<Pin> pins = new ArrayList<>(move.pins().size());
        for (var pin : move.pins()) {
            var tile = scene.tile(pin.coords());
            if (tile != null && pin.boardId() == scene.boardId()) {
                var point = new BoardScene.Waypoint(pin.coords(), pin.level(), pin.facing());
                pins.add(new Pin(tile, markerCenter(scene, point)));
            }
        }
        Vector3 center = markerCenter(scene, destination);
        return new GpuMoveRoute(legs, pins, destination, ghost, center, ring ? null : heading(center, facing, radius, vector),
              bands.isEmpty() ? end.band() : bands.getLast(), hexes, plotted || attacking ? 1 : .5f);
    }

    private static List<Stroke> strokes(BoardScene scene, BoardSurface.Cache surfaces, Vector3 a, Vector3 b,
          GpuMovePlan.Band band, boolean draped, float travelled, float length) {
        List<Stroke> result = new ArrayList<>();
        if (band == GpuMovePlan.Band.JUMP) {
            for (int j = 1; j <= 14; j++) {
                float t = j / 15f;
                Vector3 dot = arc(a, b, t);
                result.add(new Stroke(dot, dot, travelled + t * length));
            }
        } else {
            for (float from = .12f; from < length - .1f; from += DASH_PERIOD) {
                float to = Math.min(from + DASH_LENGTH, length);
                result.add(new Stroke(above(scene, surfaces, a, b, from / length, draped),
                      above(scene, surfaces, a, b, to / length, draped), travelled + (from + to) / 2));
            }
        }
        return result;
    }

    private static Arrow heading(Vector3 anchor, int facing, float radius, boolean vector) {
        var center = new Vector3(anchor).add(0, 0, .09f * radius);
        float angle = facing * 60 * MathUtils.degreesToRadians;
        Vector3 ahead = new Vector3(MathUtils.sin(angle), MathUtils.cos(angle), 0).scl(radius);
        Vector3 across = new Vector3(ahead.y, -ahead.x, 0);
        if (vector) {
            return new Arrow(center.cpy().mulAdd(ahead, 1.08f),
                  center.cpy().mulAdd(ahead, .75f).mulAdd(across, .32f),
                  center.cpy().mulAdd(ahead, .86f),
                  center.cpy().mulAdd(ahead, .75f).mulAdd(across, -.32f));
        }
        return new Arrow(new Vector3(center).mulAdd(ahead, .9f),
              new Vector3(center).mulAdd(ahead, .55f).mulAdd(across, .24f),
              new Vector3(center).mulAdd(ahead, .65f),
              new Vector3(center).mulAdd(ahead, .55f).mulAdd(across, -.24f));
    }

    static boolean onGround(BoardScene scene, BoardScene.Waypoint point) {
        return point.elevation() == scene.tile(point.coords()).elevation();
    }

    private static Vector3 markerCenter(BoardScene scene, BoardScene.Waypoint point) {
        float z = onGround(scene, point) ? BoardTacticalGeometry.floatingZ(scene, point.coords())
              : point.elevation() * BoardGeometry.level() + BoardTacticalGeometry.HEX_PLANE_CLEARANCE;
        return BoardGeometry.center(point.coords(), 0).add(0, 0, z);
    }

    /** Ground routes follow relief. Building floors and underground steps keep their actual levels. */
    static Vector3 above(BoardScene scene, BoardSurface.Cache surfaces, Vector3 a, Vector3 b, float t, boolean draped) {
        Vector3 point = new Vector3(a).lerp(b, t);
        if (draped) {
            float ground = UnitLandingSupports.surface(scene, point.x, point.y, surfaces);
            if (Float.isFinite(ground)) { point.z = Math.max(point.z, ground + LIFT * (BoardGeometry.width() / 2)); }
        }
        return point;
    }

    static Vector3 arc(Vector3 a, Vector3 b, float t) {
        return new Vector3(a).lerp(b, t).add(0, 0, MathUtils.sin(MathUtils.PI * t) * 1.2f * (BoardGeometry.width() / 2));
    }

    /** Inside the hex, include the faces of its neighbours leaning over it. Outside, follow its own edge. */
    static Vector3 on(BoardScene scene, BoardSurface.Cache surfaces, BoardScene.Tile tile, Vector3 point, float dy) {
        float ground = tile.frozen() ? BoardGeometry.surfaceZ(tile)
              : BoardGeometry.contains(tile.coords(), point.x, point.y)
              ? UnitLandingSupports.surface(scene, point.x, point.y, surfaces)
              : surfaces.height(scene, tile, point.x, point.y);
        if (tile.liquid().present()) {
            ground = Math.max(ground, BoardGeometry.waterZ(tile));
        }
        point.z = ground + dy * (BoardGeometry.width() / 2);
        return point;
    }

    /** Both boards follow the same draped dashes, filled arrow, rings and pulse samples. */
    void draw(BoardScene scene, BoardSurface.Cache surfaces, GpuMovePlan.Snapshot move,
          Map<GpuMovePlan.Band, Integer> colors, BoardOrderGeometry orders, GpuRoutePulse pulse,
          GpuBoardMarks.Triangle sink, GpuBoardMarks.Triangle markers) {
        GpuFlight flight = move.traits().flight();
        boolean space = flight != null && flight.space() != null;
        boolean vector = space && flight.vector();
        if (ghost != null && !vector) {
            // The pulse runs to the ghost and keeps its rhythm while the plan stays the same.
            pulse.arrive(List.of(ghost.mover().id(), ghost.mover().location().coords(), move.route(), destination), hexes,
                  center, space ? GpuBoardMarks.MINT : rgb(colors.get(band)));
        }
        GpuMoveAttack attack = move.attacks().shown();
        Color attackColor = space ? GpuBoardMarks.MINT : attack == null ? null
              : new Color(attack.accent().r, attack.accent().g, attack.accent().b, 1);
        if (!legs.isEmpty()) {
            var lit = ghost != null && !vector ? pulse : null;
            for (var leg : legs) {
                Color color = attackColor == null ? alpha(rgb(colors.get(leg.band())), strength) : attackColor;
                if (lit != null) {
                    orders.trace(lit, leg.from(), leg.to(), leg.jump(), leg.draped(), leg.travelled(), leg.length(), color);
                }
                if (space) {
                    BoardActionGeometry.segment(sink, leg.from(), leg.to(), DASH_WIDTH, color);
                    if (vector && leg.length() > 2) {
                        Vector3 tick = leg.from().cpy().lerp(leg.to(), .55f);
                        Vector3 forward = leg.to().cpy().sub(leg.from()).nor().scl(BoardGeometry.width() / 2);
                        Vector3 side = new Vector3(-forward.y, forward.x, 0);
                        for (float width : new float[] { -.15f, .15f }) {
                            BoardActionGeometry.segment(sink, tick.cpy().mulAdd(forward, -.21f).mulAdd(side, width),
                                  tick, DASH_WIDTH, color);
                        }
                    }
                    continue;
                }
                for (var mark : leg.strokes()) {
                    if (leg.jump()) {
                        disc(sink, mark.from(), JUMP_DOT, 10, color);
                        if (lit != null) {
                            lit.mark(mark.from(), mark.to(), JUMP_DOT, mark.distance(), color);
                        }
                    } else {
                        orders.dash(sink, mark.from(), mark.to(), DASH_WIDTH, mark.distance(), color, lit);
                    }
                }
                if (lit != null) {
                    lit.mark(leg.to(), leg.to(), STEP_DOT, leg.travelled() + leg.length(), color);
                }
            }
            for (var leg : legs) {
                disc(sink, leg.to(), STEP_DOT, 16,
                      attackColor == null ? alpha(rgb(colors.get(leg.band())), strength) : attackColor);
            }
            ring(scene, surfaces, markers, scene.tile(destination.coords()), .05f, .02f, .02f,
                  attackColor == null ? alpha(rgb(colors.get(band)), strength) : attackColor, center.z);
        }
        if (attack == null && arrow != null) {
            Color white = alpha(Color.WHITE, legs.isEmpty() ? 1 : strength);
            markers.triangle(arrow.tip(), arrow.left(), arrow.notch(), white, white.a);
            markers.triangle(arrow.tip(), arrow.notch(), arrow.right(), white, white.a);
        }
        if (legs.isEmpty()) { return; }
        for (var pin : pins) {
            ring(scene, surfaces, markers, pin.tile(), .06f, .2f, .02f, alpha(Color.WHITE, .95f), pin.center().z);
        }
    }
}
