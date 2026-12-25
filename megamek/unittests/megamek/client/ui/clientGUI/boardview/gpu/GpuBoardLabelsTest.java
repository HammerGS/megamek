/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.ATLAS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.client.ui.clientGUI.boardview.gpu.GpuFirePreview.Contact;
import megamek.client.ui.clientGUI.boardview.gpu.GpuFirePreview.Side;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.ChangeListener;
import megamek.client.ui.widgets.Group;
import megamek.common.ResolvedAttack;
import megamek.common.ResolvedAttack.Impact;
import megamek.common.actions.AirGroundAttack;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The board labels at the unit rectangles and heads the tests give them: the waypoint numbers on the plan's pins, the
 * fire preview's guides and TN badges, the orders' badges and traces, and the playback pop-ups; and how a line between
 * two units is trimmed.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
class GpuBoardLabelsTest {
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final int BATTLEMASTER = 8;
    private static final int ENEMY_LOCUST = 10;
    private static final String OUT_OF_ARC = Messages.getString("WeaponAttackAction.OutOfArc");

    /** The test body, with the labels it receives. */
    private interface Body {
        void run(Labels labels) throws Exception;
    }

    /** A line of the strokes layer, a guide or a trace, from its start to its end. */
    private record Line(Vector2 from, Vector2 to) { }

    /**
     * The labels as the HUD stacks them (the strokes, the nameplates the badges stand on, then the labels), filling the
     * harness's window, with the HUD state and the contacts panel they read and the camera that places their hexes.
     */
    private static final class Labels {
        final GpuHudTestStage hud;
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuBattleStatus.Snapshot status = GpuHudFixtures.status();
        final BoardCamera camera = new BoardCamera();
        final GpuContactsPanel contacts;
        final GpuNameplates plates;
        final GpuBoardLabels boardLabels;
        final Group root;
        /** The reports of the frames shown, where a pop-up finds its attack's entry. */
        GpuReportLog.Snapshot reports = GpuReportLog.Snapshot.EMPTY;

        Labels(GpuHudTestStage hud) {
            this.hud = hud;
            camera.resize(hud.width(), hud.height());
            GpuBoardSource source = mock(GpuBoardSource.class);
            // Pinned open: the panel's rail has no guide toggles.
            state.contactsPinned = true;
            contacts = new GpuContactsPanel(hud.kit, source, state, mock(GpuContextMenu.class), id -> { });
            plates = new GpuNameplates(hud.kit, source, state);
            boardLabels = new GpuBoardLabels(hud.kit, source, state, camera, contacts, plates);
            root = (Group) boardLabels.actor();
            for (Actor layer : List.of(boardLabels.fx(), plates.actor(), root)) {
                hud.window.addActor(layer);
                layer.setBounds(0, 0, hud.width(), hud.height());
            }
        }

        /**
         * One HUD frame of the fixture's battle on {@code scene} with the named panel snapshots, the others empty: the
         * state's focus rule, then the panel, the plates and the labels.
         */
        GpuHud.Inputs show(BoardScene scene, Map<String, ?> panels, GpuHud.HudView view) {
            state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
            GpuHud.Inputs inputs = new GpuHud.Inputs(new GpuBoardSource.Frame(scene, List.of(), null, List.of(), "",
                  null, 0, "", null, reports, status, GpuHudFixtures.with(GpuHudData.EMPTY, panels)), view, null,
                  GpuHudFixtures.preferences(), GpuHud.Metrics.of(hud.width(), hud.height()), List.of());
            contacts.update(inputs);
            plates.update(inputs);
            boardLabels.update(inputs);
            return inputs;
        }

        /** Flips a guide toggle of the contacts panel, as its click does. */
        void toggle(String name) {
            ((Group) contacts.actor()).findActor(name).fire(new ChangeListener.ChangeEvent());
        }

        /** The TN badges shown, by unit. */
        Map<Integer, Actor> badges() {
            return GpuTestSupport.field(boardLabels, "badgeActors");
        }

        /** The pop-ups shown, oldest first. */
        List<Actor> pops() {
            return List.copyOf(GpuTestSupport.<Group>field(boardLabels, "pops").getChildren());
        }

        /** The lines of this frame, in drawing order. */
        List<Line> lines() {
            List<?> strokes = GpuTestSupport.field(boardLabels.fx(), "list");
            return strokes.stream().map(stroke -> new Line(GpuTestSupport.<Vector2>field(stroke, "from"),
                  GpuTestSupport.<Vector2>field(stroke, "to"))).toList();
        }

        /** The middle line of this frame's two guides, the outgoing one and the incoming one beside it. */
        Line pair() {
            List<Line> lines = lines();
            assertEquals(2, lines.size(), "An outgoing and an incoming guide");
            return new Line(lines.get(0).from().cpy().lerp(lines.get(1).to(), .5f),
                  lines.get(0).to().cpy().lerp(lines.get(1).from(), .5f));
        }
    }

    @Test
    void declaredRunHasOneBadgeAndHighlightsFromEveryCoveredHex() {
        withLabels(labels -> {
            var tip = new GpuHexTip(labels.hud.kit, labels.state, mock(GpuContextMenu.class));
            labels.hud.window.addActor(tip.actor());
            tip.actor().setBounds(0, 0, labels.hud.width(), labels.hud.height());
            labels.hud.host.pointerX = labels.hud.width() - 10;
            labels.hud.host.pointerY = labels.hud.height() - 10;
            var cells = List.of(new Coords(0, 0), new Coords(0, 1));
            var tiles = cells.stream().map(c -> BoardScenes.tile(c, BoardScene.Biome.NONE, 0)).toList();
            for (var kind : AirGroundAttack.Kind.values()) {
                var area = new AirGroundAttack.Footprint(kind, cells.subList(0, Math.min(kind.length, cells.size())));
                var run = new BoardTactical.GroundRun(ATLAS, "Cheetah F-11", area, cells, 2, 1, "Ranged Attack Phase");
                var scene = GpuHudFixtures.with(UnitPlaybackFixture.scene(), Map.of("height", 2, "tiles", tiles,
                      "tactical", BoardTactical.EMPTY.withRuns(List.of(run))));
                labels.camera.center(GpuBoardTagProjection.hexPoint(scene, cells.getFirst()));
                var view = view(false, Entity.NONE, Map.of(ATLAS, new Rectangle(170, 180, 40, 40)));
                for (Coords cell : area.hexes()) {
                    tip.update(labels.show(scene, Map.of(), GpuHudFixtures.with(view, Map.of("hovered", cell))));
                    assertEquals(1, GpuTestSupport.<List<?>>field(labels.boardLabels, "runs").size());
                    assertEquals(run, labels.state.hoveredRun);
                    assertTrue(labels.lines().size() >= 6 * area.hexes().size() + 1 + 8);
                    labels.hud.draw();
                    Actor card = GpuTestSupport.field(tip, "card");
                    assertTrue(card.isVisible());
                    assertTrue(UiTestStage.texts(card).contains("2 enemies \u00b7 1 friendly\nResolves in the Ranged Attack Phase"));
                    assertTrue(card.getX() >= 0 && card.getX() + card.getWidth() <= labels.hud.width());
                    assertTrue(card.getY() >= 0 && card.getY() + card.getHeight() <= labels.hud.height());
                }
                var busy = GpuHudFixtures.with(view, Map.of("playbackBusy", true, "hovered", cells.getFirst()));
                tip.update(labels.show(scene, Map.of(), busy));
                assertEquals(1, GpuTestSupport.<List<?>>field(labels.boardLabels, "runs").size());
                assertNull(labels.state.hoveredRun);
                assertFalse(GpuTestSupport.<Actor>field(tip, "card").isVisible());
                assertTrue(labels.lines().isEmpty());
                tip.update(labels.show(scene, Map.of(), view));
                assertNull(labels.state.hoveredRun);
            }
        });
    }

    @Test
    void hexTagsUseTheSameSpacingAndAnchorsAtEveryDisplayScale() {
        UiTestStage.run(ui -> {
            var scene = UnitPlaybackFixture.scene();
            var hex = new Coords(0, 0);
            var roll = new GpuMovePlan.Roll(hex, scene.boardId(), "5+", "Piloting", List.of());
            var move = GpuHudFixtures.with(GpuHudFixtures.move(true, List.of()), Map.of("rolls", List.of(roll)));
            var frame = GpuHudFixtures.frame(GpuHudFixtures.status(),
                  GpuHudFixtures.panels(move, GpuPhysicalOptions.Snapshot.EMPTY), scene);
            var state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
            var camera = new BoardCamera();
            camera.setIsometric(false);
            for (float scale : new float[] { .75f, 1, 1.5f, 2 }) {
                int width = (int) (960 * scale), height = (int) (540 * scale);
                ui.stage.resize(width, height, 1 / scale);
                camera.resize(width, height, scene, scale);
                camera.center(GpuBoardTagProjection.hexPoint(scene, hex));
                for (int spacing : new int[] { 12, 18, 28, 36 }) {
                    camera.camera.zoom = BoardGeometry.width() / (spacing * scale);
                    camera.update();
                    var damage = GpuBoardTagProjection.boardTags(scene, camera, ui.stage, scale, Map.of(hex, 32),
                          List.of());
                    var bots = GpuBoardTagProjection.boardTags(scene, camera, ui.stage, scale, Map.of(),
                          List.of(new GpuBoardTagProjection.HexTag(hex, "Scout")));
                    var rolls = GpuBoardTagProjection.routeRolls(scene, frame, state, camera, ui.stage, scale);
                    String view = spacing + " HUD units per hex at scale " + scale;
                    assertEquals(spacing >= 30 ? 1 : 0, damage.size(), view);
                    assertEquals(spacing >= 14 ? 1 : 0, bots.size(), view);
                    assertEquals(spacing >= 14 ? 1 : 0, rolls.size(), view);
                    for (var tags : List.of(damage, rolls)) {
                        if (!tags.isEmpty()) {
                            assertEquals(480, tags.getFirst().at().x, .01f, view);
                            assertEquals(270, tags.getFirst().at().y, .01f, view);
                        }
                    }
                }
            }
        });
    }

    @Test
    void waypointNumbersFollowThePlansPinsOnTheirFloorsInBothViews() {
        withLabels(labels -> {
            // Every column at its own level.
            BoardScene scene = BoardScenes.scene(hex -> BoardScenes.tile(hex, 0, hex.getX() % 3));
            labels.camera.setIsometric(true);
            labels.camera.fit(scene);
            GpuMovePlan.Step first = step(scene, new Coords(4, 5), 0);
            GpuMovePlan.Step second = step(scene, first.coords().translated(0), 0);
            GpuMovePlan.Step third = step(scene, second.coords().translated(1), 0);
            List<GpuMovePlan.Step> route = List.of(first, second, third);
            GpuHud.HudView view = view(false, Entity.NONE, Map.of());

            // Two pins: numbered in the plan's order, each on the route at its hex.
            labels.show(scene, plan(route, List.of(), List.of(first, second)), view);
            assertPin(labels, 1, first);
            assertPin(labels, 2, second);
            // Undo takes the last pin back: its number goes with it, the first keeps its own.
            labels.show(scene, plan(route, List.of(), List.of(first)), view);
            assertPin(labels, 1, first);
            assertFalse(UiTestStage.shown(labels.root.findActor("pin-2")), "The undone pin's number is gone");
            // A new pin elsewhere takes the free number at its own hex.
            labels.show(scene, plan(route, List.of(), List.of(first, third)), view);
            assertPin(labels, 1, first);
            assertPin(labels, 2, third);
            assertNull(labels.root.findActor("pin-3"));
            labels.hud.draw();
            // A route that is only hovered has no numbers.
            labels.show(scene, plan(List.of(), route, List.of(first)), view);
            assertFalse(UiTestStage.shown(labels.root.findActor("pin-1")), "No numbers on a hover route");

            // Two pins in one hex on different floors each stand at their own.
            List<GpuMovePlan.Step> floors = List.of(step(scene, first.coords(), 1), step(scene, first.coords(), 2));
            labels.show(scene, plan(floors, List.of(), floors), view);
            assertPin(labels, 1, floors.get(0));
            assertPin(labels, 2, floors.get(1));

            // The Tactical View's larger discs sit on the same points of the route.
            labels.camera.setTactical(true, scene);
            labels.show(scene, plan(route, List.of(), List.of(first, third)), view(true, Entity.NONE, Map.of()));
            assertPin(labels, 1, first);
            assertPin(labels, 2, third);
        });
    }

    @Test
    void previewGuidesRunBothWaysBetweenTheUnitsAndFollowTheContactsPanelsToggles() {
        withLabels(labels -> {
            // The Atlas where it stands against the Timber Wolf straight above it, which can fire back.
            Rectangle atlas = new Rectangle(400, 200, 40, 100);
            Rectangle wolf = new Rectangle(400, 700, 40, 100);
            GpuHud.HudView view = view(false, Entity.NONE, Map.of(ATLAS, atlas, TIMBER_WOLF, wolf));
            Map<String, ?> duel = Map.of("preview", preview(null, List.of(
                  new Contact(TIMBER_WOLF, false, 9, side(2, 6, 72.22), side(4, 5, 83.33)))));
            labels.show(null, duel, view);
            // The pair lies side by side around the line between the units' centres, the outgoing guide on the right.
            assertJoins(labels.pair(), atlas, wolf, "The pair's middle");
            assertTrue(labels.lines().get(0).from().x > labels.lines().get(1).to().x, "Outgoing on the right");
            assertEquals(List.of("6+", "72%"), UiTestStage.texts(labels.badges().get(TIMBER_WOLF)));
            labels.hud.draw();

            // The Outgoing toggle off: the incoming guide alone, on the line itself; then only the outgoing one.
            labels.toggle("contacts-outgoing");
            labels.show(null, duel, view);
            assertEquals(1, labels.lines().size());
            assertJoins(labels.lines().getFirst(), wolf, atlas, "The incoming guide");
            labels.toggle("contacts-outgoing");
            labels.toggle("contacts-incoming");
            labels.show(null, duel, view);
            assertEquals(1, labels.lines().size());
            assertJoins(labels.lines().getFirst(), atlas, wolf, "The outgoing guide");
            labels.toggle("contacts-incoming");

            // An enemy without a shot either way gets neither a guide nor a badge.
            labels.show(null, Map.of("preview", preview(null, List.of(
                  new Contact(TIMBER_WOLF, false, 9, Side.NONE, Side.NONE)))), view);
            assertTrue(labels.lines().isEmpty() && labels.badges().isEmpty());
        });
    }

    /** 60 enemies the Atlas can shoot, which all can shoot back. */
    @Test
    void aCrowdedPreviewBadgesEveryShotGuidesTheBestFiftyEachWayAndDrawsTheShownUnitsBadgeLast() {
        withLabels(labels -> {
            Map<Integer, Rectangle> units = new HashMap<>(Map.of(ATLAS, new Rectangle(100, 100, 20, 40)));
            List<Contact> contacts = new ArrayList<>();
            for (int index = 0; index < 60; index++) {
                units.put(1000 + index, new Rectangle(150 + 25 * (index % 30), 500 + 150 * (index / 30), 20, 40));
                contacts.add(new Contact(1000 + index, false, 9, side(2, 6, 72.22), side(4, 5, 83.33)));
            }
            Map<String, ?> crowd = Map.of("preview", preview(null, contacts));
            labels.show(null, crowd, view(false, Entity.NONE, units));
            assertEquals(60, labels.badges().size(), "Every shot is badged");
            assertEquals(100, labels.lines().size(), "50 outgoing and 50 incoming guides");
            labels.hud.draw();

            // The badges overlap here. The one of the unit the card shows lies over the others, the hovered unit's
            // over the rest; without either they keep the preview's order.
            Actor first = labels.badges().get(1000);
            assertEquals(0, first.getZIndex());
            labels.state.inspected = 1000;
            labels.show(null, crowd, view(false, 1001, units));
            assertEquals(59, first.getZIndex(), "The shown unit's badge is drawn last");
            assertEquals(58, labels.badges().get(1001).getZIndex(), "The hovered unit's lies under it alone");
            labels.state.inspected = Entity.NONE;
            labels.show(null, crowd, view(false, Entity.NONE, units));
            assertEquals(0, first.getZIndex(), "The order returns to the preview's");
        });
    }

    /** A preview from the plan's destination anchors its guides at the movement ghost there, not at the unit. */
    @Test
    void guidesOfAPlannedMoveStartAtTheGhostOnItsFloorOrFlightHeight() {
        withLabels(labels -> {
            BoardScene scene = BoardScenes.scene(hex -> BoardScenes.tile(hex, 0, 0));
            labels.camera.setIsometric(true);
            labels.camera.fit(scene);
            Coords destination = new Coords(4, 4);
            Rectangle standing = new Rectangle(200, 100, 40, 100);
            GpuFirePreview.Snapshot preview = preview(destination, List.of(
                  new Contact(TIMBER_WOLF, false, 3, side(2, 6, 72.22), side(2, 6, 72.22))));
            // A floor of a building or a bridge's deck, and a flight height.
            for (float level : new float[] { 2, 12 }) {
                GpuMovePlan.Snapshot jump = GpuHudFixtures.move(true, List.of(new GpuMovePlan.Step(destination,
                      scene.boardId(), level, 0, GpuMovePlan.Band.JUMP, level == 12)));
                Vector2 foot = GpuNameplates.project(labels.camera.camera, BoardGeometry.center(destination, level));
                Rectangle ghost = new Rectangle(foot.x - standing.width / 2, foot.y, standing.width, standing.height);
                Rectangle enemy = new Rectangle(ghost.x + 400, ghost.y + 100, 80, 60);
                labels.show(scene, Map.of("move", jump, "preview", preview),
                      view(false, Entity.NONE, Map.of(ATLAS, standing, TIMBER_WOLF, enemy)));
                assertJoins(labels.pair(), ghost, enemy, "The pair's middle at level " + level);
            }
            // A gear chosen before any route makes the preview a planned one: its guides start at the unit.
            Rectangle enemy = new Rectangle(200, 600, 40, 100);
            labels.show(scene, Map.of("move", GpuHudFixtures.move(true, List.of()), "preview", preview),
                  view(false, Entity.NONE, Map.of(ATLAS, standing, TIMBER_WOLF, enemy)));
            assertJoins(labels.pair(), standing, enemy, "The pair's middle without a route");
        });
    }

    @Test
    void ordersBadgeTheEnemiesWithoutATargetCardAndTraceEachTarget() {
        withLabels(labels -> {
            // The Atlas's orders on the Timber Wolf (A) and the BattleMaster (B); the selected weapon's rolls on
            // both, on the King Crab (an automatic success) and on the Locust (no shot: MegaMek's reason).
            Rectangle atlas = new Rectangle(300, 100, 40, 100);
            Rectangle wolf = new Rectangle(700, 600, 40, 100);
            Rectangle master = new Rectangle(1100, 300, 40, 100);
            GpuHud.HudView view = view(false, Entity.NONE, Map.of(ATLAS, atlas, TIMBER_WOLF, wolf, BATTLEMASTER,
                  master, KING_CRAB, new Rectangle(300, 800, 40, 100), ENEMY_LOCUST,
                  new Rectangle(1500, 700, 40, 100)));
            GpuFireOrders.Snapshot orders = GpuHudFixtures.with(GpuFireOrders.Snapshot.EMPTY, Map.of("active", true,
                  "actorId", ATLAS, "targets", List.of(
                        new GpuFireOrders.Target(TargetKey.unit(TIMBER_WOLF), 'A', "Timber Wolf", true, 0, true, null),
                        new GpuFireOrders.Target(TargetKey.unit(BATTLEMASTER), 'B', "BattleMaster", false, 1, true,
                              null)),
                  "badges", List.of(new GpuFireOrders.Badge(TIMBER_WOLF, 7, 58.33, ""),
                        new GpuFireOrders.Badge(KING_CRAB, TargetRoll.AUTOMATIC_SUCCESS, 100, ""),
                        new GpuFireOrders.Badge(ENEMY_LOCUST, TargetRoll.IMPOSSIBLE, 0, OUT_OF_ARC),
                        new GpuFireOrders.Badge(BATTLEMASTER, 8, 41.67, ""))));
            labels.show(null, Map.of("fire", orders), view);
            // A target's card replaces its badge; an automatic success reads 2+.
            assertEquals(Set.of(KING_CRAB, ENEMY_LOCUST), labels.badges().keySet());
            assertEquals(List.of("2+", "100%"), UiTestStage.texts(labels.badges().get(KING_CRAB)));
            assertEquals(List.of(OUT_OF_ARC), UiTestStage.texts(labels.badges().get(ENEMY_LOCUST)));
            // A badge stands centred over its unit, clear of its nameplate.
            Rectangle badge = GpuHudTestStage.bounds(labels.badges().get(KING_CRAB));
            Vector2 head = view.unitHeads().get(KING_CRAB);
            assertEquals(head.x, badge.x + badge.width / 2, 1);
            assertTrue(badge.y >= labels.plates.top(KING_CRAB, head.y), "The badge at " + badge);
            // A trace from the Atlas to each target.
            assertEquals(2, labels.lines().size());
            assertJoins(labels.lines().get(0), atlas, wolf, "The trace to the Timber Wolf");
            assertJoins(labels.lines().get(1), atlas, master, "The trace to the BattleMaster");
            labels.hud.draw();

            // Without orders there is neither.
            labels.show(null, Map.of(), view);
            assertTrue(labels.badges().isEmpty() && labels.lines().isEmpty());
        });
    }

    @Test
    void launchAndDoorResultsShareAHexWithoutCoveringEachOther() {
        withLabels(labels -> {
            var hex = new Rectangle(400, 300, 40, 100);
            labels.show(null, Map.of(), view(false, Entity.NONE, Map.of(KING_CRAB, hex, TIMBER_WOLF, hex)));
            labels.boardLabels.show(new GpuReportLog.PsrItem(-1, 3, GamePhase.MOVEMENT, TIMBER_WOLF, 6, 4, false,
                  "safe launch rate exceeded", GpuReportLog.CheckKind.LAUNCH, 20));
            labels.boardLabels.show(new GpuReportLog.PsrItem(-2, 3, GamePhase.MOVEMENT, KING_CRAB, 3, 2, false,
                  "bay 3, door 2", GpuReportLog.CheckKind.BAY_DOOR, 0));
            var craft = labels.pops().getFirst();
            var door = labels.pops().getLast();
            assertEquals(List.of("LAUNCH \u00b7 20 DAMAGE", "Timber Wolf Prime \u00b7 Needed 6+ \u00b7 rolled 4"),
                  UiTestStage.texts(craft));
            assertEquals(List.of("BAY DOOR DESTROYED", "bay 3, door 2 \u00b7 Needed 3+ \u00b7 rolled 2"),
                  UiTestStage.texts(door));
            assertTrue(door.getY() > labels.plates.top(KING_CRAB, 400));
            assertTrue(craft.getY() > top(door));
            labels.hud.stage.act(6.5f);
            assertEquals(List.of(craft, door), labels.pops());
            assertEquals(1f, craft.getColor().a);
            assertEquals(1f, door.getColor().a);
            labels.hud.stage.act(.3f);
            assertEquals(.5f, craft.getColor().a, .001f);
            assertEquals(.5f, door.getColor().a, .001f);
            labels.hud.stage.act(.31f);
            assertTrue(labels.pops().isEmpty());
        });
    }

    @Test
    void resolvedRollsAndDamageRiseAboveThePlateAndClearOtherLabelsInBothViews() {
        withLabels(labels -> {
            labels.state.allNameplates = true;
            for (boolean tactical : List.of(false, true)) {
                labels.hud.size(tactical ? 900 : 1280, tactical ? 600 : 900);
                var body = new Rectangle(400, 350, 40, tactical ? 40 : 100);
                var neighbour = new Rectangle(400, 545, 40, 60);
                var units = Map.of(KING_CRAB, body, TIMBER_WOLF, neighbour);
                labels.show(null, Map.of(), view(tactical, Entity.NONE, units));
                labels.boardLabels.show(new GpuReportLog.PsrItem(1, 3, GamePhase.MOVEMENT, KING_CRAB, 7, 5, false,
                      "", GpuReportLog.CheckKind.STRUCTURE, 0));
                labels.boardLabels.show(new GpuReportLog.PsrItem(2, 3, GamePhase.MOVEMENT, KING_CRAB, 6, 4, false,
                      "", GpuReportLog.CheckKind.PILOT_INJURY, 0));
                labels.boardLabels.show(hit(KING_CRAB));
                labels.boardLabels.show(shot(UUID.randomUUID(), KING_CRAB, "AC/20", false, 0));
                float edge = labels.hud.height() - body.height - 32;
                for (float y : List.of(100f, 350f, edge)) {
                    body.y = y;
                    labels.show(null, Map.of(), view(tactical, Entity.NONE, units));
                    float plate = labels.plates.top(KING_CRAB, body.y + body.height);
                    var occupied = new ArrayList<Rectangle>();
                    labels.plates.addBounds(occupied, 1);
                    assertEquals(2, occupied.size());
                    occupied.addAll(units.values());
                    for (Actor pop : labels.pops()) {
                        Rectangle box = GpuHudTestStage.bounds(pop);
                        if (y != edge) {
                            assertTrue(box.y > plate, box::toString);
                        } else {
                            assertTrue(top(pop) >= plate, "At the top edge results slide beside the plate");
                        }
                        assertTrue(box.y >= 0 && top(pop) <= labels.hud.height()
                              && box.x >= 0 && box.x + box.width <= labels.hud.width());
                        assertTrue(occupied.stream().noneMatch(box::overlaps));
                        occupied.add(box);
                    }
                }
                labels.pops().forEach(Actor::remove);
            }
        });
    }

    @Test
    void aSingleCheckStaysStillAndReadableEvenAtFastPlaybackThenLiftsAsItFades() {
        withLabels(labels -> {
            labels.state.history.speed(UnitMotion.Speed.QUADRUPLE);
            labels.show(null, Map.of(), view(false, Entity.NONE, Map.of(KING_CRAB, new Rectangle(400, 300, 40, 100))));
            labels.boardLabels.show(new GpuReportLog.PsrItem(-1, 3, GamePhase.MOVEMENT, KING_CRAB, 6, 5, false,
                  "standing up"));
            Actor check = labels.pops().getFirst();
            float start = check.getY();
            assertTrue(start > labels.plates.top(KING_CRAB, 400));
            labels.hud.stage.act(3);
            assertEquals(List.of(check), labels.pops());
            assertEquals(1f, check.getColor().a);
            assertEquals(start, check.getY());
            labels.hud.stage.act(.3f);
            assertEquals(.5f, check.getColor().a, .001f);
            assertTrue(check.getY() > start && check.getY() <= start + 6);
            labels.hud.stage.act(.31f);
            assertTrue(labels.pops().isEmpty());
        });
    }

    @Test
    void popUpsNameTheShotOrRollFollowTheirUnitStackAndEndUnlessThePlaybackHoldsTheNewest() {
        withLabels(labels -> {
            Map<Integer, Rectangle> units = new HashMap<>(Map.of(KING_CRAB, new Rectangle(400, 300, 40, 100),
                  TIMBER_WOLF, new Rectangle(1000, 300, 40, 100)));
            // The report entries the events link to: rolled 4 against 8+, and a location destroyed.
            UUID miss = UUID.randomUUID();
            UUID blasted = UUID.randomUUID();
            labels.reports = GpuHudFixtures.with(GpuReportLog.Snapshot.EMPTY, Map.of("entries",
                  List.of(entry(miss, 8, 4, null, false), entry(blasted, 6, 9, null, true))));
            labels.show(null, Map.of(), view(false, Entity.NONE, units));
            GpuBoardLabels board = labels.boardLabels;

            board.show(hit(KING_CRAB));
            board.show(shot(UUID.randomUUID(), KING_CRAB, "AC/20", true, 20, new Impact("CT", true, 20)));
            board.show(GpuHudFixtures.with(shot(UUID.randomUUID(), KING_CRAB, "LRM 20", true, 12,
                  new Impact("RL", false, 5), new Impact("LA", false, 5), new Impact("RA", false, 2)),
                  Map.of("missileHits", 12, "missiles", 20)));
            board.show(shot(blasted, KING_CRAB, "PPC", true, 10, new Impact("LA", false, 10)));
            board.show(shot(UUID.randomUUID(), KING_CRAB, "TAG", true, 0));
            board.show(shot(miss, KING_CRAB, "AC/20", false, 0));
            board.show(shot(UUID.randomUUID(), KING_CRAB, "AC/20", false, 0));
            board.show(new GpuReportLog.PsrItem(1, 3, GamePhase.FIRING, KING_CRAB, 5, 7, true, "20+ damage"));
            board.show(new GpuReportLog.PsrItem(2, 3, GamePhase.FIRING, KING_CRAB, 5, 3, false, "20+ damage"));
            board.show(new GpuReportLog.PsrItem(3, 3, GamePhase.MOVEMENT, KING_CRAB, 6, 3, false, "",
                  GpuReportLog.CheckKind.LANDING, 30));
            board.show(new GpuReportLog.PsrItem(4, 3, GamePhase.MOVEMENT, TIMBER_WOLF, 5, 5, true, "",
                  GpuReportLog.CheckKind.LANDING, 0));
            Actor failed = labels.pops().get(9);
            assertTrue(failed.getY() > labels.plates.top(KING_CRAB, 400));
            assertTrue(labels.pops().get(8).getY() > top(failed));
            board.show(entry(null, null, null, "Target not in arc.", false));
            // An attack that was made, or one at a hex or a building (no unit to show it at), pops nothing up.
            board.show(entry(null, 8, 4, null, false));
            board.show(shot(UUID.randomUUID(), Entity.NONE, "Arrow IV", true, 20));
            assertEquals(List.of(
                  List.of("\u22125 CT", "MEDIUM LASER"),
                  List.of("\u221220 CTR", "AC/20"), // a rear hit
                  List.of("\u221212 RL LA RA", "LRM 20 \u00b7 12/20"), // a cluster's hits
                  List.of("\u221210 LA", "LOCATION DESTROYED"),
                  List.of("HIT", "TAG"), // no damage
                  List.of("MISS", "4 vs 8+"),
                  List.of("MISS"), // no report entry
                  List.of("PSR PASSED", "Needed 5+ \u00b7 rolled 7"),
                  List.of("FALLS", "Needed 5+ \u00b7 rolled 3"),
                  List.of("LANDING FAILED \u00b7 30 DAMAGE", "Needed 6+ \u00b7 rolled 3"),
                  List.of("LANDED", "Needed 5+ \u00b7 rolled 5"),
                  List.of("NOT FIRED")), labels.pops().stream().map(UiTestStage::texts).toList());
            labels.pops().forEach(Actor::remove);

            board.show(new GpuReportLog.PsrItem(5, 3, GamePhase.MOVEMENT, KING_CRAB, 6, 5, false, "",
                  GpuReportLog.CheckKind.NON_FALL, 0));
            board.show(new GpuReportLog.PsrItem(6, 3, GamePhase.MOVEMENT, TIMBER_WOLF, 7, 8, true, "",
                  GpuReportLog.CheckKind.MANEUVER, 0));
            assertEquals(List.of(List.of("PSR FAILED", "Needed 6+ \u00b7 rolled 5"),
                  List.of("MANEUVER SUCCESSFUL", "Needed 7+ \u00b7 rolled 8")),
                  labels.pops().stream().map(UiTestStage::texts).toList());
            labels.pops().forEach(Actor::remove);

            // A pop-up rises, follows its unit (the King Crab moves 100 to the right) and ends by itself.
            board.show(hit(KING_CRAB));
            Actor pop = labels.pops().getFirst();
            Rectangle start = GpuHudTestStage.bounds(pop);
            labels.hud.stage.act(.5f);
            assertTrue(GpuHudTestStage.bounds(pop).y > start.y, "It rises");
            units.put(KING_CRAB, new Rectangle(500, 300, 40, 100));
            labels.show(null, Map.of(), view(false, Entity.NONE, units));
            assertEquals(start.x + 100, GpuHudTestStage.bounds(pop).x, 1);
            labels.hud.stage.act(1);
            assertEquals(List.of(pop), labels.pops(), "Still there after 1.5 s");
            labels.hud.stage.act(1);
            assertTrue(labels.pops().isEmpty(), "Gone after 2.5 s");

            // Paused or reviewing: the newest alone stays, held young, until play goes on.
            board.show(hit(KING_CRAB));
            labels.hud.stage.act(.2f);
            board.show(hit(TIMBER_WOLF));
            Actor newest = labels.pops().getLast();
            labels.hud.stage.act(.5f);
            float risen = top(newest);
            board.freeze(true);
            labels.hud.stage.act(.1f);
            float held = top(newest);
            assertTrue(held < risen, "Held at a younger age's height");
            labels.hud.stage.act(1.5f);
            assertEquals(List.of(newest), labels.pops(), "The older one ends, the newest stays");
            assertEquals(held, top(newest), 1, "and does not rise");
            board.freeze(false);
            labels.hud.stage.act(.01f);
            assertTrue(labels.pops().isEmpty(), "Once play goes on, its time is up");

            // A volley's hits on one unit never cover each other: the newest keeps a lone pop-up's place, as the
            // other unit's has it, and each older one rides over the next newer one while they rise.
            for (int shot = 0; shot < 3; shot++) {
                board.show(hit(KING_CRAB));
            }
            board.show(hit(TIMBER_WOLF));
            List<Actor> volley = labels.pops();
            labels.hud.draw();
            for (float age : new float[] { 0, .5f }) {
                assertEquals(top(volley.get(3)), top(volley.get(2)), 1, "The newest hit is not lifted at " + age);
                for (int hit = 0; hit < 2; hit++) {
                    assertTrue(GpuHudTestStage.bounds(volley.get(hit)).y >= top(volley.get(hit + 1)),
                          "Hit " + hit + " rides over the next newer one at " + age + " s");
                }
                labels.hud.stage.act(.5f);
            }
        });
    }

    @Test
    void clippedLinesKeepTheirDirectionAndClearBothBodiesAtEveryAngle() {
        Rectangle source = new Rectangle(-20, -50, 40, 100);
        for (int angle = 0; angle < 360; angle += 15) {
            Vector2 centre = new Vector2(400, 0).rotateDeg(angle);
            Rectangle target = new Rectangle(centre.x - 70, centre.y - 15, 140, 30);
            for (int offset : new int[] { -3, 0, 3 }) {
                Vector2 aside = centre.cpy().nor().rotate90(1).scl(offset);
                Vector2 from = aside.cpy();
                Vector2 to = centre.cpy().add(aside);
                assertTrue(GpuBoardLabels.clip(from, to, source, target));
                assertFalse(GpuHudTestStage.crosses(from, to, source));
                assertFalse(GpuHudTestStage.crosses(from, to, target));
                assertEquals(0, cross(to.cpy().sub(from).nor(), centre.cpy().nor()), .0001f);
                assertTrue(to.cpy().sub(from).dot(centre) > 0, "Trimming must not reverse a short line");

                Vector2 reverseFrom = centre.cpy().add(aside);
                Vector2 reverseTo = aside.cpy();
                assertTrue(GpuBoardLabels.clip(reverseFrom, reverseTo, target, source));
                assertEquals(0, reverseFrom.dst(to), .001f);
                assertEquals(0, reverseTo.dst(from), .001f);
            }
        }
    }

    @Test
    void overlappingOrCoincidentUnitsLeaveNoLine() {
        Rectangle source = new Rectangle(0, 0, 100, 100);
        for (float x : new float[] { 0, 80, 100, 105 }) {
            Rectangle target = new Rectangle(x, 0, 100, 100);
            assertFalse(GpuBoardLabels.clip(source.getCenter(new Vector2()), target.getCenter(new Vector2()),
                  source, target));
        }
    }

    @Test
    void hexTargetsKeepTheirEndpointAndInputRectanglesAreUnchanged() {
        Rectangle source = new Rectangle(0, 0, 40, 100);
        Vector2 from = source.getCenter(new Vector2());
        Vector2 to = new Vector2(400, 200);
        assertTrue(GpuBoardLabels.clip(from, to, source, null));
        assertFalse(GpuHudTestStage.crosses(from, to, source));
        assertEquals(new Vector2(400, 200), to);
        assertEquals(new Rectangle(0, 0, 40, 100), source);
    }

    // ------------------------------------------------------------------ fixtures

    /** Runs {@code body} with the labels in the harness's window and disposes them afterwards. */
    private static void withLabels(Body body) {
        GpuHudTestStage.run(hud -> {
            Labels labels = new Labels(hud);
            try {
                body.run(labels);
            } finally {
                labels.boardLabels.dispose();
            }
        });
    }

    /** The view's facts: each unit's rectangle, its head at the rectangle's top centre. */
    private static GpuHud.HudView view(boolean tactical, int hovered, Map<Integer, Rectangle> units) {
        Map<Integer, Vector2> heads = new HashMap<>();
        units.forEach((id, rect) -> heads.put(id, new Vector2(rect.x + rect.width / 2, rect.y + rect.height)));
        return new GpuHud.HudView(tactical, false, units, heads, Map.of(), null, hovered);
    }

    /** A walked step {@code above} levels over the ground of its hex. */
    private static GpuMovePlan.Step step(BoardScene scene, Coords hex, int above) {
        return new GpuMovePlan.Step(hex, scene.boardId(), scene.tile(hex).elevation() + above, 0,
              GpuMovePlan.Band.WALK, false);
    }

    /** The Atlas's plan in the planner: its plotted route, the route under the pointer and its pinned waypoints. */
    private static Map<String, ?> plan(List<GpuMovePlan.Step> route, List<GpuMovePlan.Step> hover,
          List<GpuMovePlan.Step> pins) {
        return Map.of("move", GpuHudFixtures.with(GpuHudFixtures.move(true, route),
              Map.of("hover", hover, "pins", pins)));
    }

    /** The Atlas's complete preview against {@code contacts} from {@code destination}; null: from where it stands. */
    private static GpuFirePreview.Snapshot preview(Coords destination, List<Contact> contacts) {
        return new GpuFirePreview.Snapshot(true, true, ATLAS, destination != null,
              destination == null ? new Coords(14, 13) : destination, 0, 0, "", 0, 0, "", false, contacts.size(),
              contacts.size(), contacts);
    }

    /** A salvo of {@code available} weapons, torso forward, with its best roll and that roll's odds. */
    private static Side side(int available, int best, double odds) {
        return new Side("", 0, false, available, 7, best, odds, List.of());
    }

    /** The Atlas's shot at {@code target} as it resolved. */
    private static GpuReportLog.CombatEvent shot(UUID id, int target, String weapon, boolean hit, int damage,
          Impact... impacts) {
        return new GpuReportLog.CombatEvent(id, 3, GamePhase.FIRING, ResolvedAttack.Kind.SHOT, ATLAS, target, weapon,
              "RT", hit, damage, List.of(impacts), null, 0);
    }

    /** A medium laser's hit on the centre torso of {@code target}. */
    private static GpuReportLog.CombatEvent hit(int target) {
        return shot(UUID.randomUUID(), target, "Medium Laser", true, 5, new Impact("CT", false, 5));
    }

    /**
     * The report entry of an attack on the King Crab: linked to {@code attack} (null: none), with its target number
     * and roll, or why it was not fired.
     */
    private static GpuReportLog.Entry entry(UUID attack, Integer targetNumber, Integer roll, String notFired,
          boolean locationDestroyed) {
        return new GpuReportLog.Entry(3, "Weapon attack", GamePhase.FIRING, "", "", List.of(), "", List.of(),
              GpuReportLog.Kind.WEAPON, ATLAS, KING_CRAB, attack, List.of(), false, false, targetNumber, roll,
              notFired, null, null, null, null, locationDestroyed, false);
    }

    /** Waypoint {@code number} shows its number, centred on the route's own point at {@code pin}. */
    private static void assertPin(Labels labels, int number, GpuMovePlan.Step pin) {
        Actor disc = labels.root.findActor("pin-" + number);
        assertTrue(UiTestStage.shown(disc), "Waypoint " + number + " shows");
        assertEquals(List.of(String.valueOf(number)), UiTestStage.texts(disc));
        Vector2 route = GpuNameplates.project(labels.camera.camera, BoardGeometry.center(pin.coords(), pin.level())
              .add(0, 0, GpuMoveRoute.LIFT * BoardGeometry.WIDTH / 2));
        Rectangle bounds = GpuHudTestStage.bounds(disc);
        assertEquals(route.x, bounds.x + bounds.width / 2, 1, "Waypoint " + number + " at " + pin);
        assertEquals(route.y, bounds.y + bounds.height / 2, 1, "Waypoint " + number + " at " + pin);
    }

    /** The line runs from {@code source} to {@code target} on the line through their centres and touches neither. */
    private static void assertJoins(Line line, Rectangle source, Rectangle target, String what) {
        Vector2 along = line.to().cpy().sub(line.from()).nor();
        Vector2 start = source.getCenter(new Vector2());
        Vector2 end = target.getCenter(new Vector2());
        assertEquals(0, cross(along, start.cpy().sub(line.from())), .01f, what + " passes the first centre");
        assertEquals(0, cross(along, end.cpy().sub(line.from())), .01f, what + " passes the second centre");
        assertTrue(along.dot(end.cpy().sub(start)) > 0 && line.to().dst(start) < end.dst(start),
              what + " runs from the first toward the second");
        assertFalse(GpuHudTestStage.crosses(line.from(), line.to(), source)
              || GpuHudTestStage.crosses(line.from(), line.to(), target), what + " stops outside both");
    }

    /** The cross product of two offsets: how far the second lies to the left of the first, times their lengths. */
    private static float cross(Vector2 one, Vector2 other) {
        return one.x * other.y - one.y * other.x;
    }

    private static float top(Actor actor) {
        Rectangle bounds = GpuHudTestStage.bounds(actor);
        return bounds.y + bounds.height;
    }
}
