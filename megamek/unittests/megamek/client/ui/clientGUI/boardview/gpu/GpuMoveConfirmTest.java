/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardActions.DONE_ID;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardActions.SKIP_ID;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Group;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The board's Move chip on a flat board under an isometric camera: the tag where a flight's owed hexes leave the map,
 * a VTOL's Go down and Go up, and Hold before a route, which commits a walked-on unit's entry.
 */
class GpuMoveConfirmTest {
    private static final Coords AT = new Coords(4, 7);
    private static final String GO_UP = MoveCommand.MOVE_RAISE_ELEVATION.getCmd();
    private static final String GO_DOWN = MoveCommand.MOVE_LOWER_ELEVATION.getCmd();
    private static final BoardScene BOARD = BoardScenes.scene(hex -> BoardScenes.tile(hex, 0, 0));

    /** The chip in the harness's window over a mocked source, the commands it ran and the camera that places it. */
    private static final class Chip {
        final GpuHudTestStage hud;
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuMovePlan moves = mock(GpuMovePlan.class);
        final BoardCamera camera = new BoardCamera();
        final GpuMoveConfirm confirm;
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuNameplates plates;
        final Group root;
        final List<String> ran = new ArrayList<>();

        Chip(GpuHudTestStage hud) {
            this.hud = hud;
            when(source.moves()).thenReturn(moves);
            plates = new GpuNameplates(hud.kit, source, state);
            confirm = new GpuMoveConfirm(hud.kit, source, state, camera, plates, new GpuDeployHeight(source));
            root = (Group) confirm.actor();
            hud.window.addActor(root);
            root.setBounds(0, 0, hud.width(), hud.height());
            camera.resize(hud.width(), hud.height());
            camera.setIsometric(true);
            camera.fit(BOARD);
        }

        /** A command of the movement display that records its id when the chip runs it. */
        BoardScene.Command command(String id, boolean enabled) {
            return new BoardScene.Command(id, id, "", enabled, false, List.of(), () -> ran.add(id));
        }

        /** One frame of the local movement turn: the unit stands at {@link #AT} and plans {@code move}. */
        void show(GpuMovePlan.Snapshot move, BoardScene.Command... commands) {
            show(move, GpuHud.HudView.EMPTY, commands);
        }

        GpuHud.Inputs show(GpuMovePlan.Snapshot move, GpuHud.HudView view, BoardScene.Command... commands) {
            BoardScene scene = new BoardScene(BOARD.boardId(), BOARD.width(), BOARD.height(), BOARD.tiles(),
                  List.of(new BoardScene.Unit(FIRST, -1, "Unit", new BoardScene.Waypoint(AT, 0, 0), null, false, null,
                        2, false)), List.of(), FIRST, "", List.of(commands));
            GpuBattleStatus.Snapshot status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, FIRST, 0,
                  GpuHudFixtures.with(GpuHudFixtures.unit(FIRST, Side.OWN, true, true), Map.of("position", AT)));
            GpuHudData panels = GpuHudFixtures.with(GpuHudData.EMPTY, Map.of("move", move, "phase",
                  new GpuBoardActions.PhaseInfo("", false, DONE_ID, SKIP_ID, "", List.of(), List.of())));
            var inputs = new GpuHud.Inputs(GpuHudFixtures.frame(status, panels, scene), view, null,
                  GpuHudFixtures.preferences(), GpuHud.Metrics.of(hud.width(), hud.height()), List.of());
            state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
            plates.update(inputs);
            confirm.update(inputs);
            hud.draw();
            return inputs;
        }

        <T extends Actor> T find(String name) {
            return root.findActor(name);
        }
    }

    @Test
    void vectorEntryKeepsEnterAtTheUnitThenLabelsTheChangeBesideTheDestination() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            var tags = new GpuBoardTags(hud.kit, "route-rolls", chip.confirm);
            for (Actor layer : List.of(chip.plates.actor(), tags.actor(), tags.card())) {
                hud.window.addActor(layer);
                layer.setBounds(0, 0, hud.width(), hud.height());
            }
            Coords coast = AT.translated(1, 4);
            record Example(Coords unpowered, Coords end, int facing, int thrustFacing, String drift,
                  List<String> labels) { }
            var entry = new Example(coast, coast, 1, -1, "4 NE", List.of("End 0906 · Facing NE"));
            var turn = new GpuFlight.Turn(true, 1, null, null);
            var change = new Example(coast, coast.translated(0), 0, 0, "1 N + 4 NE",
                  List.of("Without thrust · 0906", "1 thrust N"));
            var brake = new Example(AT.translated(0), AT, 3, 3, "Stationary",
                  List.of("Without thrust · 0507", "1 thrust S"));
            var start = new Example(AT, AT.translated(0).translated(1), 1, -1, "1 N + 1 NE", List.of("Thrust"));
            for (boolean tactical : List.of(true, false)) {
                chip.camera.setIsometric(!tactical);
                if (!tactical) {
                    chip.camera.orbit(35, 0);
                }
                chip.camera.center(BoardGeometry.center(AT, 0).lerp(BoardGeometry.center(coast, 0), .5f));
                chip.camera.camera.zoom = BoardGeometry.width() / (tactical ? 100 : 58);
                chip.camera.update();
                var origin = GpuNameplates.project(chip.camera.camera, BoardGeometry.center(AT, 0));
                var rect = new Rectangle(origin.x - 28, origin.y - (tactical ? 28 : 0), 56, 56);
                var view = new GpuHud.HudView(tactical, false, Map.of(FIRST, rect),
                      Map.of(FIRST, new Vector2(origin.x, rect.y + rect.height)), Map.of(), null, FIRST);
                for (var example : List.of(entry, change, brake, start)) {
                    boolean placing = example == entry;
                    Coords end = example.end();
                    var vector = new GpuFlight.VectorPlan(AT, example.unpowered(), false, placing, example.thrustFacing());
                    var space = new GpuFlight.Space(end, false, example.drift(), vector,
                          end.translated(example.facing()), false, null, null);
                    var flight = GpuHudFixtures.with(new GpuFlight(4, 4, 0, 0, 6, 9, 0),
                          Map.of("space", space, "turnLeft", turn, "turnRight", turn));
                    var traits = new GpuMovePlan.Traits(false, false, false, 0, false, flight, true, false, -1,
                          List.of(), false);
                    var move = GpuHudFixtures.with(GpuHudFixtures.move(true, List.of()),
                          Map.of("walkedOn", true, "facing", example.facing(), "traits", traits));
                    when(chip.source.walkOnEntry()).thenReturn(new GpuBoardSource.WalkOnEntry(FIRST, placing
                          ? GpuBoardSource.EntryStage.SETTING_UP : GpuBoardSource.EntryStage.ENTERED, true));
                    var inputs = chip.show(move, view, chip.command(DONE_ID, true), chip.command(SKIP_ID, false),
                          chip.command(MoveCommand.MOVE_TURN_LEFT.getCmd(), true));
                    var projected = GpuBoardTagProjection.routeRolls(inputs.frame().scene(), inputs.frame(), chip.state,
                          chip.camera, hud.stage, 1);
                    tags.tags(projected);
                    tags.update(inputs);
                    hud.draw();
                    var done = GpuHudTestStage.bounds(chip.find("move-confirm-done"));
                    var target = GpuNameplates.project(chip.camera.camera, BoardGeometry.center(placing ? AT : end, 0));
                    assertTrue(done.x < target.x && done.x + done.width > target.x);
                    if (!placing) {
                        var scene = inputs.frame().scene();
                        var route = GpuMoveRoute.build(scene, new BoardSurface.Cache(), move, scene.units().getFirst(), -1);
                        assertTrue(done.y > GpuNameplates.project(chip.camera.camera, route.arrow().tip()).y);
                    }
                    assertEquals(example.labels(), projected.stream().map(GpuBoardTags.Tag::text).toList());
                    var blocked = new ArrayList<>(List.of(done, rect,
                          GpuHudTestStage.bounds(chip.find("move-confirm-turn-left")),
                          GpuHudTestStage.bounds(chip.find("move-confirm-turn-right"))));
                    if (example == brake) {
                        var point = GpuNameplates.project(chip.camera.camera, BoardGeometry.center(example.unpowered(), 0));
                        assertFalse(done.contains(point.x, point.y));
                        blocked.add(new Rectangle(point.x - 10, point.y - 10, 20, 20));
                    }
                    for (Actor actor : ((Group) tags.actor()).getChildren()) {
                        if (!actor.isVisible()) {
                            continue;
                        }
                        var plate = GpuHudTestStage.bounds(actor);
                        assertFalse(projected.getFirst().guide().overlaps(plate));
                        assertTrue(blocked.stream().noneMatch(plate::overlaps), () -> plate + " overlaps " + blocked);
                        blocked.add(plate);
                    }
                }
            }
        });
    }

    @Test
    void movementChecksClearTheUnitAndTheGhostInBothViews() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            var tags = new GpuBoardTags(hud.kit, "route-rolls", chip.confirm);
            for (Actor layer : List.of(chip.plates.actor(), tags.actor(), tags.card())) {
                hud.window.addActor(layer);
                layer.setBounds(0, 0, hud.width(), hud.height());
            }
            Coords end = AT.translated(1, 4);
            var step = new GpuMovePlan.Step(end, BOARD.boardId(), 0, 0, GpuMovePlan.Band.WALK, false);
            var checks = List.of(new GpuMovePlan.Check("Piloting", List.of(), "5+"));
            for (boolean tactical : List.of(false, true)) {
                chip.camera.setIsometric(!tactical);
                chip.camera.center(BoardGeometry.center(AT, 0));
                chip.camera.camera.zoom = BoardGeometry.width() / 60;
                chip.camera.update();
                var origin = GpuNameplates.project(chip.camera.camera, BoardGeometry.center(AT, 0));
                float offset = tactical ? 20 : 0;
                var rect = new Rectangle(origin.x - 20, origin.y - offset, 40, 40);
                var head = new Vector2(origin.x, rect.y + rect.height);
                var view = new GpuHud.HudView(tactical, false, Map.of(FIRST, rect), Map.of(FIRST, head), Map.of(),
                      null, FIRST);
                for (boolean aero : List.of(false, true)) {
                    var start = new GpuMovePlan.Roll(AT, BOARD.boardId(), aero ? "Structural damage 5+" : "PSR 5+",
                          "Piloting", checks);
                    var finish = new GpuMovePlan.Roll(end, BOARD.boardId(), aero ? "Control 5+" : "PSR 5+",
                          "Piloting", checks);
                    var move = GpuHudFixtures.with(aero ? flight(null) : GpuHudFixtures.move(true, List.of(step)),
                          Map.of("route", List.of(step), "destination", end, "rolls", List.of(start, finish)));
                    var inputs = chip.show(move, view, chip.command(DONE_ID, true));
                    tags.tags(GpuBoardTagProjection.routeRolls(inputs.frame().scene(), inputs.frame(), chip.state,
                          chip.camera, hud.stage, 1));
                    tags.update(inputs);
                    hud.draw();
                    var plates = ((Group) tags.actor()).getChildren();
                    assertEquals(2, plates.size());
                    var first = GpuHudTestStage.bounds(plates.getFirst());
                    var last = GpuHudTestStage.bounds(plates.getLast());
                    assertBelowHex(chip, AT, first);
                    assertBelowHex(chip, end, last);
                    assertFalse(first.overlaps(rect));
                    assertFalse(last.overlaps(GpuHudTestStage.bounds(chip.find("move-confirm-done"))));
                    var names = new ArrayList<Rectangle>();
                    chip.plates.addBounds(names, 1);
                    assertFalse(names.isEmpty());
                    assertTrue(names.stream().noneMatch(first::overlaps));
                    hud.move(plates.getLast());
                    tags.update(inputs);
                    var card = ((Group) tags.card()).getChildren().getFirst();
                    assertTrue(card.isVisible());
                    assertTrue(card.getY() + card.getHeight() < last.y);

                    // An intermediate check's preferred side of the line is already occupied by the unit label.
                    var name = names.getFirst();
                    var beside = new Vector2(name.x + name.width, name.y + name.height / 2);
                    var middle = GpuHudFixtures.with(finish, Map.of("coords", AT.translated(1)));
                    tags.tags(List.of(new GpuBoardTags.Tag(beside, middle.text(), false, 0, 0,
                          UiTheme.AMBER, new Vector2(-1, 0), middle)));
                    tags.update(inputs);
                    var shifted = GpuHudTestStage.bounds(plates.getFirst());
                    assertTrue(shifted.x > beside.x);
                    assertFalse(shifted.overlaps(name));
                }
            }
        });
    }

    private static void assertBelowHex(Chip chip, Coords hex, Rectangle plate) {
        for (int i = 0; i < 6; i++) {
            var corner = GpuNameplates.project(chip.camera.camera, BoardGeometry.corner(hex, 0, i));
            assertTrue(plate.y + plate.height <= corner.y - GpuBoardTags.CLEAR + .5f,
                  () -> plate + " crosses the footprint at " + corner);
        }
    }

    @Test
    void acceleratingInPlaceKeepsBothChecksBelowTheSelectedHexAsTheCameraTurnsAndZooms() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            var tags = new GpuBoardTags(hud.kit, "route-rolls", chip.confirm);
            hud.window.addActor(tags.actor());
            tags.actor().setBounds(0, 0, hud.width(), hud.height());
            var step = new GpuMovePlan.Step(AT, BOARD.boardId(), 0, 0, GpuMovePlan.Band.WALK, false);
            var checks = List.of(new GpuMovePlan.Check("Structural damage", List.of(), "7+"),
                  new GpuMovePlan.Check("Thrust", List.of(), "5+"));
            var start = new GpuMovePlan.Roll(AT, BOARD.boardId(), "Structural damage 7+\nControl roll 5+ (End Phase)",
                  "Control", checks);
            var move = GpuHudFixtures.with(flight(null), Map.of("route", List.of(step), "destination", AT,
                  "rolls", List.of(start)));
            for (int width : List.of(175, 580)) {
                chip.camera.orbit(35, 0);
                chip.camera.center(BoardGeometry.center(AT, 0));
                chip.camera.camera.zoom = BoardGeometry.width() / width;
                chip.camera.update();
                var point = GpuNameplates.project(chip.camera.camera, BoardGeometry.center(AT, 0));
                var rect = new Rectangle(point.x - 30, point.y, 60, 60);
                var view = new GpuHud.HudView(false, false, Map.of(FIRST, rect),
                      Map.of(FIRST, new Vector2(point.x, point.y + rect.height)), Map.of(), null, FIRST);
                var inputs = chip.show(move, view, chip.command(DONE_ID, false));
                tags.tags(GpuBoardTagProjection.routeRolls(inputs.frame().scene(), inputs.frame(), chip.state,
                      chip.camera, hud.stage, 1));
                tags.update(inputs);
                hud.draw();
                var plate = GpuHudTestStage.bounds(((Group) tags.actor()).getChildren().getFirst());
                assertBelowHex(chip, AT, plate);
                assertTrue(plate.y > 0);
                assertEquals(point.x, plate.x + plate.width / 2, 1);
            }
        });
    }

    /**
     * A fighter that flies 2 of its owed hexes: an amber tag over the hex where the rest leave the map says it flies
     * off with them unused; a flight that ends on the map has none.
     */
    @Test
    void aFlightLeavingTheMapIsTaggedOverTheHexItLeavesFrom() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            Coords from = new Coords(4, 0);
            chip.show(flight(new GpuFlight.Exit(GpuFlight.Edge.NORTH, from, 18)));
            Actor tag = chip.find("move-confirm-fly-off");
            assertTrue(UiTestStage.shown(tag));
            assertEquals(List.of("FLIES OFF \u00B7 18 HEXES UNUSED"), UiTestStage.texts(tag));
            Rectangle box = GpuHudTestStage.bounds(tag.getParent());
            Vector2 hex = GpuNameplates.project(chip.camera.camera, BoardGeometry.center(from, 0));
            assertEquals(hex.x, box.x + box.width / 2, 1.5f, "centred over the hex it leaves from");
            assertTrue(box.y > hex.y, "above it");

            chip.show(flight(null));
            assertFalse(UiTestStage.shown(tag));
        });
    }

    /** A VTOL's chip leads with its elevation, and its ends run MegaMek's Go down and Go up while enabled. */
    @Test
    void aVtolsChipEndsChangeItsElevation() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            GpuMovePlan.Snapshot vtol = GpuHudFixtures.with(GpuHudFixtures.move(true, List.of(
                  new GpuMovePlan.Step(new Coords(4, 4), BOARD.boardId(), 4, 0, GpuMovePlan.Band.WALK, false))),
                  Map.of("traits", new GpuMovePlan.Traits(true, false, true, 4, false)));
            chip.show(vtol, chip.command(DONE_ID, true), chip.command(GO_UP, true), chip.command(GO_DOWN, false));
            assertTrue(UiTestStage.texts(chip.find("move-confirm-stats")).getFirst().startsWith("ELEV 4 \u00B7 "),
                  () -> "the elevation leads the second line: " + UiTestStage.texts(chip.find("move-confirm-stats")));
            UiButton down = chip.find("move-confirm-height-down");
            assertTrue(UiTestStage.shown(down) && down.isDisabled());
            hud.click(down);
            hud.click(chip.find("move-confirm-height-up"));
            chip.show(vtol, chip.command(DONE_ID, true), chip.command(GO_UP, true), chip.command(GO_DOWN, true));
            hud.click(down);
            assertEquals(List.of(GO_UP, GO_DOWN), chip.ran);
        });
    }

    /**
     * Before a route the chip on the unit holds it with MegaMek's Skip; a walked-on unit, whose Skip is off, holds
     * with Done, which commits its entry, and its ✕ takes the walk-on back.
     */
    @Test
    void holdSkipsButCommitsAWalkedOnUnitsEntry() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            GpuMovePlan.Snapshot unmoved = GpuHudFixtures.move(true, List.of());
            chip.show(unmoved, chip.command(SKIP_ID, true), chip.command(DONE_ID, true));
            UiButton hold = chip.find("move-confirm-done");
            assertEquals("HOLD", hold.getText().toString());
            assertFalse(UiTestStage.shown(chip.find("move-confirm-clear")), "nothing to take back");
            hud.click(hold);

            chip.show(GpuHudFixtures.with(unmoved, Map.of("walkedOn", true)), chip.command(SKIP_ID, false),
                  chip.command(DONE_ID, true));
            hud.click(hold);
            assertEquals(List.of(SKIP_ID, DONE_ID), chip.ran);
            hud.click(chip.find("move-confirm-clear"));
            verify(chip.moves).clearOrWithdraw();
        });
    }

    /** A fighter at {@link #AT} that flew 2 hexes north, whose owed hexes leave the map at {@code exit} (null: not). */
    private static GpuMovePlan.Snapshot flight(GpuFlight.Exit exit) {
        GpuFlight flight = new GpuFlight(3, 3, 0, 0, 5, 8, 46, 16, 2, GpuFlight.Turn.NONE, GpuFlight.Turn.NONE,
              List.of(), exit, List.of(), -1, -1);
        List<GpuMovePlan.Step> route = List.of(
              new GpuMovePlan.Step(AT.translated(0), BOARD.boardId(), 0, 0, GpuMovePlan.Band.WALK, true),
              new GpuMovePlan.Step(AT.translated(0, 2), BOARD.boardId(), 0, 0, GpuMovePlan.Band.WALK, true));
        return GpuHudFixtures.with(GpuHudFixtures.move(true, route), Map.of("traits",
              new GpuMovePlan.Traits(false, false, true, 5, false, flight)));
    }
}
