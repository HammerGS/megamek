/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.ENEMY;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.OWN;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudTestStage.bounds;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuTestSupport.onSwing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import megamek.client.lobby.AutoResolveRun.Outcome;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.overlay.ToastLevel;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.util.PlayerColour;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Slider;
import megamek.common.ManeuverType;
import megamek.common.ResolvedAttack;
import megamek.common.actions.AirGroundAttack;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.enums.MoveStepType;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.Mek;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.megamek.render.math.Rectangle;

/**
 * The battle HUD's command dock on its own: the controls each phase and turn shows, the commands they post, its
 * questions before an order that cannot be taken back, and its fit at the supported window sizes. The services are
 * mocks that record the commands, phase commands record their ids, and the playback history plays scripted events.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
class GpuCommandDockTest {
    private static final GpuBattleStatus.Snapshot ROSTER = GpuHudFixtures.status();
    private static final int ATLAS = GpuHudFixtures.ATLAS;
    private static final int WARHAMMER = 2;
    private static final int MARAUDER = 3;
    private static final int PANTHER = 4;
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final int BATTLEMASTER = 8;
    private static final int ENEMY_LOCUST = 10;
    private static final String DONE = GpuBoardActions.DONE_ID;
    private static final String SKIP = GpuBoardActions.SKIP_ID;
    private static final String GET_UP = "moveGetUp";
    private static final String REROLL = "reportRerollInitiative";
    private static final int[][] SIZES = { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } };
    /** The dock's own entries of More in a movement plan. */
    /** The board the scripted playback plays on: one hex, as the playback only needs the scene's board. */
    private static final BoardScene SCENE = UnitPlaybackFixture.scene(IntStream.concat(
          IntStream.rangeClosed(ATLAS, BATTLEMASTER), IntStream.of(ENEMY_LOCUST))
          .mapToObj(id -> UnitPlaybackFixture.unit(id, id)).toArray(BoardScene.Unit[]::new));

    private final GpuBoardSource source = mock(GpuBoardSource.class);
    private final GpuMovePlan moves = mock(GpuMovePlan.class);
    private final GpuFireOrders fire = mock(GpuFireOrders.class);
    private final GpuPhysicalOptions physical = mock(GpuPhysicalOptions.class);
    private final GpuToasts toasts = mock(GpuToasts.class);
    private final GpuPlayers players = mock(GpuPlayers.class);
    /** The ids of the phase commands the dock ran, in order. */
    private final List<String> ran = new ArrayList<>();

    /**
     * One frame's inputs: the status, the panels, the phase commands, the reports, and what the round's playback
     * history has played when the dock first shows it.
     */
    private record Case(GpuBattleStatus.Snapshot status, GpuHudData panels, List<BoardScene.Command> commands,
          GpuReportLog.Snapshot reports, Consumer<GpuPlaybackHistory> playback,
          GpuBoardSource.UiPreferences preferences) {
        Case(GpuBattleStatus.Snapshot status, GpuHudData panels, List<BoardScene.Command> commands) {
            this(status, panels, commands, GpuReportLog.Snapshot.EMPTY, history -> { }, GpuHudFixtures.preferences());
        }
    }

    /** A round's log and the combat events the board plays for it. */
    private record Round(GpuReportLog.Snapshot log, List<BoardScene.Animation> events) { }

    /** The dock under test in its slot, with its HUD state, camera and the menu of its select lists. */
    private record Dock(GpuCommandDock dock, GpuHudState state, BoardCamera camera, GpuContextMenu menu,
          Container<Actor> slot) {
        Group root() {
            return (Group) dock.actor();
        }

        /** The dock's actor of this name, or its open question's. */
        <T extends Actor> T find(String name) {
            T actor = root().findActor(name);
            return actor != null ? actor : dock.confirmation().actor().findActor(name);
        }

        Group drawer() {
            return (Group) dock.drawer().actor();
        }
    }

    @BeforeEach
    void wireServices() {
        when(source.moves()).thenReturn(moves);
        when(source.fire()).thenReturn(fire);
        when(source.physical()).thenReturn(physical);
        when(source.toasts()).thenReturn(toasts);
        when(source.players()).thenReturn(players);
    }

    @Test
    void victoryKeepsExportsThroughReviewAndOnlyTheLobbyButtonAcknowledgesIt() {
        GpuHudTestStage.run(hud -> {
            var saves = new ArrayList<CompletableFuture<File>>();
            source.results = new GpuBattleResults.Model(Outcome.VICTORY, "Team 1 won.",
                  () -> CompletableFuture.completedFuture(new File("team.mul")), () -> {
                      var save = new CompletableFuture<File>();
                      saves.add(save);
                      return save;
                  }, true);
            Case victory = playback(GamePhase.VICTORY, round(), (history, round) -> { });
            Dock dock = dock(hud, victory);
            for (int[] size : SIZES) {
                hud.size(size[0], size[1]);
                show(hud, dock, victory);
            }
            assertEquals(1, saves.size());
            assertTrue(button(dock, "results-gif").isDisabled());
            assertTrue(button(dock, "dock-main").isDisabled());
            saves.getFirst().complete(null);
            show(hud, dock, victory);
            assertEquals(UiTheme.upper(Messages.getString("ClientGUI.results.gif")), caption(dock, "results-gif"));
            press(hud, dock, victory, "results-gif");
            saves.getLast().completeExceptionally(new IOException("No space"));
            show(hud, dock, victory);
            assertEquals(UiTheme.upper(Messages.getString("ClientGUI.results.retryGif")), caption(dock, "results-gif"));
            press(hud, dock, victory, "results-gif", "results-units");
            saves.getLast().complete(new File("summary.gif"));
            show(hud, dock, victory);
            assertEquals(UiTheme.upper(Messages.getString("ClientGUI.results.gifSaved")), caption(dock, "results-gif"));
            assertEquals(UiTheme.upper(Messages.getString("ClientGUI.results.mulSaved")), caption(dock, "results-units"));
            hud.stage.act(3.1f);
            for (int[] size : SIZES) {
                hud.size(size[0], size[1]);
                show(hud, dock, victory);
                show(hud, dock, victory);
                for (String id : List.of("results-gif", "results-units")) {
                    Label label = button(dock, id).getLabel();
                    assertTrue(label.getWidth() >= label.getPrefWidth() - .5f, id + " clipped at " + size[0]);
                }
            }
            assertEquals(UiTheme.upper(Messages.getString("ClientGUI.results.gif")), caption(dock, "results-gif"));
            dock.dock().main();
            assertTrue(ran.isEmpty());
            press(hud, dock, victory, "dock-main");
            assertEquals(List.of(DONE), ran);
        });
    }

    @Test
    void waitingForOtherPlayersStillAllowsSavingUnitsWithoutRecordedHistory() {
        GpuHudTestStage.run(hud -> {
            source.results = new GpuBattleResults.Model(Outcome.DRAW, "Draw",
                  () -> CompletableFuture.completedFuture(new File("team.mul")), null, false);
            var local = new GpuPlayers.PlayerRow(1, "Local", 1, 0, true, true, false, false, false, false,
                  false, false, false);
            var base = playback(GamePhase.VICTORY, round(), (history, round) -> { });
            var p = base.panels();
            var waiting = new Case(base.status(), new GpuHudData(p.phase(), p.move(), p.fire(), p.physical(),
                  p.record(), p.preview(), p.chat(), p.toasts(), p.los(), new GpuPlayers.Snapshot(List.of(local))),
                  base.commands());
            Dock dock = dock(hud, waiting);
            show(hud, dock, waiting);
            assertTrue(button(dock, "results-gif").isDisabled());
            assertFalse(button(dock, "results-units").isDisabled());
            assertTrue(button(dock, "dock-main").isDisabled());
            assertEquals(UiTheme.upper(Messages.getString("ClientGUI.results.waiting")), caption(dock, "dock-main"));
        });
    }

    @Test
    void everyVariantKeepsItsRowsInsideTheDockAtEveryWindowSize() {
        GpuHudTestStage.run(hud -> {
            // Each frame shown is checked: the dock inside the window, no row or label running out of it.
            GpuMovePlan.Snapshot still = GpuMovePlan.Snapshot.EMPTY;
            GpuFireOrders.Snapshot quiet = GpuFireOrders.Snapshot.EMPTY;
            List<Case> variants = List.of(initiative(false), movement(atlasRoute(), ATLAS),
                  movement(pantherRoute(), PANTHER), movement(still, ATLAS), withSteps(movement(atlasRoute(), ATLAS)),
                  opponent(GamePhase.MOVEMENT, still, quiet),
                  opponent(GamePhase.MOVEMENT, GpuMovePlan.Snapshot.idle(2), quiet),
                  opponent(GamePhase.FIRING, still, GpuFireOrders.Snapshot.idle(Map.of(ATLAS, 1), 3)),
                  opponent(GamePhase.FIRING, still, draft(2)), opponent(GamePhase.PHYSICAL, still, quiet),
                  weapons(2, true, true), weapons(3, true, true), weapons(orders(0, 0, 0, "", true, true, 1, 0)),
                  weapons(orders(2, 1, -1, "Turret", true, true, 2, 0)),
                  playback(GamePhase.FIRING_REPORT, round(), landed(4)),
                  playback(GamePhase.END_REPORT, round(), GpuCommandDockTest::secondStep),
                  physicalTurn(false), quad(), noPhysical(), deployment(), nonPlanner());
            for (int[] size : SIZES) {
                hud.size(size[0], size[1]);
                for (Case variant : variants) {
                    show(hud, dock(hud, variant), variant);
                }
            }
        });
    }

    @Test
    void theMovementPlanPostsItsCommandsAndHoldsAUnitThatPlansNothing() {
        GpuHudTestStage.run(hud -> {
            Case plan = movement(atlasRoute(), ATLAS);
            Dock dock = dock(hud, plan);
            show(hud, dock, plan);
            assertEquals(List.of("2 / 3 MP", " \u00B7 walk auto \u00B7 facing N \u00B7 heat +1"),
                  List.of(label(dock, "dock-foot-bold"), label(dock, "dock-foot")));
            assertTrue(usable(dock).isEmpty(), "Turning is on the board and Go Prone is in the context slot");
            press(hud, dock, plan, "dock-mode-walk", "dock-mode-back", "dock-undo", "dock-waypoint",
                  "dock-clear-route", "dock-main");
            verify(moves).setMode(GpuMovePlan.Mode.WALK);
            verify(moves).setMode(GpuMovePlan.Mode.BACK);
            verify(moves).undo();
            verify(moves).pinDestination();
            verify(moves).clearOrWithdraw();
            assertEquals(List.of(DONE), ran);
            assertNull(dock.find("dock-secondary"), "a plan off a flee hex has no second button");

            // An explicit gait is pressed; with nothing planned there is nothing to clear, and without MegaMek's
            // Back Up no such gait.
            show(hud, dock, movement(unplanned(GpuMovePlan.Mode.BACK), ATLAS));
            assertTrue(button(dock, "dock-mode-back").isChecked());
            assertTrue(button(dock, "dock-clear-route").isDisabled());
            show(hud, dock, new Case(plan.status(), plan.panels(), plan.commands().stream()
                  .filter(command -> !command.id().equals("moveBackUp")).toList()));
            assertNull(dock.find("dock-mode-back"));

            // Nothing planned: the main button holds the unit through MegaMek's Skip, or through its Done while
            // "nag for no action" hides Skip.
            ran.clear();
            Case idle = movement(GpuMovePlan.Snapshot.EMPTY, ATLAS);
            show(hud, dock, idle);
            assertEquals(UiTheme.upper(Messages.getString("GpuBoard.hud.dock.holdPosition")),
                  caption(dock, "dock-main"));
            press(hud, dock, idle, "dock-main");
            Case skipHidden = withInfo(idle, DONE, DONE);
            show(hud, dock, skipHidden);
            press(hud, dock, skipHidden, "dock-main");
            assertEquals(List.of(SKIP, DONE), ran);

            // A Mek down plans its stand from the context slot instead of running MegaMek's Get Up, which More leaves
            // out; Jump waits until it stands.
            ran.clear();
            GpuStandUp.Roll normal = new GpuStandUp.Roll(2, 7, List.of("Base\t5", "Prone\t+2"));
            GpuStandUp.Roll careful = new GpuStandUp.Roll(3, 5, List.of("Base\t5", "Careful stand\t-2"));
            Case down = prone(new GpuStandUp(false, false, false, normal, null, true, null, false), true);
            show(hud, dock, down);
            assertNull(dock.find("dock-stand-careful"), "no careful choice without TacOps careful standing");
            assertTrue(button(dock, "dock-mode-jump").isDisabled());
            assertFalse(button(dock, "dock-mode-walk").isDisabled());
            assertFalse(usable(dock).contains(GET_UP));
            press(hud, dock, down, "dock-context");
            verify(moves).toggleStand();
            assertEquals(List.of(), ran);
            // TacOps careful standing offers both stands; a Mek that can't stand has the slot and its gaits disabled.
            Case choosing = prone(new GpuStandUp(false, false, false, normal, careful, true, null, false), true);
            show(hud, dock, choosing);
            assertTrue(button(dock, "dock-stand-normal").isChecked());
            press(hud, dock, choosing, "dock-stand-careful");
            verify(moves).standCarefully(true);
            show(hud, dock, prone(new GpuStandUp(false, false, false, normal, null, true,
                  Messages.getString("GpuBoard.hud.stand.why.stuck"), false), false));
            assertEquals("Stuck: can't stand, but can turn in place.", label(dock, "dock-stand-note"));
            assertTrue(button(dock, "dock-context").isDisabled());
            assertTrue(button(dock, "dock-mode-walk").isDisabled());
            show(hud, dock, prone(new GpuStandUp(false, false, false, normal, null, false,
                  Messages.getString("GpuBoard.hud.stand.why.shutDown"), true), false));
            assertEquals("Shutdown: can't stand or turn.", label(dock, "dock-stand-note"));

            // A cleared selection or the forces overview leaves the dock no order to give.
            show(hud, dock, plan);
            dock.state().clearSelection();
            show(hud, dock, plan);
            assertNotNull(dock.find("dock-waiting"));
            assertNull(dock.find("dock-main"));
            dock.state().restoreSelection();
            dock.state().overview = true;
            show(hud, dock, plan);
            assertNull(dock.find("dock-main"));
            dock.state().overview = false;
            show(hud, dock, plan);
            assertNotNull(dock.find("dock-main"), "the plan returns with the board");

            // The head names the unit the next-unit key selects: the next own unit by id that can move, wrapping
            // round; none while only this one can.
            GpuBattleStatus.Snapshot three = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, ATLAS, 0,
                  GpuHudFixtures.unit(ATLAS, OWN, true, true), GpuHudFixtures.unit(WARHAMMER, OWN, false, true),
                  GpuHudFixtures.unit(MARAUDER, OWN, true, true), GpuHudFixtures.unit(PANTHER, OWN, true, true),
                  GpuHudFixtures.unit(TIMBER_WOLF, ENEMY, true, true));
            assertEquals(List.of(MARAUDER, ATLAS), List.of(GpuCommandDock.nextToMove(three, ATLAS).id(),
                  GpuCommandDock.nextToMove(three, PANTHER).id()));
            assertNull(GpuCommandDock.nextToMove(plan.status(), ATLAS));
        });
    }

    @Test
    void aQuestionStandsBesideItsTriggerKeepsTheKeyboardAndActsOnlyOnYes() {
        GpuHudTestStage.run(hud -> {
            Case plan = movement(atlasRoute(), ATLAS);
            for (int[] size : SIZES) {
                hud.size(size[0], size[1]);
                Dock dock = dock(hud, plan);
                show(hud, dock, plan);
                Rectangle before = bounds(dock.root());
                UiButton trigger = button(dock, "dock-hold-all");
                press(hud, dock, plan, "dock-hold-all");
                Rectangle card = bounds(dock.find("dock-confirm"));
                assertEquals(before, bounds(dock.root()), "the question leaves the dock in place");
                assertTrue(card.y >= bounds(trigger).y + trigger.getHeight(), "a second click cannot confirm");
                hud.assertLayout(dock.find("dock-confirm"));
                for (String name : List.of("dock-confirm-no", "dock-confirm-yes")) {
                    Label answer = button(dock, name).getLabel();
                    assertTrue(answer.getWidth() >= answer.getPrefWidth() - .5f, name + " is cut");
                }
                dock.dock().cancel();
                // Near the top edge the question flips below its trigger.
                dock.slot().setY(hud.height() - dock.slot().getHeight() - 10);
                hud.click(trigger);
                dock.dock().layoutConfirmation(hud.width(), hud.height());
                card = bounds(dock.find("dock-confirm"));
                assertTrue(card.y + card.height <= bounds(trigger).y);
                hud.assertLayout(dock.find("dock-confirm"));
                dock.dock().cancel();
            }

            // Cancel has the keyboard, Tab stays in the question, and the trigger, Enter and Esc close it unanswered.
            Dock dock = dock(hud, plan);
            show(hud, dock, plan);
            UiButton trigger = button(dock, "dock-hold-all");
            press(hud, dock, plan, "dock-hold-all");
            assertSame(button(dock, "dock-confirm-no"), hud.stage.getKeyboardFocus());
            hud.click(trigger);
            assertFalse(dock.dock().confirmation().isOpen());
            assertSame(trigger, hud.stage.getKeyboardFocus());
            press(hud, dock, plan, "dock-hold-all");
            hud.stage.keyDown(Keys.ENTER);
            hud.stage.keyUp(Keys.ENTER);
            assertFalse(dock.dock().confirmation().isOpen(), "Enter chooses Cancel");
            press(hud, dock, plan, "dock-hold-all");
            hud.stage.keyDown(Keys.TAB);
            assertSame(button(dock, "dock-confirm-yes"), hud.stage.getKeyboardFocus());
            hud.stage.keyDown(Keys.TAB);
            assertSame(button(dock, "dock-confirm-no"), hud.stage.getKeyboardFocus());
            hud.stage.keyDown(Keys.ESCAPE);
            assertFalse(dock.dock().confirmation().isOpen());
            assertSame(trigger, hud.stage.getKeyboardFocus());

            // Cancel and the dock's own cancel hold nothing, and another unit's turn drops the question.
            press(hud, dock, plan, "dock-hold-all", "dock-confirm-no");
            assertNull(dock.find("dock-confirm"));
            press(hud, dock, plan, "dock-hold-all");
            assertTrue(dock.dock().cancel());
            press(hud, dock, plan, "dock-hold-all");
            show(hud, dock, movement(pantherRoute(), PANTHER));
            assertNull(dock.find("dock-confirm"));
            verify(moves, never()).holdAll();
            show(hud, dock, plan);
            press(hud, dock, plan, "dock-hold-all", "dock-confirm-yes");
            verify(moves).holdAll();
            assertNull(dock.find("dock-confirm"));
        });
    }

    @Test
    void vehiclesAndVtolsGetTheGaitsAndStepperOfTheirKind() {
        GpuHudTestStage.run(hud -> {
            // A tank cruises and flanks; MegaMek lists its Jump without jump MP, so it has none, nor an elevation.
            List<BoardScene.Command> tankCommands = List.of(command("moveNext", "Next Unit", true),
                  command("moveWalk", "Walk", true), command("moveJump", "Jump", false),
                  command("moveBackUp", "Back Up", true), command("moveTurn", "Turn", true),
                  command("moveRaiseElevation", "Go Up", false), command("moveLowerElevation", "Go Down", false),
                  command("moveHullDown", "Hull Down", false), command(DONE, "Done", true),
                  command(GpuBoardActions.CLEAR_ID, "Clear", true));
            GpuMovePlan.Traits tankTraits = new GpuMovePlan.Traits(true, false, false, 0, false);
            Case tank = withPlan(traits(atlasRoute(), tankTraits), tankCommands);
            Dock dock = dock(hud, tank);
            show(hud, dock, tank);
            assertEquals(List.of("CRUISE", "FLANK", "BACK UP"), List.of(caption(dock, "dock-mode-walk"),
                  caption(dock, "dock-mode-run"), caption(dock, "dock-mode-back")));
            assertNull(dock.find("dock-mode-jump"));
            assertNull(dock.find("dock-elevation"));

            // Immobile, its gaits stay in place, disabled, each saying why instead of its MP.
            show(hud, dock, withPlan(traits(atlasRoute(), tankTraits.withHeld(new GpuMovePlan.Held("immobile",
                  null))), tankCommands));
            for (String gait : List.of("dock-mode-walk", "dock-mode-run", "dock-mode-back")) {
                assertTrue(button(dock, gait).isDisabled(), gait);
                assertEquals("immobile", button(dock, gait).details.getFirst().getText().toString(), gait);
            }

            // Walking on, before the click on its entry hex: the plan's layout, its gaits and turns held.
            GpuMovePlan.Snapshot waiting = new GpuMovePlan.Snapshot(true, false, false, ATLAS,
                  GpuMovePlan.Mode.OTHER, false, "", List.of(), List.of(), List.of(), null, 0, 0, 3,
                  EntityMovementType.MOVE_NONE, "", false, 0, 0, true, List.of(), false, false, true, Map.of(),
                  Set.of(), 0, false, false, new GpuMovePlan.Traits(true, false, false, 0, true));
            show(hud, dock, withPlan(waiting, tankCommands));
            assertTrue(button(dock, "dock-mode-walk").isDisabled());
            assertFalse(usable(dock).contains("dock.turnLeft"), "no turn before the unit enters");

            // A VTOL steps its elevation in the dock, so Go Up and Go Down leave More; it has no Jump and no context
            // slot.
            List<BoardScene.Command> vtolCommands = List.of(command("moveNext", "Next Unit", true),
                  command("moveWalk", "Walk", true), command("moveBackUp", "Back Up", true),
                  command("moveTurn", "Turn", true), command("moveRaiseElevation", "Go Up", true),
                  command("moveLowerElevation", "Go Down", false), command("moveUnjam", "Unjam", false),
                  command("moveFlee", "Flee", true), command(DONE, "Done", true),
                  command(GpuBoardActions.CLEAR_ID, "Clear", true));
            Case vtol = withPlan(traits(atlasRoute(), new GpuMovePlan.Traits(true, false, true, 3, false)),
                  vtolCommands);
            show(hud, dock, vtol);
            assertNull(dock.find("dock-mode-jump"));
            assertNull(dock.find("dock-context"));
            assertEquals("3", label(dock, "dock-elevation-value"));
            assertTrue(button(dock, "dock-go-down").isDisabled());
            press(hud, dock, vtol, "dock-go-up");
            assertEquals(List.of("moveRaiseElevation"), ran);
            assertEquals(List.of("moveFlee"), usable(dock));
        });
    }

    @Test
    void spaceFlightEntryShowsFreeFacingAndInitialVelocityBeforeTheThrustControls() {
        GpuHudTestStage.run(hud -> {
            var entry = new Coords(12, 27);
            var end = entry.translated(1, 4);
            var vector = new GpuFlight.VectorPlan(entry, end, false, true, -1);
            var space = new GpuFlight.Space(end, false, "4 NE", vector, end.translated(1), false, null, null);
            var flight = GpuHudFixtures.with(new GpuFlight(4, 4, 0, 0, 6, 9, 0), Map.of("space", space));
            var commands = List.of(command(DONE, "Move", true), command(SKIP, "Skip", true));
            var move = GpuHudFixtures.with(flight(flight, commands, false).panels().move(),
                  Map.of("facing", 1, "walkedOn", true));
            var entryCase = withPlan(move, commands);
            when(source.walkOnEntry()).thenReturn(
                  new GpuBoardSource.WalkOnEntry(ATLAS, GpuBoardSource.EntryStage.SETTING_UP, true));
            var sinks = new GpuDeploySetup.Tile("sinks", "Heat sinks", List.of("0", "1"), 1, 1,
                  GpuDeploySetup.Kind.STEP, 0, "Heat sinks switched on");
            when(source.setupChoice()).thenReturn(new GpuDeploySetup.Choice(ATLAS, List.of(sinks), 0, List.of(), ""));
            var dock = dock(hud, entryCase);
            for (int width : List.of(900, 1280, 1920)) {
                hud.size(width, width == 900 ? 600 : 720);
                show(hud, dock, entryCase);
                assertEquals("4 NE", label(dock, "dock-space-velocity"));
                assertEquals("1328", label(dock, "dock-space-thrust"));
                assertEquals("1726", label(dock, "dock-space-end"));
                assertEquals("FACE N", caption(dock, "dock-turn-left"));
                assertEquals("INITIAL VELOCITY 4", label(dock, "dock-initial-velocity"));
                assertEquals(List.of(sinks), dock.dock().more().setup());
                assertNull(dock.find("dock-space-advance"));
                Label label = dock.find("dock-initial-velocity");
                assertTrue(label.getPrefWidth() <= label.getWidth() + .5f, "Velocity clipped at " + width);
            }
            press(hud, dock, entryCase, "dock-turn-left", "dock-main");
            verify(moves).turn(-1);
            verify(source).setEntered(ATLAS, true);
            when(source.walkOnEntry()).thenReturn(
                  new GpuBoardSource.WalkOnEntry(ATLAS, GpuBoardSource.EntryStage.ENTERED, true));
            var drift = GpuHudFixtures.with(vector, Map.of("placing", false));
            var coast = GpuHudFixtures.with(flight, Map.of("space", GpuHudFixtures.with(space, Map.of("plan", drift))));
            var traits = GpuHudFixtures.with(move.traits(), Map.of("flight", coast));
            var entered = withPlan(GpuHudFixtures.with(move, Map.of("traits", traits)), commands);
            show(hud, dock, entered);
            assertNull(dock.find("dock-initial-velocity"));
            assertEquals("THRUST NE", caption(dock, "dock-space-advance"));
            press(hud, dock, entered, "dock-main");
            assertEquals(List.of(DONE), ran);
        });
    }

    @Test
    void spaceFlightShowsTheResultOfOneStepWithoutMixingDriftAndVelocity() {
        GpuHudTestStage.run(hud -> {
            var turn = new GpuFlight.Turn(true, 1, null, null);
            var end = new Coords(5, 5);
            var next = end.translated(0);
            for (boolean vector : List.of(true, false)) {
                var commands = new ArrayList<>(List.of(command(DONE, "Move", true)));
                for (MoveCommand cmd : vector ? List.of(MoveCommand.MOVE_TURN_LEFT, MoveCommand.MOVE_TURN_RIGHT,
                      MoveCommand.MOVE_THRUST) : List.of(MoveCommand.MOVE_TURN, MoveCommand.MOVE_ACC, MoveCommand.MOVE_DEC,
                      MoveCommand.MOVE_ACCELERATION, MoveCommand.MOVE_DECELERATION)) {
                    commands.add(command(cmd.getCmd(), cmd.name(), true));
                }
                commands.add(command("MoveEvadeAero", "Evade", true));
                commands.add(command("MoveLand", "Land", false));
                commands.add(command("MoveRam", "Ram", true));
                var target = new GpuFlightActions.Ram(11, "Lucifer", end, 0, 8, 42, 9, null);
                var actions = new GpuFlightActions(List.of(), ManeuverType.MAN_NONE,
                      new GpuFlightActions.Evade(false, 2, 3, false, null),
                      new GpuFlightActions.Landing(0, true, false, false, false), false, 0)
                      .withRams(new GpuFlightActions.Ramming(false, List.of(target), null));
                int left = vector ? 0 : 4;
                var space = new GpuFlight.Space(end, false, vector ? "1 N + 4 NE" : null, null, next, false,
                      vector ? null : new GpuFlight.Speed(4, 6, 2, 2), vector ? null : new GpuFlight.Speed(6, 6, 3, 3));
                var flight = new GpuFlight(5, 5, left, 1, 5, 8, left, 1, vector ? 0 : 1, turn, turn,
                      java.util.Collections.nCopies(left, new GpuFlight.Owed(end, 0, 0, GpuFlight.Mark.THRUST)), null,
                      List.of(), -1, -1, actions, null, space);
                Case shown = flight(flight, commands, true);
                Dock dock = dock(hud, shown);
                for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 } }) {
                    hud.size(size[0], size[1]);
                    show(hud, dock, shown);
                    assertEquals(vector ? "1 N + 4 NE" : "5", label(dock, "dock-space-velocity"));
                    assertEquals(vector ? "" : "4 hexes left", label(dock, "dock-space-travel"));
                    assertEquals("1 / 8", label(dock, "dock-space-thrust"));
                    assertEquals("(Safe: 5)", label(dock, "dock-space-safe"));
                    assertEquals(vector ? "Rotate: 1 thrust" : "Turn: 1 thrust", label(dock, "dock-space-turn-cost"));
                    assertEquals("0606", label(dock, "dock-space-end"));
                    assertEquals(vector, !button(dock, "dock-main").isDisabled());
                    assertNull(dock.find("dock-velocity"));
                    assertNull(dock.find("dock-elevation"));
                    assertNull(dock.find("dock-land"));
                    List<String> controls = new ArrayList<>(List.of("dock-turn-left", "dock-space-advance",
                          "dock-turn-right", "dock-main", "dock-evade"));
                    if (vector) {
                        assertNull(dock.find("dock-accelerate"));
                        controls.add("dock-ram");
                    } else {
                        assertEquals("MOVE 1 HEX", caption(dock, "dock-space-advance"));
                        assertEquals("MOVE 4 \u2191", caption(dock, "dock-secondary"));
                        assertNull(dock.find("dock-ram"));
                        assertEquals(List.of("MoveAccNext", "MoveDecNext", "MoveRam"), usable(dock));
                        controls.addAll(List.of("dock-decelerate", "dock-accelerate"));
                    }
                    for (String id : controls) {
                        Label label = button(dock, id).getLabel();
                        assertTrue(label.getPrefWidth() <= label.getWidth() + .5f, id + " clipped at " + size[0]);
                    }
                }
                press(hud, dock, shown, "dock-space-advance");
                verify(moves).advanceSpace(vector);
                if (!vector) {
                    press(hud, dock, shown, "dock-accelerate", "dock-decelerate");
                    assertEquals(List.of("MoveAccelerate", "MoveDecelerate"), ran);
                    dock.dock().more().items().stream().filter(c -> c.id().equals("MoveRam")).findFirst()
                          .orElseThrow().action().run();
                    verify(moves).ram();
                    var spent = new GpuFlight(5, 5, left, 8, 5, 8, left, 1, 1, turn, turn, flight.owed(), null,
                          List.of(), -1, -1, actions, null, space);
                    show(hud, dock, flight(spent, commands, true));
                    assertTrue(button(dock, "dock-accelerate").isDisabled());
                    assertTrue(button(dock, "dock-decelerate").isDisabled());
                    assertFalse(button(dock, "dock-space-advance").isDisabled());
                    record Progress(int moved, int left, String text) { }
                    for (var progress : List.of(new Progress(0, 1, "Must move 1 hex"), new Progress(1, 1, "1 hex left"),
                          new Progress(1, 0, "Movement complete"), new Progress(0, 0, "Stationary"))) {
                        var current = GpuHudFixtures.with(flight, Map.of("velocity", progress.left() + progress.moved(),
                              "left", progress.left(), "togo", progress.left(), "flown", progress.moved(),
                              "owed", flight.owed().subList(0, progress.left())));
                        show(hud, dock, flight(current, commands, true));
                        assertEquals(progress.text(), label(dock, "dock-space-travel"));
                    }
                }
            }
        });
    }

    @Test
    void spaceFlightShowsTheCostBeforeAccelerationAndTheConsequencesAtMaximumThrust() {
        GpuHudTestStage.run(hud -> {
            var end = new Coords(12, 4);
            var next = new Coords(12, 17);
            var commands = List.of(command(DONE, "Move", false), command("MoveAccelerate", "Accelerate", true),
                  command("MoveDecelerate", "Decelerate", false), command(MoveCommand.MOVE_TURN.getCmd(), "Turn", true),
                  command("MoveEvadeAero", "Evade", true), command("MoveRam", "Ram", false));
            var actions = new GpuFlightActions(List.of(), ManeuverType.MAN_NONE,
                  new GpuFlightActions.Evade(false, 2, 3, false, null), GpuFlightActions.Landing.NONE, false, 0);
            var first = new GpuFlight.Turn(false, 4, "Move one hex before turning.", "Move 1 hex");
            var space = new GpuFlight.Space(end, false, null, null, next, false, null,
                  new GpuFlight.Speed(10, 4, 5, 5));
            var owed = new GpuFlight.Owed(next, 0, 0, GpuFlight.Mark.NONE);
            var before = new GpuFlight(5, 9, 9, 4, 6, 9, 9, 1, 0, first, first,
                  java.util.Collections.nCopies(9, owed), null, List.of(), -1, -1, actions, null, space);
            var blocked = new GpuFlight.Turn(false, 9, "Turning costs 9 thrust; 0 left.", "Needs 9 thrust");
            var last = new GpuFlight(5, 13, 13, 8, 6, 9, 13, 1, 0, blocked, blocked,
                  java.util.Collections.nCopies(13, owed), null, List.of(), -1, -1, actions, null,
                  new GpuFlight.Space(end, false, null, null, next, false, null, new GpuFlight.Speed(14, 0, 9, 9)));
            var full = new GpuFlight(5, 14, 14, 9, 6, 9, 14, 1, 0, blocked, blocked,
                  java.util.Collections.nCopies(14, owed), null, List.of(new GpuFlight.Roll(GpuFlight.Risk.OVER_SI, 5)),
                  -1, -1, actions, null, new GpuFlight.Space(end, false, null, null, next, false, null, null));
            var check = new GpuMovePlan.Check("High G", List.of(), "7+", "Structural damage 7+");
            var plate = new GpuMovePlan.Roll(next, 0, "", "", List.of(check));
            Case changing = flight(before, commands, true);
            var spent = withPlan(GpuHudFixtures.with(flight(full, commands, true).panels().move(),
                  Map.of("rolls", List.of(plate))), commands);
            Dock dock = dock(hud, changing);
            for (int[] size : SIZES) {
                hud.size(size[0], size[1]);
                show(hud, dock, changing);
                UiButton accel = button(dock, "dock-accelerate");
                assertEquals("Move one hex before turning.", label(dock, "dock-stand-note"));
                assertEquals("Turn: 4 thrust", label(dock, "dock-space-turn-cost"));
                assertEquals(UiTheme.ACCENT, dock.find("dock-space-turn-cost").getColor());
                float y = bounds(accel).y;
                hud.move(accel);
                show(hud, dock, changing);
                String preview = label(dock, "dock-stand-note");
                assertTrue(preview.contains("Velocity 9 \u2192 10") && preview.contains("4 thrust left")
                      && preview.contains("5 thrust") && preview.contains("can't turn"), preview);
                assertEquals("Turn: 4 thrust", label(dock, "dock-space-turn-cost"));
                assertEquals(y, bounds(accel).y, .5f);
                show(hud, dock, flight(last, commands, true));
                assertTrue(label(dock, "dock-stand-note").contains("Velocity 13 \u2192 14 · 0 thrust left · Overthrust"));
                assertEquals(y, bounds(accel).y, .5f);
                show(hud, dock, spent);
                assertEquals(y, bounds(accel).y, .5f);
                assertEquals("5 \u2192 14", label(dock, "dock-space-velocity"));
                assertEquals("Must move 14 hexes", label(dock, "dock-space-travel"));
                assertEquals("9 / 9", label(dock, "dock-space-thrust"));
                assertEquals("(Safe: 6)", label(dock, "dock-space-safe"));
                assertEquals("Turn: 9 thrust", label(dock, "dock-space-turn-cost"));
                assertEquals(UiTheme.AMBER, dock.find("dock-space-turn-cost").getColor());
                assertEquals("Overthrust", label(dock, "dock-span"));
                assertNotNull(dock.find("dock-clear-route"));
                assertNotNull(dock.find("dock-more"));
                for (String id : List.of("dock-space-velocity", "dock-space-thrust", "dock-space-travel",
                      "dock-space-safe", "dock-space-turn-cost", "dock-space-end", "dock-span")) {
                    Label value = dock.find(id);
                    assertTrue(value.getPrefWidth() <= value.getWidth() + .5f, id + " clipped at " + size[0]);
                }
                var velocity = bounds(dock.find("dock-space-velocity"));
                var thrust = bounds(dock.find("dock-space-thrust"));
                var safe = bounds(dock.find("dock-space-safe"));
                var cost = bounds(dock.find("dock-space-turn-cost"));
                assertEquals(velocity.y, thrust.y, .5f);
                assertTrue(velocity.x + velocity.width < thrust.x);
                assertTrue(safe.x > thrust.x + thrust.width && safe.y >= thrust.y && safe.y < thrust.y + thrust.height);
                assertEquals(thrust.x, cost.x, 1);
                assertTrue(cost.y + cost.height <= thrust.y);
                String warning = label(dock, "dock-stand-note");
                assertTrue(warning.contains("must move straight") && warning.contains("Structural damage 7+")
                      && warning.contains("Control roll 5+ (End Phase)"), warning);
                var damaged = GpuHudFixtures.with(before, Map.of("turnRight", new GpuFlight.Turn(false, 6,
                      "Turning costs 6 thrust; 5 left.", "Needs 6 thrust")));
                show(hud, dock, flight(damaged, commands, true));
                assertEquals("Left: 4", label(dock, "dock-space-turn-cost"));
                assertEquals("Right: 6", label(dock, "dock-space-right-cost"));
                assertEquals(UiTheme.ACCENT, dock.find("dock-space-turn-cost").getColor());
                assertEquals(UiTheme.AMBER, dock.find("dock-space-right-cost").getColor());
                assertEquals(y, bounds(accel).y, .5f);
                hud.move(dock.find("dock-space-thrust"));
            }
        });
    }

    @Test
    void groundAttackUsesThePinnedOrderInsteadOfOrdinaryMoveOrFlyOn() {
        GpuHudTestStage.run(hud -> {
            var commands = List.of(command(DONE, "Move", true));
            var turn = new GpuFlight.Turn(true, 1, null, null);
            var actions = GpuFlightActions.NONE.withGround(null);
            var flight = new GpuFlight(1, 1, 0, 0, 5, 8, 0, 16, 16, turn, turn, List.of(), null, List.of(), 40, 0,
                  actions);
            Case normal = flight(flight, commands, true);
            Dock dock = dock(hud, normal);
            show(hud, dock, normal);
            press(hud, dock, normal, "dock-ground-run");
            verify(moves).groundRun();
            var attack = new AirGroundAttack(AirGroundAttack.Kind.STRAFE, 0, List.of(new Coords(4, 5)),
                  -1, -1, List.of(0, 1), List.of());
            var run = new GpuGroundRun.View(attack.kind(), 5, 5, "0506", 0, "Large Laser", "1 / 2", true, 2,
                  "2 weapons \u00b7 16 heat", "ALT 3", "Friendly at risk: Wolverine in 0506. Shift or shorten the run.",
                  true, "", Set.of(new Coords(4, 5)), attack, true, true, "Weapon Attack Phase");
            Case editing = flight(flight.withActions(actions.withGround(run)), commands, true);
            for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 } }) {
                hud.size(size[0], size[1]);
                show(hud, dock, editing);
                assertNull(dock.find("dock-accelerate"));
                assertTrue(button(dock, "dock-run-longer").isDisabled());
                assertFalse(button(dock, "dock-main").isDisabled());
                Label foot = dock.find("dock-foot");
                assertTrue(foot.getText().toString().contains(run.attackPhase()));
                assertTrue(foot.getPrefWidth() <= foot.getWidth() + .5f, "Attack phase clipped at " + size[0]);
                for (String id : List.of("dock-run-strafe", "dock-run-strike", "dock-run-altitude", "dock-run-dive",
                      "dock-run-toggle", "dock-main", "dock-secondary")) {
                    Label label = button(dock, id).getLabel();
                    assertTrue(label.getPrefWidth() <= label.getWidth() + .5f, id + " clipped at " + size[0]);
                }
            }
            press(hud, dock, editing, "dock-run-strike", "dock-run-shorter", "dock-run-toggle", "dock-main",
                  "dock-secondary");
            verify(moves).groundMode(AirGroundAttack.Kind.STRIKE);
            verify(moves).editGroundRun(GpuGroundRun.Edit.SHORTER);
            verify(moves).editGroundRun(GpuGroundRun.Edit.TOGGLE);
            verify(moves).confirmGroundRun(run);
            verify(moves).leaveGroundRun();
            assertTrue(ran.isEmpty());
        });
    }

    @Test
    void aFlightSetsItsVelocityTurnsAndActionsAndEndsThroughTheMainButton() {
        GpuHudTestStage.run(hud -> {
            // An airborne fighter that owes 40 hexes: its velocity, priced turns and actions are the dock's, not
            // More's, and it flies its whole velocity before the move can be confirmed.
            List<BoardScene.Command> commands = List.of(command("moveNext", "Next Unit", true),
                  command("moveTurn", "Turn", true), command("MoveAccelerate", "Accelerate", true),
                  command("MoveDecelerate", "Decelerate", false), command("MoveAccNext", "Accelerate next", true),
                  command("moveRaiseElevation", "Go Up", true), command("moveLowerElevation", "Go Down", true),
                  command("MoveEvadeAero", "Evade", true), command("MoveOff", "Fly Off", true),
                  command("MoveManeuver", "Maneuver", true), command("MoveLand", "Land", false),
                  command("MoveRam", "Ram", true), command(DONE, "Move", true),
                  command(GpuBoardActions.CLEAR_ID, "Clear", true));
            List<GpuFlight.Owed> owed = List.of(new GpuFlight.Owed(new Coords(4, 3), 0, 0, GpuFlight.Mark.NONE),
                  new GpuFlight.Owed(new Coords(4, 2), 0, 0, GpuFlight.Mark.FREE),
                  new GpuFlight.Owed(new Coords(4, 1), 0, 0, GpuFlight.Mark.THRUST));
            GpuFlight.Turn left = new GpuFlight.Turn(true, 1, null, null);
            GpuFlight.Turn right = new GpuFlight.Turn(false, 0, "Move 2 more hexes straight ahead before turning again.",
                  "In 2 hexes");
            GpuFlightActions.Evade evadable = new GpuFlightActions.Evade(false, 2, 3, false, null);
            List<GpuFlightActions.Maneuver> maneuvers = List.of(
                  new GpuFlightActions.Maneuver(ManeuverType.MAN_LOOP, 4, 6, "Needs velocity 4 \u00B7 now 3"),
                  new GpuFlightActions.Maneuver(ManeuverType.MAN_IMMELMAN, 4, 6, null));
            // The fighter's actions with a way to come down, or with a ram.
            Function<GpuFlightActions.Landing, GpuFlightActions> landing = down -> new GpuFlightActions(maneuvers,
                  ManeuverType.MAN_NONE, evadable, down, false, 0);
            Function<GpuFlightActions.Ramming, GpuFlightActions> ram = with -> new GpuFlightActions(maneuvers,
                  ManeuverType.MAN_NONE, evadable, GpuFlightActions.Landing.NONE, false, 0, ManeuverType.MAN_NONE,
                  with);
            Case aero = flight(new GpuFlight(3, 4, 4, 1, 5, 8, 40, 16, 24, left, right, owed, null, List.of(), 40, 2,
                  landing.apply(new GpuFlightActions.Landing(5, true, false, false, false))), commands, true);
            Dock dock = dock(hud, aero);
            List<String> row = List.of("dock-accelerate", "dock-decelerate", "dock-turn-left", "dock-turn-right",
                  "dock-maneuver", "dock-evade", "dock-land", "dock-ram");
            for (int[] size : new int[][] { { 1280, 720 }, { 1920, 1080 } }) {
                hud.size(size[0], size[1]);
                show(hud, dock, aero);
                for (String name : row) {
                    Label caption = button(dock, name).getLabel();
                    assertTrue(caption.getPrefWidth() <= caption.getWidth() + .5f,
                          name + " cuts its caption at " + size[0] + " x " + size[1]);
                }
            }
            assertNull(dock.find("dock-mode-walk"), "a flight has no gaits");
            assertEquals(List.of("dock-decelerate", "dock-turn-right", "dock-land", "dock-ram"),
                  row.stream().filter(name -> button(dock, name).isDisabled()).toList());
            assertTrue(button(dock, "dock-main").isDisabled(), "a fighter flies its whole velocity first");
            assertEquals(List.of("MoveAccNext", "MoveOff"), usable(dock));
            press(hud, dock, aero, "dock-accelerate", "dock-turn-left", "dock-secondary", "dock-main", "dock-evade",
                  "dock-ram");
            assertEquals(List.of("MoveAccelerate"), ran, "nothing to confirm while hexes are owed");
            verify(moves).turn(-1);
            verify(moves).flyOn();
            verify(moves).evade(true);
            verify(moves, never()).ram();

            // Maneuver opens its picker in the drawer: a closed maneuver plots nothing, an open one plots and closes
            // the drawer.
            press(hud, dock, aero, "dock-maneuver");
            assertTrue(dock.dock().drawer().isPicking());
            hud.click(dock.drawer().findActor("dock-maneuver-" + ManeuverType.MAN_LOOP));
            verify(moves, never()).maneuver(anyInt());
            hud.click(dock.drawer().findActor("dock-maneuver-" + ManeuverType.MAN_IMMELMAN));
            verify(moves).maneuver(ManeuverType.MAN_IMMELMAN);
            show(hud, dock, aero);
            assertFalse(dock.dock().drawer().isOpen());

            // At altitude 1 before it moves Land arms its strip.
            List<BoardScene.Command> landable = commands.stream().map(command -> command.id().equals("MoveLand")
                  ? command("MoveLand", "Land", true) : command).toList();
            List<Coords> runway = List.of(new Coords(4, 3), new Coords(4, 2), new Coords(4, 1), new Coords(4, 0),
                  new Coords(4, -1));
            GpuFlightActions.Approach clear = new GpuFlightActions.Approach(7, runway, 5, null, -1, null);
            GpuFlightActions.Landing low = new GpuFlightActions.Landing(1, true, false, false, false, clear,
                  GpuFlightActions.Approach.NONE, null);
            Case strip = flight(unmoved(left, right, owed, landing.apply(low)), landable, true);
            show(hud, dock, strip);
            var hover = inOrder(moves);
            hud.move(button(dock, "dock-land"));
            hover.verify(moves).previewFlight(ATLAS, MoveStepType.LAND);
            hud.move(button(dock, "dock-ram"));
            hover.verify(moves).previewFlight(ATLAS, null);
            hover.verify(moves).previewFlight(ATLAS, MoveStepType.RAM);
            float before = GpuHudTestStage.bounds(button(dock, "dock-land")).y;
            show(hud, dock, flight(unmoved(left, right, owed, landing.apply(low).previewLanding(MoveStepType.LAND)),
                  landable, true));
            assertEquals(before, GpuHudTestStage.bounds(button(dock, "dock-land")).y, .5f);
            assertEquals(Messages.getString("GpuBoard.hud.flight.runway", 5),
                  ((Label) dock.find("dock-flown")).getText().toString());
            press(hud, dock, strip, "dock-land");
            verify(moves).land(false);
            // With nothing plotted the main button holds the fighter through MegaMek's Skip, with no second button;
            // once plotted it confirms the move.
            List<BoardScene.Command> holdable = new ArrayList<>(landable);
            holdable.add(command(SKIP, "Skip", true));
            Case unplotted = flight(unmoved(left, right, owed, landing.apply(low)), holdable, false);
            show(hud, dock, unplotted);
            assertNull(dock.find("dock-secondary"));
            ran.clear();
            press(hud, dock, unplotted, "dock-main");
            assertEquals(List.of(SKIP), ran);
            show(hud, dock, flight(unmoved(left, right, owed, landing.apply(low)), holdable, true));
            assertEquals(UiTheme.upper(Messages.getString("GpuBoard.hud.dock.confirmMove")),
                  caption(dock, "dock-main"));

            // Only Confirm submits. Clicking the selected action again cancels, as for Ram.
            Case armed = flight(unmoved(left, right, owed, landing.apply(new GpuFlightActions.Landing(1, true, false,
                  false, false, clear, GpuFlightActions.Approach.NONE, MoveStepType.LAND))), commands, true);
            showFlightConfirmation(hud, dock, armed, "CONFIRM LANDING");
            assertTrue(button(dock, "dock-land").isChecked());
            assertNull(dock.find("dock-secondary"));
            for (String held : List.of("dock-accelerate", "dock-turn-left", "dock-evade")) {
                assertTrue(button(dock, held).isDisabled(), held + " waits while it lands");
            }
            ran.clear();
            press(hud, dock, armed, "dock-land");
            verify(moves).undo();
            assertTrue(ran.isEmpty());
            press(hud, dock, armed, "dock-main");
            assertEquals(List.of(DONE), ran);
            // A VSTOL lands on a strip or vertically: one Land slot opens the choice in the drawer, and a choice arms
            // it and closes the drawer.
            List<BoardScene.Command> vstolCommands = new ArrayList<>(landable);
            vstolCommands.add(command("MoveVLand", "Vertical Land", true));
            Case vstol = flight(unmoved(left, right, owed, landing.apply(new GpuFlightActions.Landing(1, true, true,
                  false, false, clear, new GpuFlightActions.Approach(8, List.of(new Coords(4, 3)), 1, null, -1, null),
                  null))), vstolCommands, true);
            show(hud, dock, vstol);
            assertNull(dock.find("dock-land"), "Land waits in the choice");
            press(hud, dock, vstol, "dock-landing");
            assertTrue(dock.dock().drawer().isOpen());
            hud.click(dock.drawer().findActor("dock-vertical-land"));
            verify(moves).land(true);
            assertFalse(dock.dock().drawer().isOpen());

            // While the map's click picks a ram's target Ram is pressed and the main button waits; with a target
            // it rams.
            GpuFlightActions.Ram lucifer = new GpuFlightActions.Ram(11, "Lucifer", new Coords(4, 2), 0, 8, 42, 9,
                  null);
            GpuFlightActions.Ram sparrow = new GpuFlightActions.Ram(12, "Sparrowhawk", new Coords(6, 1), 0,
                  TargetRoll.IMPOSSIBLE, 0, 0, "Target must be done with movement");
            show(hud, dock, flight(unmoved(left, right, owed, ram.apply(new GpuFlightActions.Ramming(false,
                  List.of(sparrow), null))), commands, true));
            assertTrue(button(dock, "dock-ram").isDisabled());
            float ramX = GpuHudTestStage.bounds(button(dock, "dock-ram")).x;
            show(hud, dock, flight(unmoved(left, right, owed, ram.apply(new GpuFlightActions.Ramming(false,
                  List.of(lucifer, sparrow), null))), commands, true));
            assertEquals(ramX, GpuHudTestStage.bounds(button(dock, "dock-ram")).x, .5f);
            hud.click(button(dock, "dock-ram"));
            verify(moves).ram();
            show(hud, dock, flight(unmoved(left, right, owed, ram.apply(new GpuFlightActions.Ramming(true,
                  List.of(lucifer, sparrow), null))), commands, true));
            assertTrue(button(dock, "dock-ram").isChecked() && !button(dock, "dock-ram").isDisabled(),
                  "a second click leaves the ram");
            assertTrue(button(dock, "dock-main").isDisabled());
            Case ramming = flight(unmoved(left, right, List.of(), ram.apply(new GpuFlightActions.Ramming(false,
                  List.of(), lucifer))), commands, true);
            showFlightConfirmation(hud, dock, ramming, "CONFIRM RAM · 3.5%");
            ran.clear();
            press(hud, dock, ramming, "dock-main");
            assertEquals(List.of(DONE), ran);

            // At the map's edge with velocity left the main button flies off.
            Case atEdge = flight(new GpuFlight(3, 3, 1, 0, 5, 8, 10, 16, 38, GpuFlight.Turn.NONE,
                  GpuFlight.Turn.NONE, List.of(), new GpuFlight.Exit(GpuFlight.Edge.NORTH, new Coords(4, 0), 10),
                  List.of(), -1, -1), commands, true);
            show(hud, dock, atEdge);
            press(hud, dock, atEdge, "dock-main");
            assertEquals(List.of(DONE, "MoveOff"), ran);

            // A carrier's Launch opens its form in the drawer, a row per craft, a bay without doors disabled; Launch
            // there sends every craft ticked by default.
            GpuFlightActions.Bay fighters = new GpuFlightActions.Bay(0, 1, false, 1, 2, List.of(
                  new GpuFlightActions.Craft(21, "Lucifer LCF-R16", 5, true),
                  new GpuFlightActions.Craft(22, "Lucifer LCF-R16", 5, true),
                  new GpuFlightActions.Craft(23, "Sparrowhawk SPR-H5", 5, true)));
            GpuFlightActions.Bay broken = new GpuFlightActions.Bay(-1, 3, false, 0, 0, List.of(
                  new GpuFlightActions.Craft(41, "Stuka STU-K5", 5, false)));
            Case carrier = flight(new GpuFlight(2, 2, 0, 0, 3, 5, 0, 16, 32, GpuFlight.Turn.NONE,
                  GpuFlight.Turn.NONE, List.of(), null, List.of(), 400, 0, new GpuFlightActions(List.of(),
                  ManeuverType.MAN_NONE, GpuFlightActions.Evade.NONE, GpuFlightActions.Landing.NONE, true, 6,
                  ManeuverType.MAN_NONE, GpuFlightActions.Ramming.NONE, new GpuFlightActions.Launching(
                  List.of(fighters, broken), List.of(), 2, 5, false, null))), List.of(
                  command("moveNext", "Next Unit", true), command("MoveLaunch", "Launch", true),
                  command(DONE, "Move", true)), true);
            show(hud, dock, carrier);
            assertTrue(UiTestStage.texts(dock.root()).contains("3 control rolls · Door damage: 1 in 36 per check"));
            press(hud, dock, carrier, "dock-launch");
            assertTrue(dock.drawer().<UiButton>findActor("dock-launch-craft-41").isDisabled(), "no doors left");
            Label risk = dock.drawer().findActor("dock-launch-risk-1");
            assertTrue(risk.getText().toString().contains("1 in 36"));
            assertTrue(risk.getPrefWidth() <= risk.getWidth() + .5f, "Door damage warning must fit");
            hud.click(dock.drawer().findActor("dock-launch-craft-23"));
            assertFalse(risk.getText().toString().contains("1 in 36"));
            hud.click(dock.drawer().findActor("dock-launch-craft-23"));
            hud.click(dock.drawer().findActor("dock-launch-go"));
            verify(moves).launch(Map.of(0, List.of(21, 22, 23)), Map.of());

            // A spheroid in atmosphere has no velocity to change: its free turns take the row.
            GpuFlight.Turn free = new GpuFlight.Turn(true, 0, null, null);
            show(hud, dock, flight(new GpuFlight(2, 0, 0, 0, 3, 5, 0, 16, 0, free, free, List.of(), null, List.of(),
                  400, 0, GpuFlightActions.NONE, new GpuFlight.Spheroid(8, true)), commands, true));
            assertNull(dock.find("dock-accelerate"));
            assertFalse(button(dock, "dock-turn-left").isDisabled());
        });
    }

    @Test
    void theWeaponDeclarationAsksBeforeATwistClearsItsAttacksAndFiresHoldsOrResolves() {
        GpuHudTestStage.run(hud -> {
            Case weapons = weapons(2, true, true);
            Dock dock = dock(hud, weapons);
            show(hud, dock, weapons);
            assertEquals(List.of("ATLAS \u00B7 5 WEAPON ATTACKS \u00B7 2 TARGETS", "4 more units to declare",
                  "FIRE WEAPONS"), List.of(label(dock, "dock-title"), label(dock, "dock-foot"),
                  caption(dock, "dock-main")));
            // A twist clears the queued attacks, so it asks first: Keep attacks and Esc keep them.
            press(hud, dock, weapons, "dock-twist-left");
            assertEquals("Twisting clears 5 queued attacks.", label(dock, "dock-confirm-text"));
            press(hud, dock, weapons, "dock-confirm-no");
            assertNull(dock.find("dock-confirm"));
            dock.dock().twist(1);
            assertTrue(dock.dock().cancel());
            assertFalse(dock.dock().cancel());
            verify(fire, never()).twist(anyInt());
            press(hud, dock, weapons, "dock-twist-left", "dock-confirm-yes");
            verify(fire).twist(-1);
            // The question goes once nothing is queued any more; at the twist limit the key only says so.
            dock.dock().twist(1);
            show(hud, dock, weapons(orders(0, 0, 0, "", true, true, 5, 0)));
            assertNull(dock.find("dock-confirm"));
            show(hud, dock, weapons(2, false, true));
            dock.dock().twist(-1);
            verify(toasts).post(ToastLevel.INFO, "Torso twist limit reached");
            assertFalse(dock.dock().cancel());

            // Clear drops the orders and the armed weapon; the main button fires through MegaMek's Done.
            show(hud, dock, weapons);
            dock.state().armedWeapon = 3;
            press(hud, dock, weapons, "dock-clear", "dock-main");
            verify(fire).clearAll();
            assertEquals(-1, dock.state().armedWeapon);
            assertEquals(List.of(DONE), ran);
            // Resolve phase tells of the four other units first; Cancel resolves nothing.
            press(hud, dock, weapons, "dock-resolve");
            assertEquals("Resolve now: 4 other units declare saved drafts on your next turns; units without a draft"
                  + " hold fire.", label(dock, "dock-confirm-text"));
            press(hud, dock, weapons, "dock-confirm-no");
            verify(fire, never()).resolvePhase();
            press(hud, dock, weapons, "dock-resolve", "dock-confirm-yes");
            verify(fire).resolvePhase();

            // Without orders the main button holds fire: MegaMek's Skip, or its Done while Skip is hidden. The last
            // unit to declare resolves at once.
            ran.clear();
            Case holding = weapons(orders(0, 0, 0, "", true, true, 1, 0));
            show(hud, dock, holding);
            assertEquals(List.of("ATLAS \u00B7 0 WEAPON ATTACKS", "HOLD FIRE"),
                  List.of(label(dock, "dock-title"), caption(dock, "dock-main")));
            assertTrue(button(dock, "dock-clear").isDisabled());
            press(hud, dock, holding, "dock-main", "dock-resolve");
            assertNull(dock.find("dock-confirm"));
            verify(fire, times(2)).resolvePhase();
            Case skipHidden = weapons(orders(0, 0, 0, "", true, true, 1, 0), false);
            show(hud, dock, skipHidden);
            press(hud, dock, skipHidden, "dock-main");
            assertEquals(List.of(SKIP, DONE), ran);
            // While the phase resolves, Resolve is off and Stop ends it.
            Case resolving = weapons(orders(2, 1, 0, "", true, true, 3, 3));
            show(hud, dock, resolving);
            assertTrue(button(dock, "dock-resolve").isDisabled());
            press(hud, dock, resolving, "dock-stop");
            verify(fire).stopResolve();

            // More holds the unit's record and MegaMek's other firing commands, which run from it.
            show(hud, dock, weapons);
            assertEquals(List.of(List.of("Unit record"), List.of("Flip Arms", "Find Club")),
                  Stream.of(dock.dock().more().items(), dock.dock().more().commands())
                        .map(list -> list.stream().map(BoardScene.Command::label).toList()).toList());
            ran.clear();
            press(hud, dock, weapons, "dock-more");
            assertNull(dock.drawer().findActor("dock-more-fireFindClub"), "the drawer lists only what can be used");
            hud.click(dock.drawer().findActor("dock-more-fireFlipArms"));
            assertEquals(List.of("fireFlipArms"), ran);
        });
    }

    /**
     * The same declaration over the real FiringDisplay and its fire orders: Clear empties the queue, Twist anyway
     * twists and the display clears the queue, the main button fires the queued weapons through MegaMek's Done, and on
     * the last own unit's turn it holds fire through MegaMek's Skip.
     */
    @Test
    void theWeaponDeclarationClearsTwistsFiresAndHoldsThroughTheFiringDisplay() throws Exception {
        try (GpuFiringFixture firing = GpuFiringFixture.firing()) {
            Entity sagittaire = GpuFireDraftsTest.own(firing);
            // The fixture's local player has the first and the third turn, its enemy the second.
            GpuFireDraftsTest.scriptTurns(firing, 0, 2, 0);
            int cannon = GpuFiringFixture.eqNum(firing, "AC/20", Mek.LOC_RIGHT_TORSO);
            int laser = GpuFiringFixture.eqNum(firing, "Medium Laser", Mek.LOC_LEFT_ARM);
            TargetKey ahead = TargetKey.unit(firing.ahead.getId());
            GpuBattleStatus.Snapshot atlasTurn = status(GamePhase.FIRING, true, ATLAS, 0);
            GpuHudTestStage.run(hud -> {
                Dock dock = dock(hud, firing.board.source);
                GpuFiringFixture.command(firing, fire -> fire.assign(cannon, ahead));
                GpuFiringFixture.command(firing, fire -> fire.assign(laser, ahead));
                Case orders = settled(firing, atlasTurn);
                show(hud, dock, orders);
                assertEquals(List.of("AC/20 RT@42", "Medium Laser LA@42"), GpuFiringFixture.queue(firing));
                press(hud, dock, orders, "dock-clear");
                settled(firing, atlasTurn);
                assertEquals(List.of(), GpuFiringFixture.queue(firing));

                // Keep attacks keeps the queue; Twist anyway twists the torso as far as the Atlas can.
                GpuFiringFixture.command(firing, fire -> fire.assign(cannon, ahead));
                orders = settled(firing, atlasTurn);
                show(hud, dock, orders);
                press(hud, dock, orders, "dock-twist-left", "dock-confirm-no");
                settled(firing, atlasTurn);
                assertEquals(List.of("AC/20 RT@42"), GpuFiringFixture.queue(firing));
                press(hud, dock, orders, "dock-twist-left", "dock-confirm-yes");
                Case twisted = settled(firing, atlasTurn);
                show(hud, dock, twisted);
                assertEquals(List.of(), GpuFiringFixture.queue(firing));
                assertEquals(List.of("LEFT", "HOLD FIRE"),
                      List.of(label(dock, "dock-torso-value"), caption(dock, "dock-main")));
                assertTrue(button(dock, "dock-twist-left").isDisabled());
                // With nothing queued the twist back asks nothing; the cannon bears again and the main button fires.
                press(hud, dock, twisted, "dock-twist-right");
                GpuFiringFixture.command(firing, fire -> fire.assign(cannon, ahead));
                Case queued = settled(firing, atlasTurn);
                show(hud, dock, queued);
                press(hud, dock, queued, "dock-main");
                settled(firing, atlasTurn);
                assertEquals(List.of("AC/20 RT@42"), GpuFiringFixture.sent(firing, ATLAS));

                // The opponent's turn, then the Sagittaire's, the last unit to declare.
                GpuFireDraftsTest.nextTurn(firing, firing.attacker);
                GpuFireDraftsTest.nextTurn(firing);
                Case last = settled(firing, status(GamePhase.FIRING, true, sagittaire.getId(), 2));
                show(hud, dock, last);
                assertEquals("HOLD FIRE", caption(dock, "dock-main"));
                press(hud, dock, last, "dock-main");
                settled(firing, atlasTurn);
                assertEquals(List.of(), GpuFiringFixture.sent(firing, sagittaire.getId()));
            });
        }
    }

    @Test
    void physicalAttacksDeclareTheChosenLimbsAndAQuadKicksWithAllFour() {
        GpuHudTestStage.run(hud -> {
            // An unavailable option cannot be chosen; a kick declares alone, and the second button attacks nothing.
            Case kick = physicalTurn(false);
            Dock dock = dock(hud, kick);
            show(hud, dock, kick);
            press(hud, dock, kick, "dock-option-punchLeft");
            assertTrue(button(dock, "dock-main").isDisabled());
            press(hud, dock, kick, "dock-option-kickLeft");
            assertEquals("DECLARE KICK", caption(dock, "dock-main"));
            press(hud, dock, kick, "dock-main", "dock-secondary");
            verify(physical).declare(List.of("kickLeft"));
            assertEquals(List.of(SKIP), ran);
            // Both punches declare together; a kick chosen after them replaces them.
            Case punches = physicalTurn(true);
            show(hud, dock, punches);
            press(hud, dock, punches, "dock-option-punchLeft", "dock-option-punchRight");
            assertEquals("DECLARE PUNCHES", caption(dock, "dock-main"));
            press(hud, dock, punches, "dock-main", "dock-option-kickRight", "dock-main");
            verify(physical).declare(List.of("punchLeft", "punchRight"));
            verify(physical).declare(List.of("kickRight"));

            // A quad cannot punch: its four kicks fill the row and the punches move to More with their reason, where
            // Dodge and the explosives stay MegaMek's commands.
            Case quad = quad();
            show(hud, dock, quad);
            assertEquals(List.of("dock-option-kickLeft", "dock-option-kickRight", "dock-option-muleKickRight",
                  "dock-option-muleKickLeft"), names(dock.root(), "dock-option-"));
            GpuCommandDock.More more = dock.dock().more();
            assertEquals(List.of("Punch L", "Punch R", "Unit record"), more.items().stream()
                  .map(BoardScene.Command::label).toList());
            assertEquals(List.of("Attacker is a quad", "Attacker is a quad"), more.items().subList(0, 2).stream()
                  .map(BoardScene.Command::detail).toList());
            assertEquals(List.of("Dodge", "Lay explosives"), more.commands().stream()
                  .map(BoardScene.Command::label).toList());

            // No adjacent enemy: the main button ends the turn without an attack, and More keeps Dodge in reach.
            ran.clear();
            Case none = noPhysical();
            show(hud, dock, none);
            press(hud, dock, none, "dock-main", "dock-more");
            hud.click(dock.drawer().findActor("dock-more-dodge"));
            assertEquals(List.of(SKIP, "dodge"), ran);
        });
    }

    @Test
    void reportsOtherPlayersTurnsAndPlainPhasesOfferOnlyTheirOwnCommands() {
        GpuHudTestStage.run(hud -> {
            // Initiative: the result names the local side "you"; the reroll shows only while MegaMek offers it.
            Dock dock = dock(hud, initiative(false));
            show(hud, dock, initiative(false));
            assertEquals("Princess won \u00B7 you move first", label(dock, "dock-span"));
            assertNull(dock.find("dock-secondary"));
            show(hud, dock, initiative(true));
            press(hud, dock, initiative(true), "dock-secondary", "dock-main");
            assertEquals(List.of(REROLL, DONE), ran);

            // Another player's turn: a hold and an auto-declaration count down and stop through their own service;
            // the own focus unit's draft shows read-only in the foot.
            Case hold = opponent(GamePhase.MOVEMENT, GpuMovePlan.Snapshot.idle(2), GpuFireOrders.Snapshot.EMPTY);
            show(hud, dock, hold);
            assertEquals("Holding \u00B7 2 remaining", label(dock, "dock-span"));
            press(hud, dock, hold, "dock-stop");
            verify(moves).stopHolding();
            Case declaring = opponent(GamePhase.FIRING, GpuMovePlan.Snapshot.EMPTY,
                  GpuFireOrders.Snapshot.idle(Map.of(ATLAS, 1), 3));
            show(hud, dock, declaring);
            assertEquals("Auto-declaring \u00B7 3 remaining", label(dock, "dock-span"));
            press(hud, dock, declaring, "dock-stop");
            verify(fire).stopResolve();
            show(hud, dock, opponent(GamePhase.FIRING, GpuMovePlan.Snapshot.EMPTY, draft(2)));
            assertEquals(List.of("PRINCESS TURN", "Timber Wolf", "Atlas \u00B7 2 weapon attacks"),
                  List.of(label(dock, "dock-title"), label(dock, "dock-span"), label(dock, "dock-foot-bold")));
            assertNull(dock.find("dock-stop"));

            // A phase without its own dock shows MegaMek's first available commands in its order and Done under
            // MegaMek's label; the rest wait in More. A ground unit faces on the board instead.
            ran.clear();
            Case deploy = deployment();
            show(hud, dock, deploy);
            assertEquals(List.of("dock-command-deployUnload", "dock-command-deployDock"),
                  names(dock.root(), "dock-command-"));
            assertEquals("DEPLOY", caption(dock, "dock-main"));
            press(hud, dock, deploy, "dock-command-deployUnload", "dock-main");
            assertEquals(List.of("deployUnload", DONE), ran);
            assertTrue(usable(dock).contains("deployRemove"));
            assertFalse(usable(dock).contains("dock.turnLeft") || usable(dock).contains("dock.turnRight"));
            assertFalse(usable(dock).contains("deployTurn"));
            // A Done that also skips shows once.
            show(hud, dock, withInfo(nonPlanner(), DONE, DONE));
            assertNull(dock.find("dock-secondary"));
            assertEquals("MOVE", caption(dock, "dock-main"));
        });
    }

    @Test
    void setupTilesSetTheStartingChoicesInDeploymentAndBeforeAWalkOnUnitEnters() {
        GpuHudTestStage.run(hud -> {
            GpuDeploySetup.Tile stance = new GpuDeploySetup.Tile("stance", "Stance", List.of("Standing", "Prone"), 0, 0,
                  GpuDeploySetup.Kind.PICK, 0, "How the unit starts out");
            GpuDeploySetup.Tile sinks = new GpuDeploySetup.Tile("sinks", "Heat sinks",
                  List.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10"), 8, 10, GpuDeploySetup.Kind.STEP, 0,
                  "Heat sinks switched on");
            GpuDeploySetup.Tile capacitor = new GpuDeploySetup.Tile("equip-3", "PPC capacitor",
                  List.of("Off", "Charge"), 1, 0, GpuDeploySetup.Kind.TOGGLE, 0, "Charged before the game");
            GpuDeploySetup.Tile ecm = new GpuDeploySetup.Tile("equip-7", "Guardian ECM", List.of("ECM", "ECCM", "Off"),
                  0, 0, GpuDeploySetup.Kind.PICK, 2, "The suite's mode");
            GpuDeploySetup.Tile power = new GpuDeploySetup.Tile("power", "Power", List.of("On", "Shut down"), 0, 0,
                  GpuDeploySetup.Kind.TOGGLE, 1, "Start the battle shut down");
            GpuDeploySetup.Tile searchlight = new GpuDeploySetup.Tile("light", "Searchlight", List.of("Off", "On"), 0,
                  0, GpuDeploySetup.Kind.TOGGLE, 0, "Lit from the start");
            when(source.setupChoice()).thenReturn(new GpuDeploySetup.Choice(ATLAS,
                  List.of(stance, sinks, capacitor, ecm, power, searchlight), 2,
                  List.of("PPC capacitor +5 heat each turn"), "2 CHANGES"));
            // Deployment: the tiles take the command row, a toggle sets its other state, and the tile that does not
            // fit is a setup tile in More, which stays open when it is clicked.
            Case deploy = deployment();
            Dock dock = dock(hud, deploy);
            show(hud, dock, deploy);
            assertEquals(List.of("dock-setup-stance", "dock-setup-sinks", "dock-setup-equip-3",
                  "dock-setup-equip-7", "dock-setup-power"), names(dock.root(), "dock-setup-"));
            assertTrue(names(dock.root(), "dock-command-").isEmpty());
            assertEquals(List.of(searchlight), dock.dock().more().setup());
            press(hud, dock, deploy, "dock-setup-equip-3", "dock-setup-power", "dock-more");
            hud.click(dock.drawer().findActor("dock-more-setup-light"));
            verify(source).setSetup(ATLAS, "equip-3", 0);
            verify(source).setSetup(ATLAS, "power", 1);
            verify(source).setSetup(ATLAS, "light", 1);
            assertTrue(dock.dock().drawer().isOpen());
            hud.click(dock.drawer().findActor("dock-more-close"));
            // The heat sinks open a slider that sets each whole count as it is reached.
            press(hud, dock, deploy, "dock-setup-sinks");
            Slider slider = hud.stage.getRoot().findActor("setup-sinks-slider");
            assertEquals(8, slider.getValue(), 0.001f);
            slider.setValue(5);
            verify(source).setSetup(ATLAS, "sinks", 5);
            assertEquals("5 / 10", hud.stage.getRoot().<Label>findActor("setup-sinks-value").getText().toString());

            // A walk-on unit sets up its entry before it moves: its tiles, Enter and the way back off the board, no
            // gait. Entered, it plans its move and can return to the setup.
            when(source.setupChoice()).thenReturn(new GpuDeploySetup.Choice(ATLAS, List.of(sinks, power), 0,
                  List.of(), ""));
            when(source.walkOnEntry()).thenReturn(
                  new GpuBoardSource.WalkOnEntry(ATLAS, GpuBoardSource.EntryStage.SETTING_UP, true));
            Case entry = movement(atlasRoute(), ATLAS);
            dock = dock(hud, entry);
            show(hud, dock, entry);
            assertEquals(List.of("dock-setup-sinks", "dock-setup-power"), names(dock.root(), "dock-setup-"));
            assertNull(dock.find("dock-mode-back"));
            press(hud, dock, entry, "dock-setup-power", "dock-secondary", "dock-main");
            verify(source, times(2)).setSetup(ATLAS, "power", 1);
            verify(moves).clearOrWithdraw();
            verify(source).setEntered(ATLAS, true);
            when(source.setupChoice()).thenReturn(null);
            when(source.walkOnEntry()).thenReturn(
                  new GpuBoardSource.WalkOnEntry(ATLAS, GpuBoardSource.EntryStage.ENTERED, true));
            show(hud, dock, entry);
            assertTrue(names(dock.root(), "dock-setup-").isEmpty());
            assertNotNull(dock.find("dock-mode-back"));
            press(hud, dock, entry, "dock-entry-setup");
            verify(source).setEntered(ATLAS, false);
        });
    }

    @Test
    void theTransportPlaysPausesStepsReplaysAndSkipsThroughThePlaybackHistory() {
        GpuHudTestStage.run(hud -> {
            // The board has presented the Atlas's volley of four and the player paused.
            Case paused = playback(GamePhase.FIRING_REPORT, round(), landed(4));
            Dock dock = dock(hud, paused);
            GpuPlaybackHistory history = dock.state().history;
            show(hud, dock, paused);
            assertEquals(List.of("WEAPON FIRE \u00B7 4 / 29 RESOLVED", "Paused", "PLAY", "SKIP TO RESULTS"),
                  List.of(label(dock, "dock-title"), label(dock, "dock-span"), caption(dock, "dock-play"),
                        caption(dock, "dock-main")));
            // The foot names the event under the cursor.
            assertEquals("Atlas \u2192 King Crab \u00B7 Medium Laser LA \u00B7 HIT \u00B7 5 damage",
                  label(dock, "dock-foot"));
            // Play resumes and pauses; the previous event moves the review cursor back among the presented steps.
            press(hud, dock, paused, "dock-play");
            assertFalse(history.paused());
            assertEquals("PAUSE", caption(dock, "dock-play"));
            press(hud, dock, paused, "dock-play", "dock-previous");
            assertTrue(history.paused());
            assertEquals(history.played().get(2), history.current());
            assertEquals(List.of(Messages.getString("GpuBoard.hud.dock.reviewable", 3, 4),
                  "Atlas \u2192 Locust \u00B7 Medium Laser LA \u00B7 MISS"),
                  List.of(label(dock, "dock-counter"), label(dock, "dock-foot")));

            // Skip to results presents every attack at once; only then does the main button continue to the next
            // phase.
            press(hud, dock, paused, "dock-main");
            history.advance(0, ignored -> true);
            show(hud, dock, paused);
            assertFalse(history.running());
            assertEquals(List.of("WEAPON FIRE \u00B7 29 / 29 RESOLVED", "CONTINUE \u00B7 PHYSICAL"),
                  List.of(label(dock, "dock-title"), caption(dock, "dock-main")));
            assertEquals(List.of(), ran);
            // Replay plays the presented steps again; Follow camera is the camera's flag.
            press(hud, dock, paused, "dock-replay");
            assertTrue(history.replaying());
            boolean follow = dock.camera().animateCombatPlayback;
            press(hud, dock, paused, "dock-play", "dock-follow", "dock-main");
            assertFalse(history.replaying());
            assertEquals(!follow, dock.camera().animateCombatPlayback);
            assertEquals(List.of(DONE), ran);

            // The round's review, its cursor on the second of the round's steps, readies the next round.
            ran.clear();
            Case review = playback(GamePhase.END_REPORT, round(), GpuCommandDockTest::secondStep);
            dock = dock(hud, review);
            show(hud, dock, review);
            assertEquals(List.of("ROUND 3 REVIEW", "READY FOR NEXT ROUND",
                  Messages.getString("GpuBoard.hud.dock.reviewable", 2, 31)),
                  List.of(label(dock, "dock-title"), caption(dock, "dock-main"), label(dock, "dock-counter")));
            press(hud, dock, review, "dock-main");
            assertEquals(List.of(DONE), ran);
            // A piloting roll names its unit alone.
            dock.state().history.reviewTo(dock.state().history.played().get(29));
            show(hud, dock, review);
            assertEquals("King Crab \u00B7 PASSED \u00B7 took 20+ damage", label(dock, "dock-foot"));
        });
    }

    @Test
    void aGameOnlyBotsPlayOffersPauseAndOneRequestForVictory() {
        GpuHudTestStage.run(hud -> {
            GpuPlayers.Pause running = new GpuPlayers.Pause(true, false);
            Case game = watching(running, GpuPlayers.Victory.NONE);
            Dock dock = dock(hud, game);
            show(hud, dock, game);
            assertNull(dock.find("dock-waiting"), "the game's own controls replace the waiting box");
            assertNull(dock.find("dock-more"));
            assertEquals(List.of("PRINCESS IS MOVING", "PAUSE GAME", "REQUEST VICTORY\u2026"),
                  List.of(label(dock, "dock-title"), caption(dock, "dock-main"), caption(dock, "dock-secondary")));
            press(hud, dock, game, "dock-main", "dock-secondary");
            verify(players).togglePause();
            verify(players).requestVictory();
            show(hud, dock, watching(new GpuPlayers.Pause(true, true), GpuPlayers.Victory.NONE));
            assertEquals(List.of("GAME PAUSED", "CONTINUE"),
                  List.of(label(dock, "dock-title"), caption(dock, "dock-main")));

            // A request is made once: the foot says when it comes and who still has to concede, and a request that
            // lapsed can be made again.
            show(hud, dock, watching(running, new GpuPlayers.Victory(4, false, List.of("Enemy Lance"),
                  List.of("Clan Wolf"))));
            assertTrue(button(dock, "dock-secondary").isDisabled());
            assertEquals(List.of("Victory when round 4 ends, if Clan Wolf concedes", "Enemy Lance conceded"),
                  List.of(label(dock, "dock-foot"), label(dock, "dock-conceded")));
            show(hud, dock, watching(running, new GpuPlayers.Victory(4, true, List.of(), List.of("Clan Wolf"))));
            assertFalse(button(dock, "dock-secondary").isDisabled());
            assertEquals("Clan Wolf didn't concede. The battle goes on.", label(dock, "dock-foot"));

            // A player with units waits for the other side's turn as in any game.
            show(hud, dock, opponent(GamePhase.MOVEMENT, GpuMovePlan.Snapshot.EMPTY, GpuFireOrders.Snapshot.EMPTY));
            assertNotNull(dock.find("dock-waiting"));
        });
    }

    // ------------------------------------------------------------------ cases

    /** Round 3's initiative report, Princess 10 against 3, the local side moving first. */
    private Case initiative(boolean reroll) {
        List<GpuBattleStatus.InitiativeSide> sides = List.of(new GpuBattleStatus.InitiativeSide("Player",
                    PlayerColour.BLUE.getColour().getRGB(), OWN, 3, 3, 0, List.of(2, 1), List.of(),
                    List.of(GpuHudFixtures.LOCAL_PLAYER)),
              new GpuBattleStatus.InitiativeSide("Princess", PlayerColour.RED.getColour().getRGB(), ENEMY, 10, 10, 0,
                    List.of(5, 5), List.of(), List.of(GpuHudFixtures.ENEMY_PLAYER)));
        GpuBattleStatus.Snapshot status = new GpuBattleStatus.Snapshot(ROSTER.round(), GamePhase.INITIATIVE_REPORT,
              false, ROSTER.localPlayerId(), Entity.NONE, ROSTER.turns(), 0, ROSTER.units(), sides, false);
        List<BoardScene.Command> commands = new ArrayList<>(List.of(command(DONE, "Done", true)));
        if (reroll) {
            commands.add(command(REROLL, "Reroll Initiative", true));
        }
        return new Case(status, panels(info(), GpuMovePlan.Snapshot.EMPTY, GpuFireOrders.Snapshot.EMPTY,
              GpuPhysicalOptions.Snapshot.EMPTY), commands);
    }

    /** The local movement turn of {@code actor} with the plan, or with nothing planned for an inactive one. */
    private Case movement(GpuMovePlan.Snapshot plan, int actor) {
        return new Case(status(GamePhase.MOVEMENT, true, actor, 0), panels(info(),
              plan.active() ? plan : unplanned(GpuMovePlan.Mode.AUTO), GpuFireOrders.Snapshot.EMPTY,
              GpuPhysicalOptions.Snapshot.EMPTY), moveCommands());
    }

    /** The Atlas's local movement turn with another plan and commands. */
    private Case withPlan(GpuMovePlan.Snapshot move, List<BoardScene.Command> commands) {
        return new Case(status(GamePhase.MOVEMENT, true, ATLAS, 0), panels(info(), move,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY), commands);
    }

    /** The Atlas's plan without a route in {@code mode}, which is explicit unless automatic. */
    private static GpuMovePlan.Snapshot unplanned(GpuMovePlan.Mode mode) {
        return new GpuMovePlan.Snapshot(true, true, false, ATLAS, mode, mode != GpuMovePlan.Mode.AUTO, "",
              List.of(), List.of(), List.of(), null, 0, 0, 3, EntityMovementType.MOVE_NONE, "", false, 0, 0, true,
              List.of(), false, false, true, Map.of(), Set.of(), 0, false);
    }

    /** The Atlas walks two hexes north, 2 of 3 MP, chosen by the planner. */
    private static GpuMovePlan.Snapshot atlasRoute() {
        return plan(ATLAS, GpuMovePlan.Band.WALK, 2, 3, "walk", 0, 1, List.of());
    }

    /** The Panther runs to the north-east over one pinned waypoint, 5 of 6 MP. */
    private static GpuMovePlan.Snapshot pantherRoute() {
        return plan(PANTHER, GpuMovePlan.Band.RUN, 5, 6, "run", 1, 2, List.of(new Coords(17, 12)));
    }

    private static GpuMovePlan.Snapshot plan(int unit, GpuMovePlan.Band band, int cost, int budget, String type,
          int facing, int heat, List<Coords> pins) {
        List<GpuMovePlan.Step> route = IntStream.range(0, cost).mapToObj(step -> new GpuMovePlan.Step(
              new Coords(14, 12 - step), 0, 0, facing, band, false)).toList();
        List<GpuMovePlan.Step> pinned = pins.stream()
              .map(hex -> new GpuMovePlan.Step(hex, 0, 0, facing, band, false)).toList();
        return new GpuMovePlan.Snapshot(true, true, false, unit, GpuMovePlan.Mode.AUTO, false, "", route, List.of(),
              pinned, route.getLast().coords(), facing, cost, budget, EntityMovementType.MOVE_WALK, type, true, heat, 0,
              true, List.of(), true, true, true, Map.of(), Set.of(), 0, false);
    }

    /** The plan with {@code traits}: the unit's kind, gaits and elevation. */
    private static GpuMovePlan.Snapshot traits(GpuMovePlan.Snapshot p, GpuMovePlan.Traits traits) {
        return new GpuMovePlan.Snapshot(p.active(), p.planner(), p.external(), p.entityId(), p.mode(), p.explicit(),
              p.gearLabel(), p.route(), p.hover(), p.pins(), p.destination(), p.facing(), p.cost(), p.budget(),
              p.type(), p.typeLabel(), p.auto(), p.heat(), p.tmm(), p.legal(), p.warnings(), p.canUndo(), p.canPin(),
              p.facingMatters(), p.envelope(), p.mounts(), p.holdingRemaining(), p.cancellable(), p.walkedOn(),
              traits);
    }

    /** The Atlas down without a route, with {@code stand} and MegaMek's Get Up, available or not. */
    private Case prone(GpuStandUp stand, boolean getUp) {
        List<BoardScene.Command> commands = new ArrayList<>(moveCommands());
        commands.add(command(GET_UP, "Get Up", getUp));
        return withPlan(traits(unplanned(GpuMovePlan.Mode.AUTO), GpuMovePlan.Traits.MEK.withStand(stand)), commands);
    }

    /** A fighter plotting {@code flight}; {@code plotted} false leaves nothing to undo, as before it moves. */
    private Case flight(GpuFlight flight, List<BoardScene.Command> commands, boolean plotted) {
        return withPlan(new GpuMovePlan.Snapshot(true, false, false, ATLAS, GpuMovePlan.Mode.OTHER, false, "",
              List.of(), List.of(), List.of(), null, 0, 1, 5, EntityMovementType.MOVE_NONE, "", false, 0, 0, true,
              List.of(), plotted, false, true, Map.of(), Set.of(), 0, true, false,
              new GpuMovePlan.Traits(false, false, flight.space() == null, flight.space() == null ? 5 : 0, false, flight)), commands);
    }

    /** A fighter at velocity 3 that has yet to fly its 48 hexes, with these turns, owed hexes and actions. */
    private static GpuFlight unmoved(GpuFlight.Turn left, GpuFlight.Turn right, List<GpuFlight.Owed> owed,
          GpuFlightActions actions) {
        return new GpuFlight(3, 3, 0, 0, 5, 8, 48, 16, 0, left, right, owed, null, List.of(), 40, 0, actions);
    }

    /** Princess acts with the identified Timber Wolf in {@code phase}. */
    private Case opponent(GamePhase phase, GpuMovePlan.Snapshot move, GpuFireOrders.Snapshot orders) {
        return new Case(opponentTurn(phase), panels(info(), move, orders, GpuPhysicalOptions.Snapshot.EMPTY),
              List.of());
    }

    /** The roster's round 3 on Princess's turn with the Timber Wolf. */
    private static GpuBattleStatus.Snapshot opponentTurn(GamePhase phase) {
        List<GpuBattleStatus.Slot> turns = new ArrayList<>(ROSTER.turns());
        GpuBattleStatus.Slot second = turns.get(1);
        turns.set(1, new GpuBattleStatus.Slot(second.playerId(), second.playerName(), second.rgb(), ENEMY,
              TIMBER_WOLF));
        return new GpuBattleStatus.Snapshot(ROSTER.round(), phase, false, ROSTER.localPlayerId(), Entity.NONE, turns,
              1, ROSTER.units(), List.of(), false);
    }

    /** Princess's movement turn in a game only bots play, with its pause and the local player's victory request. */
    private Case watching(GpuPlayers.Pause pause, GpuPlayers.Victory victory) {
        GpuHudData panels = panels(info(), GpuMovePlan.Snapshot.EMPTY, GpuFireOrders.Snapshot.EMPTY,
              GpuPhysicalOptions.Snapshot.EMPTY);
        return new Case(opponentTurn(GamePhase.MOVEMENT), new GpuHudData(panels.phase(), panels.move(),
              panels.fire(), panels.physical(), panels.record(), panels.preview(), panels.chat(), panels.toasts(),
              panels.los(), new GpuPlayers.Snapshot(List.of(), pause, null, victory)), List.of());
    }

    /**
     * The Atlas declares five attacks on {@code targets} targets, four more own units to declare; the twist is free
     * both ways unless a limit is reached.
     */
    private Case weapons(int targets, boolean left, boolean right) {
        return weapons(orders(5, targets, 0, "", left, right, 5, 0));
    }

    private Case weapons(GpuFireOrders.Snapshot orders) {
        return weapons(orders, true);
    }

    /**
     * The Atlas's local declaration with these orders: MegaMek's other firing commands, then Done and Skip as the
     * display enables them: with its "nag for no action" ({@code nag}) Done with orders and Skip without; else Done
     * alone, always enabled, which then also holds fire.
     */
    private Case weapons(GpuFireOrders.Snapshot orders, boolean nag) {
        boolean queued = !orders.attacks().isEmpty();
        List<BoardScene.Command> commands = new ArrayList<>(List.of(command("fireFlipArms", "Flip Arms", true),
              command("fireFindClub", "Find Club", false), command(DONE, "Done", queued || !nag)));
        if (nag) {
            commands.add(command(SKIP, "Skip", !queued));
        }
        Case declaration = new Case(status(GamePhase.FIRING, true, ATLAS, 0), panels(info(),
              GpuMovePlan.Snapshot.EMPTY, orders, GpuPhysicalOptions.Snapshot.EMPTY), commands);
        return nag ? declaration : withInfo(declaration, DONE, "");
    }

    /**
     * The Atlas's orders: {@code attacks} attacks over {@code targets} lettered targets, the read-out's word ("" =
     * Torso) and twist, the twist limits, the own units left to declare (the Atlas included) and those that Resolve
     * phase has left to declare.
     */
    private static GpuFireOrders.Snapshot orders(int attacks, int targets, int twist, String torso, boolean left,
          boolean right, int pending, int autoDeclare) {
        List<Integer> ids = List.of(TIMBER_WOLF, BATTLEMASTER, KING_CRAB);
        List<GpuFireOrders.Target> listed = IntStream.range(0, targets).mapToObj(index -> new GpuFireOrders.Target(
              TargetKey.unit(ids.get(index)), (char) ('A' + index), name(ids.get(index)), index == 0,
              index == 0 ? 0 : 1, true, null)).toList();
        return new GpuFireOrders.Snapshot(true, true, ATLAS,
              new GpuFireOrders.Focus(TargetKey.unit(TIMBER_WOLF), name(TIMBER_WOLF), null), -1, List.of(), listed,
              lasers(attacks, ids.subList(0, Math.max(1, targets))), twist, left, right, torso, null, null, null,
              List.of(), null, Map.of(), pending, autoDeclare, null);
    }

    /** The read-only draft of the own Atlas on another player's turn: its attacks with their rolls, no targets. */
    private static GpuFireOrders.Snapshot draft(int attacks) {
        return new GpuFireOrders.Snapshot(true, false, ATLAS, GpuFireOrders.Focus.NONE, -1, List.of(), List.of(),
              lasers(attacks, List.of(TIMBER_WOLF)), 0, false, false, "", null, null, null, List.of(), null, Map.of(),
              5, 0, null);
    }

    /** {@code count} medium laser attacks, at the targets in turn, each 7+ (58%). */
    private static List<GpuFireOrders.Attack> lasers(int count, List<Integer> targets) {
        return IntStream.range(0, count).mapToObj(index -> new GpuFireOrders.Attack(index,
              TargetKey.unit(targets.get(index % targets.size())), "Medium Laser", "RA", "Energy", "", -1, 7, 58.3,
              "")).toList();
    }

    /** The roster's name of a unit, as the dock shows it. */
    private static String name(int id) {
        return GpuHudState.unit(ROSTER, id).chassis();
    }

    /**
     * Round 3 as the board plays it: 29 medium laser attacks, the Atlas's volley of four first, each at a new target
     * so that they land one after another, then one each from the other units in turn, every second one hitting for
     * 5; and two piloting rolls. The log lists an entry for each.
     */
    private static Round round() {
        int[] attackers = { WARHAMMER, KING_CRAB, MARAUDER, BATTLEMASTER, PANTHER, TIMBER_WOLF };
        int[] passes = { BATTLEMASTER, TIMBER_WOLF, ENEMY_LOCUST, KING_CRAB };
        List<BoardScene.Animation> events = new ArrayList<>();
        List<GpuReportLog.CombatEvent> combat = new ArrayList<>();
        List<GpuReportLog.Entry> entries = new ArrayList<>();
        for (int index = 0; index < 29; index++) {
            int attacker = index < 4 ? ATLAS : attackers[(index - 4) % attackers.length];
            int target = index < 4 ? passes[index]
                  : attacker == KING_CRAB || attacker == BATTLEMASTER || attacker == TIMBER_WOLF ? ATLAS : KING_CRAB;
            boolean hit = index % 2 == 1;
            BoardScene.Combat attack = UnitPlaybackFixture.attack(UnitPlaybackFixture.unit(attacker, attacker),
                  UnitPlaybackFixture.unit(target, target), ResolvedAttack.Kind.SHOT, hit);
            events.add(attack);
            combat.add(new GpuReportLog.CombatEvent(attack.result().id(), ROSTER.round(), GamePhase.FIRING,
                  ResolvedAttack.Kind.SHOT, attacker, target, "Medium Laser", "LA", hit, hit ? 5 : 0, List.of(), null,
                  0));
            entries.add(new GpuReportLog.Entry(ROSTER.round(), "", GamePhase.FIRING, "", "",
                  List.of(reported(attacker), reported(target)), "", List.of(), GpuReportLog.Kind.WEAPON, attacker,
                  target, attack.result().id(), List.of(), false, false, null, null, null, null, null, null, null,
                  false, false));
        }
        List<GpuReportLog.PsrItem> rolls = List.of(new GpuReportLog.PsrItem(1, ROSTER.round(), GamePhase.FIRING,
                    KING_CRAB, 5, 7, true, "took 20+ damage"),
              new GpuReportLog.PsrItem(2, ROSTER.round(), GamePhase.FIRING, MARAUDER, 6, 4, false, "was kicked"));
        for (GpuReportLog.PsrItem roll : rolls) {
            entries.add(new GpuReportLog.Entry(ROSTER.round(), "", GamePhase.FIRING, "", "",
                  List.of(reported(roll.entityId())), "", List.of(), GpuReportLog.Kind.PSR, Entity.NONE, Entity.NONE,
                  null, List.of(roll.id()), false, false, null, null, null, null, null, null, null, false, false));
        }
        return new Round(new GpuReportLog.Snapshot(ROSTER.round(), GamePhase.FIRING_REPORT, entries, Map.of(), combat,
              rolls, List.of(), List.of()), events);
    }

    /** A unit as the report names it. */
    private static GpuReportLog.Unit reported(int id) {
        return new GpuReportLog.Unit(id, name(id));
    }

    /** Weapon or physical playback, or the round's review, of {@code round} as {@code played}. */
    private Case playback(GamePhase phase, Round round, BiConsumer<GpuPlaybackHistory, Round> played) {
        GpuReportLog.Snapshot log = new GpuReportLog.Snapshot(round.log().round(), phase, round.log().entries(),
              Map.of(), round.log().combat(), round.log().psr(), List.of(), List.of());
        Round shown = new Round(log, round.events());
        return new Case(status(phase, false, Entity.NONE, 0), panels(info(), GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY), List.of(command(DONE, "Done", true)),
              log, history -> played.accept(history, shown), GpuHudFixtures.preferences());
    }

    /** A first frame primes the history at the round's start; then the round's events arrive. */
    private static void arrive(GpuPlaybackHistory history, Round round) {
        GpuReportLog.Snapshot start = new GpuReportLog.Snapshot(round.log().round(), round.log().phase(), List.of(),
              Map.of(), List.of(), List.of(), List.of(), List.of());
        history.accept(List.of(), SCENE, start, unit -> false);
        history.advance(0, ignored -> true);
        history.accept(round.events(), SCENE, round.log(), unit -> false);
    }

    /** The board presents the round's first {@code count} steps, each as its shot lands, and the player pauses. */
    private static BiConsumer<GpuPlaybackHistory, Round> landed(int count) {
        return (history, round) -> {
            arrive(history, round);
            for (int frame = 0; frame < 6000 && history.played().size() < count; frame++) {
                history.advance(.01, ignored -> true);
            }
            history.togglePaused();
        };
    }

    /** Everything presented at once, the review cursor on the round's second step. */
    private static void secondStep(GpuPlaybackHistory history, Round round) {
        arrive(history, round);
        history.skip();
        history.advance(0, ignored -> true);
        history.reviewTo(history.played().get(1));
    }

    /**
     * The Atlas against the adjacent Timber Wolf: both punches blocked by the arms' weapons, or free with
     * {@code punches}, and both kicks.
     */
    private Case physicalTurn(boolean punches) {
        return physical(List.of(option("punchLeft", "Punch L", punches, "LA fired a weapon this turn", true),
              option("punchRight", "Punch R", punches, "RA fired a weapon this turn", true),
              option("kickLeft", "Kick L", true, "", false), option("kickRight", "Kick R", true, "", false)),
              List.of(TIMBER_WOLF), List.of(command(DONE, "Done", true), command(SKIP, "Skip", true)));
    }

    /** A quad Mek's options: no punch, for MegaMek's reason, and its four kicks. */
    private Case quad() {
        return physical(List.of(option("punchLeft", "Punch L", false, "Attacker is a quad", true),
              option("punchRight", "Punch R", false, "Attacker is a quad", true),
              option("kickLeft", "Kick L", true, "", false), option("kickRight", "Kick R", true, "", false),
              option("muleKickRight", "Mule kick R", true, "", false),
              option("muleKickLeft", "Mule kick L", true, "", false)), List.of(TIMBER_WOLF), physicalCommands());
    }

    /** The physical turn of a unit with no adjacent identified enemy, which could dodge. */
    private Case noPhysical() {
        return physical(List.of(), List.of(), physicalCommands());
    }

    private Case physical(List<GpuPhysicalOptions.Option> options, List<Integer> adjacent,
          List<BoardScene.Command> commands) {
        GpuPhysicalOptions.Snapshot attacks = new GpuPhysicalOptions.Snapshot(true, ATLAS,
              adjacent.isEmpty() ? Entity.NONE : adjacent.getFirst(), adjacent, options);
        return new Case(status(GamePhase.PHYSICAL, true, ATLAS, 0), panels(info(), GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, attacks), commands);
    }

    /** An option at 4+ (92%) for 20 damage, or unavailable for {@code reason}. */
    private static GpuPhysicalOptions.Option option(String id, String label, boolean available, String reason,
          boolean combinable) {
        return new GpuPhysicalOptions.Option(id, label, label.substring(label.length() - 1), available,
              available ? "" : reason, 4, 92, 20, combinable ? "Punch table" : "Kick table", List.of(), combinable);
    }

    /** The physical display's buttons as the scene carries them, the attacks among them, then Done and Skip. */
    private List<BoardScene.Command> physicalCommands() {
        return List.of(command("punch", "Punch", false), command("kick", "Kick", false),
              command("dodge", "Dodge", true), command("explosives", "Lay explosives", false),
              command(DONE, "Done", false), command(SKIP, "Skip", true));
    }

    /** Deployment with MegaMek's own buttons, some unavailable, and its two status lines. */
    private Case deployment() {
        List<BoardScene.Command> commands = List.of(command("deployTurn", "Turn", true),
              command("deployLoad", "Load", false), command("deployUnload", "Unload", true),
              command("deployRemove", "Remove", true), command("deployAssaultDrop", "Assault drop", false),
              command("deployDock", "Dock", true), command("deployClimb", "Climb mode", true),
              command("deployHullDown", "Hull down", false), command(DONE, "Deploy", true));
        GpuBoardActions.PhaseInfo info = new GpuBoardActions.PhaseInfo("Deploy the Atlas\nSelect a hex to deploy",
              false, DONE, "", "", List.of(), List.of());
        return new Case(status(GamePhase.DEPLOYMENT, true, ATLAS, 0), panels(info, GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY), commands);
    }

    /** Movement without the planner: MegaMek's own movement commands, Done and Skip. */
    private Case nonPlanner() {
        List<BoardScene.Command> commands = List.of(command("MoveAccelerate", "Accelerate", true),
              command("MoveDecelerate", "Decelerate", true), command("MoveTurnLeft", "Turn Left", true),
              command("MoveTurnRight", "Turn Right", true), command("MoveThrust", "Thrust", true),
              command("MoveYaw", "Yaw", false), command("MoveRoll", "Roll", true), command(DONE, "Move", true),
              command(SKIP, "Skip", true));
        GpuBoardActions.PhaseInfo info = new GpuBoardActions.PhaseInfo("Plot the Atlas's vector", false, DONE, SKIP,
              "", List.of(), List.of());
        return new Case(status(GamePhase.MOVEMENT, true, ATLAS, 0), panels(info, GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY), commands);
    }

    /** The case with the turn-details preference on and two steps of the local turn. */
    private static Case withSteps(Case shown) {
        GpuBoardActions.PhaseInfo info = new GpuBoardActions.PhaseInfo("", false, DONE, SKIP, "",
              List.of("Walk 1 hex (1 MP)", "Walk 1 hex (2 MP)"), List.of());
        return new Case(shown.status(), withPhase(shown.panels(), info), shown.commands(), shown.reports(),
              shown.playback(), GpuHudFixtures.with(GpuHudFixtures.preferences(), Map.of("turnDetails", true)));
    }

    /** The case whose phase info names these Done and skip commands, as GpuBoardActions.phaseInfo derives them. */
    private static Case withInfo(Case shown, String doneId, String skipId) {
        GpuBoardActions.PhaseInfo info = shown.panels().phase();
        return new Case(shown.status(), withPhase(shown.panels(), new GpuBoardActions.PhaseInfo(info.status(),
              info.blocking(), doneId, skipId, info.clearId(), info.turnDetails(), info.conditions())),
              shown.commands(), shown.reports(), shown.playback(), shown.preferences());
    }

    private static GpuHudData withPhase(GpuHudData panels, GpuBoardActions.PhaseInfo info) {
        return new GpuHudData(info, panels.move(), panels.fire(), panels.physical(), panels.record(),
              panels.preview(), panels.chat(), panels.toasts(), panels.los(), panels.players());
    }

    /** The movement display's buttons as the scene carries them, the ones More lists among them. */
    private List<BoardScene.Command> moveCommands() {
        return List.of(command("moveNext", "Next Unit", true), command("moveWalk", "Walk", true),
              command("moveJump", "Jump", true), command("moveBackUp", "Back Up", true),
              command("moveTurn", "Turn", true), command("moveGoProne", "Go Prone", true),
              command("moveHullDown", "Hull Down", false), command(DONE, "Done", true), command(SKIP, "Skip", true),
              command(GpuBoardActions.CLEAR_ID, "Clear", true));
    }

    /** A phase command that records its id when the dock runs it. */
    private BoardScene.Command command(String id, String label, boolean enabled) {
        return new BoardScene.Command(id, label, "", enabled, false, List.of(), () -> ran.add(id));
    }

    private static GpuBoardActions.PhaseInfo info() {
        return new GpuBoardActions.PhaseInfo("", false, DONE, SKIP, GpuBoardActions.CLEAR_ID, List.of(), List.of());
    }

    private static GpuHudData panels(GpuBoardActions.PhaseInfo info, GpuMovePlan.Snapshot move,
          GpuFireOrders.Snapshot orders, GpuPhysicalOptions.Snapshot attacks) {
        return new GpuHudData(info, move, orders, attacks, GpuUnitRecord.Snapshot.EMPTY, GpuFirePreview.Snapshot.NONE,
              GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY, RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY);
    }

    /** The roster's round 3 in another phase and turn. */
    private static GpuBattleStatus.Snapshot status(GamePhase phase, boolean myTurn, int actor, int turnIndex) {
        return new GpuBattleStatus.Snapshot(ROSTER.round(), phase, myTurn, ROSTER.localPlayerId(), actor,
              ROSTER.turns(), turnIndex, ROSTER.units(), List.of(), false);
    }

    // ------------------------------------------------------------------ harness

    /**
     * A dock over the recorded services in the window, with its own HUD state and the drawer, menu and question the
     * HUD places around it; the round's playback history has played what the case says.
     */
    private Dock dock(GpuHudTestStage hud, Case shown) {
        Dock dock = dock(hud, source);
        shown.playback().accept(dock.state().history);
        return dock;
    }

    private static Dock dock(GpuHudTestStage hud, GpuBoardSource source) {
        GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        BoardCamera camera = new BoardCamera();
        GpuContextMenu menu = new GpuContextMenu(hud.kit, source, state, id -> { }, hex -> null);
        GpuCommandDock dock = new GpuCommandDock(hud.kit, source, state, camera, menu, new GpuDeployHeight(source));
        Container<Actor> slot = new Container<>(dock.actor()).bottom().fillX();
        hud.window.clearChildren();
        Stream.of(slot, dock.drawer().actor(), menu.actor(), dock.confirmation().actor())
              .forEach(hud.window::addActor);
        return new Dock(dock, state, camera, menu, slot);
    }

    /**
     * The firing fixture's frame once its capture saw the last change and the events it asked for ran, shown with
     * the roster's {@code status}: the real fire orders, phase info and firing commands.
     */
    private static Case settled(GpuFiringFixture firing, GpuBattleStatus.Snapshot status) throws Exception {
        GpuBoardSource source = firing.board.source;
        for (int pass = 0; pass < 12; pass++) {
            onSwing(() -> {
                source.refresh();
                return null;
            });
        }
        GpuBoardSource.Frame frame = onSwing(() -> {
            source.refresh();
            return source.takeFrame();
        });
        return new Case(status, frame.panels(), frame.scene().commands());
    }

    private static void showFlightConfirmation(GpuHudTestStage hud, Dock dock, Case flight, String action) {
        for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 } }) {
            hud.size(size[0], size[1]);
            show(hud, dock, flight);
            Label confirm = button(dock, "dock-main").getLabel();
            assertTrue(caption(dock, "dock-main").startsWith(action));
            assertTrue(confirm.getPrefWidth() <= confirm.getWidth() + .5f, action + " at " + size[0]);
        }
    }

    /**
     * One frame as the HUD shows it: the HUD state takes the status, the dock and the menu update, and the dock gets
     * the width the HUD leaves it between its columns and the height it asks for in that frame, the drawer beside
     * it. The dock must then lie inside the window with no row or label running out of it sideways.
     */
    private static void show(GpuHudTestStage hud, Dock dock, Case shown) {
        // The dock reads only the scene's phase commands.
        BoardScene scene = mock(BoardScene.class);
        when(scene.commands()).thenReturn(shown.commands());
        GpuBoardSource.Frame frame = new GpuBoardSource.Frame(scene, List.of(), null, List.of(), "", null, 0, "",
              null, shown.reports(), shown.status(), shown.panels());
        GpuHudState state = dock.state();
        boolean busy = state.history.running();
        state.update(shown.status(), GpuUnitRecord.Snapshot.EMPTY, busy);
        GpuHud.Metrics metrics = GpuHud.Metrics.of(hud.width(), hud.height());
        GpuHud.Inputs inputs = new GpuHud.Inputs(frame, new GpuHud.HudView(false, busy, Map.of(), Map.of(), Map.of(),
              null, Entity.NONE), null, shown.preferences(), metrics, List.of());
        dock.dock().update(inputs);
        dock.menu().update(inputs);
        dock.menu().actor().setBounds(0, 0, hud.width(), hud.height());
        float left = 2 * metrics.gap() + metrics.left();
        float right = metrics.width() - 2 * metrics.gap() - (state.logOpen() ? metrics.log() : metrics.right());
        float width = Math.min(metrics.dock(), right - left);
        Container<Actor> slot = dock.slot();
        slot.setBounds(Math.max(left, Math.min((metrics.width() - width) / 2, right - width)), metrics.gap(), width,
              slot.getPrefHeight());
        slot.validate();
        // Two columns of More beside the dock, or the columns a picker or a form asks for.
        GpuMoreDrawer drawer = dock.dock().drawer();
        boolean own = drawer.isPicking() || drawer.form() != null;
        int columns = own ? drawer.columnsAt(slot.getHeight()) : 2;
        drawer.actor().setBounds(slot.getX() + slot.getWidth() + metrics.gap(), slot.getY(),
              own ? drawer.widthFor(columns) : GpuMoreDrawer.width(2),
              Math.max(slot.getHeight(), drawer.height(columns)));
        drawer.actor().act(.2f);
        dock.dock().layoutConfirmation(hud.width(), hud.height());
        hud.draw();
        hud.assertLayout(dock.dock().actor());
    }

    /** Clicks each named control of the dock, or of its open question, in turn and shows the case again. */
    private static void press(GpuHudTestStage hud, Dock dock, Case shown, String... names) {
        for (String name : names) {
            hud.click(dock.find(name));
            show(hud, dock, shown);
        }
    }

    private static UiButton button(Dock dock, String name) {
        UiButton button = dock.find(name);
        assertNotNull(button, name);
        return button;
    }

    private static String caption(Dock dock, String name) {
        return button(dock, name).getText().toString();
    }

    /** The text of the dock's label with this name. */
    private static String label(Dock dock, String name) {
        Label label = dock.find(name);
        assertNotNull(label, name);
        return label.getText().toString();
    }

    /** The names under {@code actor} that start with {@code prefix}, in their order. */
    private static List<String> names(Actor actor, String prefix) {
        List<String> names = new ArrayList<>();
        if (actor.getName() != null && actor.getName().startsWith(prefix)) {
            names.add(actor.getName());
        }
        if (actor instanceof Group group) {
            group.getChildren().forEach(child -> names.addAll(names(child, prefix)));
        }
        return names;
    }

    /** The ids of More's usable entries, the dock's own first. */
    private static List<String> usable(Dock dock) {
        GpuCommandDock.More more = dock.dock().more();
        return more == null ? List.of() : Stream.concat(more.items().stream(), more.commands().stream())
              .filter(BoardScene.Command::enabled).map(BoardScene.Command::id).toList();
    }
}
