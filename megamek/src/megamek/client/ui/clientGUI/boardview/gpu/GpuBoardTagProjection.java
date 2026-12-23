/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.client.ui.Messages;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Stage;
import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/** Places hex labels in stage units (y up) against the board and camera used to draw the route. */
record GpuBoardTagProjection(BoardScene scene, Camera camera, float stage) {
    private static final float MIN_SPACING = 14;
    /** When a route runs almost vertically on screen, put its rolls on the right. */
    private static final float ROLL_SIDEWAYS = .2f;

    /**
     * A name the board shows beside a hex; a fire mission hex's also carries its number in the mission ({@code 0} for
     * none) in the bot's colour.
     */
    record HexTag(Coords hex, String text, int number, int rgb) {
        HexTag(Coords hex, String text) {
            this(hex, text, 0, 0);
        }
    }

    /** The fewest stage units between hex centres for the Damage overlay's numbers to stay readable. */
    private static final float DAMAGE_NUMBER_SPACING = 30;
    /** The fewest stage units between hex centres for the bot role marks' names. */
    private static final float BOT_TAG_SPACING = MIN_SPACING;

    /**
     * The board's tags on each hex the camera shows, where its centre lies in stage units (y up): the Damage overlay's
     * expected damage on each hex, none while the hexes are too small on the screen for a number each, and the names
     * of the selected bot lances' role marks beside their hexes.
     */
    static List<GpuBoardTags.Tag> boardTags(BoardScene scene, BoardCamera boardCamera, Stage view, float layoutScale,
          Map<Coords, Integer> numbers, List<HexTag> botTags) {
        if (scene == null || numbers.isEmpty() && botTags.isEmpty()) {
            return List.of();
        }
        Camera camera = boardCamera.camera;
        float stage = view.getWidth() / camera.viewportWidth;
        // hexPixels already uses HUD units. Only the projected framebuffer coordinates need the stage ratio.
        float hexPixels = UnitScreenScale.hexPixels(boardCamera.camera.zoom, layoutScale);
        if ((numbers.isEmpty() || hexPixels < DAMAGE_NUMBER_SPACING)
              && (botTags.isEmpty() || hexPixels < BOT_TAG_SPACING)) { return List.of(); }
        List<GpuBoardTags.Tag> shown = new ArrayList<>();
        var projection = new GpuBoardTagProjection(scene, camera, stage);
        if (hexPixels >= DAMAGE_NUMBER_SPACING) {
            for (Map.Entry<Coords, Integer> number : numbers.entrySet()) {
                Vector2 at = projection.onStage(view, number.getKey(), 0);
                if (at != null) {
                    shown.add(new GpuBoardTags.Tag(at, Integer.toString(number.getValue()), false));
                }
            }
        }
        if (hexPixels >= BOT_TAG_SPACING) {
            for (HexTag tag : botTags) {
                // beside the hex, clear of its ring
                Vector2 at = projection.onStage(view, tag.hex(), BoardGeometry.WIDTH / 2);
                if (at != null) {
                    shown.add(new GpuBoardTags.Tag(at, tag.text(), true, tag.number(), tag.rgb()));
                }
            }
        }
        return shown;
    }

    /**
     * Use the current plan and selection so a cleared route immediately loses its plates and hover card. The rolls are
     * amber. A carrier's transport plates (mint) and the hexes a unit can't stop in (coral) take the line's other side.
     */
    static List<GpuBoardTags.Tag> routeRolls(BoardScene scene, BoardSource.Frame frame, GpuHudState state,
          BoardCamera board, Stage view, float layoutScale) {
        var move = frame.panels().move();
        GpuFlight flight = move.traits().flight();
        var space = flight == null ? null : flight.space();
        boolean compare = space != null && (space.changed() || move.setsUpEntry() && space.vector());
        if (scene == null || frame.scene() == null || move.rolls().isEmpty() && !compare || !GpuMovePlan.drawsRoute(move)
              || state.turnLocked(frame.status())) {
            return List.of();
        }
        float stage = view.getWidth() / board.camera.viewportWidth;
        if (UnitScreenScale.hexPixels(board.camera.zoom, layoutScale) < MIN_SPACING) {
            return List.of();
        }
        var projection = new GpuBoardTagProjection(scene, board.camera, stage);
        List<Coords> line = projection.routeLine(move);
        List<GpuBoardTags.Tag> shown = new ArrayList<>();
        for (GpuMovePlan.Roll roll : move.rolls()) {
            if (roll.boardId() != scene.boardId()) { continue; }
            Vector2 at = projection.onStage(view, roll.coords(), 0);
            if (at != null) {
                Vector2 away = projection.awayFromLine(line, roll.coords(), at);
                // Across the line from the rolls, so both read at the route's end.
                if (roll.tone() != GpuMovePlan.Tone.ROLL) { away.scl(-1); }
                Color ink = switch (roll.tone()) {
                    case ROLL -> UiTheme.AMBER;
                    case GO -> UiTheme.MINT;
                    case BLOCKED -> UiTheme.CORAL;
                };
                shown.add(new GpuBoardTags.Tag(at, roll.text(), false, 0, 0, ink, away, roll));
            }
        }
        if (compare) {
            BoardScene.Unit unit = BoardActionGeometry.unit(scene, move.entityId());
            if (unit != null) {
                projection.vectorTags(view, space, unit.location().elevation(), move.facing(), shown);
            }
        }
        return shown;
    }

    /** Project the same offset as the white arrow, including after a camera rotation. */
    private void vectorTags(Stage view, GpuFlight.Space space, float level, int facing, List<GpuBoardTags.Tag> tags) {
        var plan = space.plan();
        float width = BoardGeometry.width() / camera.zoom * stage;
        if (plan.placing()) {
            if (!space.offBoard() && !space.end().equals(plan.origin())) {
                Vector2 end = stagePoint(camera, stage, BoardGeometry.center(space.end(), level));
                var guide = new GpuCardPlacement.Line(end.x, end.y, end.x, end.y, width * .55f);
                vectorTag(view, tags, end, new Vector2(1, 0), guide,
                      Messages.getString("SpaceFlight.arrival", space.end().getBoardNum(), GpuHudKit.facing(facing)),
                      UiTheme.MINT);
            }
            return;
        }
        var arrow = BoardFlightGeometry.thrustArrow(space, level);
        Vector2 from = stagePoint(camera, stage, arrow.from());
        Vector2 to = stagePoint(camera, stage, arrow.to());
        Vector2 out = new Vector2(to.y - from.y, from.x - to.x).nor();
        Vector2 base = stagePoint(camera, stage, BoardGeometry.center(plan.unpowered(), level));
        if (out.dot(new Vector2(from).sub(base)) < 0) {
            out.scl(-1);
        }
        var guide = new GpuCardPlacement.Line(from.x, from.y, to.x, to.y, Math.max(4, width * .055f));
        if (!plan.offBoard() && !plan.origin().equals(plan.unpowered())) {
            vectorTag(view, tags, from, out, guide,
                  Messages.getString("SpaceFlight.without", plan.unpowered().getBoardNum()), UiTheme.AMBER);
        }
        vectorTag(view, tags, new Vector2(from).add(to).scl(.5f), out, guide, plan.thrustLabel(), UiTheme.TEXT);
    }

    private static void vectorTag(Stage view, List<GpuBoardTags.Tag> tags, Vector2 at, Vector2 out,
          GpuCardPlacement.Line guide, String label, Color ink) {
        if (at.x >= 0 && at.y >= 0 && at.x <= view.getWidth() && at.y <= view.getHeight()) {
            tags.add(new GpuBoardTags.Tag(at, label, false, 0, 0, ink, out, null, guide));
        }
    }

    /** The hexes of the line on this board, starting with the moving unit. A turn stays on the same hex. */
    private List<Coords> routeLine(GpuMovePlan.Snapshot move) {
        if (move.route().isEmpty()) { return List.of(); }
        List<Coords> line = new ArrayList<>();
        scene.units().stream().filter(unit -> unit.id() == move.entityId()).findFirst()
              .ifPresent(unit -> line.add(unit.location().coords()));
        for (GpuMovePlan.Step step : move.route()) {
            if (step.boardId() == scene.boardId() && (line.isEmpty() || !line.getLast().equals(step.coords()))) {
                line.add(step.coords());
            }
        }
        return line;
    }

    /** Place the plate across the line through its neighbouring hexes, above the line or on its right. */
    private Vector2 awayFromLine(List<Coords> line, Coords hex, Vector2 at) {
        int index = line.indexOf(hex);
        Vector2 before = index > 0 ? stagePoint(camera, stage, hexPoint(scene, line.get(index - 1))) : null;
        Vector2 after = index >= 0 && index < line.size() - 1
              ? stagePoint(camera, stage, hexPoint(scene, line.get(index + 1))) : null;
        Vector2 along = new Vector2(after == null ? at : after).sub(before == null ? at : before);
        if (along.isZero(1)) {
            return new Vector2(1, 0);
        }
        Vector2 away = new Vector2(-along.y, along.x).nor();
        if (away.y < -ROLL_SIDEWAYS || (Math.abs(away.y) <= ROLL_SIDEWAYS && away.x < 0)) {
            away.scl(-1);
        }
        return away;
    }

    /** Null off the board, behind the camera or outside the stage. */
    private Vector2 onStage(Stage view, Coords coords, float east) {
        if (scene.tile(coords) == null) { return null; }
        Vector2 at = GpuNameplates.project(camera, hexPoint(scene, coords).add(east, 0, 0));
        if (at == null) { return null; }
        at.scl(stage);
        return at.x >= 0 && at.y >= 0 && at.x <= view.getWidth() && at.y <= view.getHeight() ? at : null;
    }

    /** The hex's centre on the plane of the hex annotations, in world units. */
    static Vector3 hexPoint(BoardScene scene, Coords coords) {
        return new Vector3(BoardGeometry.centerX(coords), BoardGeometry.centerY(coords),
              BoardTacticalGeometry.floatingZ(scene, coords));
    }

    /** A point behind the camera lies far out in its direction so offscreen headings remain meaningful. */
    static Vector2 stagePoint(Camera camera, float stage, Vector3 hex) {
        Vector2 at = GpuNameplates.project(camera, hex);
        if (at == null) {
            Vector3 toward = hex.sub(camera.position);
            Vector3 right = new Vector3(camera.direction).crs(camera.up).nor();
            at = new Vector2(toward.dot(right), toward.dot(camera.up)).nor().scl(1e5f)
                  .add(camera.viewportWidth / 2, camera.viewportHeight / 2);
        }
        return at.scl(stage);
    }
}
