/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static java.util.concurrent.TimeUnit.SECONDS;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuTestSupport.onSwing;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.awt.Color;
import java.awt.event.MouseEvent;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.stream.Collectors;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import megamek.client.Client;
import megamek.client.event.BoardViewEvent;
import megamek.client.ui.Messages;
import megamek.client.ui.SharedUtility;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.client.ui.clientGUI.boardview.TacticalMark.Envelope;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogAnswer;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogKind;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogRequest;
import megamek.client.ui.clientGUI.boardview.gpu.GpuMovePlan.Band;
import megamek.client.ui.clientGUI.boardview.gpu.GpuMovePlan.Mode;
import megamek.client.ui.clientGUI.boardview.gpu.GpuMovePlan.Snapshot;
import megamek.client.ui.clientGUI.boardview.gpu.GpuMovePlan.Step;
import megamek.client.ui.clientGUI.boardview.overlay.ToastLevel;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.common.Hex;
import megamek.common.ManeuverType;
import megamek.common.Player;
import megamek.common.actions.AirGroundAttack;
import megamek.common.bays.ASFBay;
import megamek.common.bays.SmallCraftBay;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.BasementType;
import megamek.common.enums.GamePhase;
import megamek.common.enums.MoveStepType;
import megamek.common.equipment.EquipmentType;
import megamek.common.equipment.GunEmplacement;
import megamek.common.equipment.MiscMounted;
import megamek.common.equipment.MiscType;
import megamek.common.game.Game;
import megamek.common.game.GameTurn;
import megamek.common.loaders.MekFileParser;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.TargetRoll;
import megamek.common.rules.RulesManager;
import megamek.common.rules.core.CoreRulesManager;
import megamek.common.rules.totalwarfare.TWRulesManager;
import megamek.common.units.BuildingTerrain;
import megamek.common.units.ConvInfantry;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.IAero;
import megamek.common.units.InfantryCompartment;
import megamek.common.units.Tank;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The movement plan on a real MovementDisplay (GpuMovementFixture: a Sagittaire with walk 3, run 5 and jump 3 at
 * (11, 11) facing north): the prototype's interaction-test.mjs lines 33-52 in MegaMek terms, the cheaper re-route of
 * a turn, the explicit modes, a path changed elsewhere, the undo limit, a unit switch, a non-planner aerospace unit,
 * the display's own hex picks (an escape pod landing, a bridge build) and the hover route searched after the capture;
 * and the hold of all remaining units over scripted server turns (the fixture's Atlas is the second own unit).
 * Commands go through the source as the HUD sends them.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
@Timeout(180)
class GpuMovePlanTest {
    /** The fixture's local player (GpuBoardFixture) and the opponent the hold tests add, as turn owners. */
    private static final int LOCAL = 0;
    private static final int OPPONENT = 1;
    private static final Coords NORTH_1 = new Coords(11, 10);
    private static final Coords NORTH_2 = new Coords(11, 9);
    private static final Coords NORTH_3 = new Coords(11, 8);
    /** Four hexes north: 4 MP, running. */
    private static final Coords NORTH_4 = new Coords(11, 7);
    /** Five hexes north, on a level 1 hill: 6 MP, beyond the run MP. */
    private static final Coords NORTH_5 = new Coords(11, 6);
    private static final Coords NORTH_EAST = new Coords(12, 11);
    /** North-east of the hex north of the unit. */
    private static final Coords AHEAD_RIGHT = new Coords(12, 10);
    /** Rough ground two hexes north-east: 5 MP, the run MP. */
    private static final Coords ROUGH = new Coords(12, 9);
    /** The escape pod vehicle's clear hex, facing north, and the clear hex right behind it, in its rear arc. */
    private static final Coords TANK = new Coords(13, 9);
    private static final Coords BEHIND_TANK = new Coords(13, 10);
    private static final Coords NORTH_OF_TANK = new Coords(13, 8);
    private static final Coords TWO_NORTH_OF_TANK = new Coords(13, 7);
    /** The bridge engineers' clear hex, with water to the south and the south-west, and the clear hex north of it. */
    private static final Coords ENGINEERS = new Coords(10, 10);
    private static final Coords NORTH_OF_ENGINEERS = new Coords(10, 9);
    /** The water south of the engineers: a hex a bridge can occupy. */
    private static final Coords BRIDGE_HEX = new Coords(10, 11);

    @ParameterizedTest
    @ValueSource(strings = { "CLMASC", "Supercharger", "both", "ISVTOLJetBooster" })
    void onlyBoostedStepsChangeBandInPlottedAndHoverRoutes(String booster) throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            boolean jet = booster.equals("ISVTOLJetBooster");
            Entity unit = new MekFileParser(new File("testresources/megamek/common/units/"
                  + (jet ? "Cobra Transport VTOL.blk" : "Charger C.mtf"))).getEntity();
            Coords start = new Coords(3, 16);
            onSwing(() -> {
                for (int y = 0; y <= start.getY(); y++) {
                    moving.board.game.getBoard().setHex(new Coords(start.getX(), y), new Hex());
                }
                if (jet) {
                    unit.addEquipment(EquipmentType.get(booster), Tank.LOC_BODY);
                    unit.setElevation(1);
                } else if (!booster.equals("both")) {
                    unit.getMisc().stream().filter(mount -> mount.getType().hasFlag(MiscType.F_MASC)
                          && !mount.getType().getInternalName().equals(booster))
                          .forEach(mount -> mount.setModeImmediately("Off"));
                }
                return null;
            });
            select(moving, unit, 7, start);
            GpuMovePlan plan = plan(moving);
            int walk = unit.getWalkMP();
            int run = unit.getRunMPWithoutMASC();
            int boosted = unit.getRunMP();
            assertTrue(boosted > run, "The fixture must require its booster beyond ordinary running");
            Coords destination = start.translated(0, boosted);
            hoverAfterCapture(moving.board.source, destination);
            List<Step> preview = shown(moving).hover();
            assertEquals(boosted, preview.size());
            plan.planTo(destination, 0, false);
            Snapshot plotted = shown(moving);
            assertEquals(preview, plotted.route(), "Hover and plotted routes share the boost transition");
            assertTrue(plotted.legal());
            for (int i = 0; i < boosted; i++) {
                assertEquals(i < walk ? Band.WALK : i < run ? Band.RUN : Band.BOOST,
                      plotted.route().get(i).band(), "Band at MP " + (i + 1));
            }
            onSwing(() -> {
                MovePath path = moving.display.getPlannedMovement();
                assertEquals(!booster.equals("Supercharger"), path.getLastStep().isUsingMASC());
                assertEquals(booster.equals("Supercharger") || booster.equals("both"),
                      path.getLastStep().isUsingSupercharger());
                path.addStep(MoveStepType.TURN_LEFT);
                moving.display.plotPath(path);
                return null;
            });
            assertEquals(Band.ILLEGAL, shown(moving).route().getLast().band(),
                  "An illegal step must keep its illegal band even after a boosted section");
        }
    }

    @Test
    void aTurretedEmplacementsFacingMeansNothingButANoTurretOnesDoes() {
        GunEmplacement turreted = new GunEmplacement();
        GunEmplacement fixed = new GunEmplacement();
        fixed.setHasNoTurret(true);
        assertFalse(GpuMovePlan.facingMatters(turreted), "A turret fires all around and turns freely");
        assertTrue(GpuMovePlan.facingMatters(fixed), "A No Turret emplacement keeps the facing it deploys with");
    }

    @Test
    void aWalkOnUnitPlacedOnItsEntryHexSetsUpItsEntry() {
        GpuMovePlan.Traits mek = GpuMovePlan.Traits.MEK;
        assertTrue(entry(true, mek).setsUpEntry(), "Placed, it turns freely, by the buttons or a drag");
        assertFalse(entry(false, mek).setsUpEntry(), "Off the map, it has no hex to turn on");
    }

    @Test
    void movementNamesAHeightAsDeploymentDoes() {
        GpuMovePlan.Traits diver = new GpuMovePlan.Traits(false, false, true, -2, false, null, true, true, -1);
        assertEquals(GpuDeployHeight.Kind.DEPTH, GpuDeployHeight.Kind.of(diver));
        assertEquals(GpuDeployHeight.Kind.ELEVATION, GpuDeployHeight.Kind.of(GpuMovePlan.Traits.MEK));
        GpuMovePlan.Traits vtol = new GpuMovePlan.Traits(true, false, true, 0, false, null, true, false, 5);
        assertEquals(GpuDeployHeight.Kind.LIFT, GpuDeployHeight.Kind.of(vtol));
        assertTrue(GpuDeployHeight.landed(GpuDeployHeight.Kind.LIFT, 0), "A VTOL at elevation 0 is landed");
        assertFalse(GpuDeployHeight.landed(GpuDeployHeight.Kind.LIFT, 1));
        assertFalse(GpuDeployHeight.landed(GpuDeployHeight.Kind.ELEVATION, 0), "A Mek at elevation 0 stands");
    }

    @Test
    void aFlightInSpaceHasNoAltitudeToStep() {
        Board board = new Board(4, 4);
        for (int x = 0; x < 4; x++) {
            for (int y = 0; y < 4; y++) {
                board.setHex(x, y, new Hex());
            }
        }
        Game game = new Game(board);
        megamek.common.units.AeroSpaceFighter fighter = new megamek.common.units.AeroSpaceFighter();
        fighter.setGame(game);
        game.addEntity(fighter);
        fighter.setBoardId(board.getBoardId());
        fighter.setPosition(new Coords(1, 1));
        fighter.setAltitude(0);
        GpuFlight flight = new GpuFlight(0, 0, 3, 0, 3, 5, 0);

        GpuMovePlan.Traits aloft = GpuMovePlan.Traits.of(fighter, new MovePath(game, fighter), false, flight);
        assertTrue(aloft.elevates() && aloft.altitude(), "Over a ground map it flies at an altitude");

        board.setBoardType(megamek.common.board.BoardType.FAR_SPACE);
        GpuMovePlan.Traits space = GpuMovePlan.Traits.of(fighter, new MovePath(game, fighter), false, flight);
        assertFalse(space.elevates(), "A space map has no altitude, so no stepper");
        assertFalse(space.altitude(), "Nor an altitude to name Landed");
    }

    private static Entity spaceFighter(GpuMovementFixture moving, boolean vector) throws Exception {
        onSwing(() -> {
            moving.board.game.getBoard().setBoardType(megamek.common.board.BoardType.FAR_SPACE);
            moving.board.game.getOptions().getOption(OptionsConstants.ADVANCED_AERO_RULES_ADVANCED_MOVEMENT)
                  .setValue(vector);
            return null;
        });
        Entity fighter = new MekFileParser(new File("testresources/megamek/common/units/Cheetah F-11.blk")).getEntity();
        ((IAero) fighter).setCurrentVelocity(5);
        ((IAero) fighter).setNextVelocity(5);
        if (vector) {
            fighter.setVectors(new int[] { 0, 4, 0, 0, 0, 0 });
        }
        return select(moving, fighter, 5, new Coords(4, 12));
    }

    @Test
    void standardSpaceVelocityStopsAtMaximumThrustAndRejectsUnreachableClicks() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            onSwing(() -> {
                moving.board.game.getBoard().setBoardType(megamek.common.board.BoardType.FAR_SPACE);
                return null;
            });
            Entity fighter = new MekFileParser(new File("testresources/megamek/common/units/Chippewa CHP-W7.blk"))
                  .getEntity();
            ((IAero) fighter).setCurrentVelocity(0);
            ((IAero) fighter).setNextVelocity(0);
            Coords start = new Coords(4, 12);
            select(moving, fighter, 5, start);
            GpuMovePlan plan = plan(moving);
            for (int thrust = 0; thrust < 8; thrust++) {
                assertTrue(speedEnabled(moving, MoveCommand.MOVE_ACC), "Thrust spent: " + thrust);
                moving.command(MoveCommand.MOVE_ACC);
            }
            assertFalse(speedEnabled(moving, MoveCommand.MOVE_ACC));
            moving.command(MoveCommand.MOVE_ACC);
            GpuFlight full = shown(moving).traits().flight();
            assertEquals(8, full.thrust());
            assertEquals(8, full.velocity());
            assertTrue(full.overThrust());
            List<MoveStepType> acceleration = stepTypes(moving);
            megamekClick(moving, start.translated(0, 9));
            assertEquals(acceleration, stepTypes(moving));
            megamekClick(moving, start.translated(0, 2).translated(1));
            assertEquals(acceleration, stepTypes(moving));
            plan.undo();
            settle();
            assertTrue(speedEnabled(moving, MoveCommand.MOVE_ACC));
            moving.command(MoveCommand.MOVE_ACC);
            megamekClick(moving, start.translated(0, 8));
            Snapshot complete = shown(moving);
            assertTrue(complete.legal());
            assertEquals(0, complete.traits().flight().left());
            assertEquals(start.translated(0, 8), complete.destination());
        }
    }

    @Test
    void standardSpaceShilonePreviewsTheLastAffordableTurnAndSeparatesHighGChecks() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            onSwing(() -> {
                moving.board.game.getBoard().setBoardType(megamek.common.board.BoardType.FAR_SPACE);
                return null;
            });
            Entity fighter = new MekFileParser(new File("testresources/data/mekfiles/Shilone SL-17.blk")).getEntity();
            ((IAero) fighter).setCurrentVelocity(5);
            ((IAero) fighter).setNextVelocity(5);
            fighter.getCrew().setPiloting(4, 0);
            Coords start = new Coords(4, 15);
            select(moving, fighter, 5, start);
            GpuMovePlan plan = plan(moving);
            var initial = shown(moving).traits().flight();
            assertEquals(new GpuFlight.Speed(4, 8, 2, 2), initial.space().decelerate());
            assertEquals(new GpuFlight.Speed(6, 8, 3, 3), initial.space().accelerate());
            assertTrue(stepTypes(moving).isEmpty());
            for (int thrust = 1; thrust <= 9; thrust++) {
                moving.command(MoveCommand.MOVE_ACC);
                GpuFlight flight = shown(moving).traits().flight();
                assertEquals(5 + thrust, flight.velocity());
                if (thrust == 4) {
                    assertEquals(new GpuFlight.Speed(10, 4, 5, 5), flight.space().accelerate());
                    assertEquals(4, flight.turnLeft().cost());
                }
            }
            Snapshot full = shown(moving);
            assertNull(full.traits().flight().space().accelerate());
            assertEquals(9, full.traits().flight().turnRight().cost());
            assertEquals(List.of(new GpuFlight.Roll(GpuFlight.Risk.OVER_SI, 5)), full.traits().flight().rolls());
            assertTrue(full.rolls().stream().anyMatch(r -> r.coords().equals(start)
                  && r.text().equals("Structural damage 7+\nControl roll 5+ (End Phase)")), full.rolls()::toString);
            plan.flyOn();
            Snapshot flown = shown(moving);
            assertTrue(flown.legal());
            assertTrue(flown.rolls().stream().anyMatch(r -> r.coords().equals(start)
                  && r.text().equals("Structural damage 7+")), flown.rolls()::toString);
            assertTrue(flown.rolls().stream().anyMatch(r -> r.coords().equals(start.translated(0, 14))
                  && r.text().equals("Control roll 5+ (End Phase)")));
        }
    }

    @Test
    void standardSpaceCountsThrustSpentTurningInTheSameHexAfterFlight() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, false);
            ((IAero) fighter).setSI(3);
            GpuMovePlan plan = plan(moving);
            plan.advanceSpace(false);
            settle();
            plan.turn(1);
            Snapshot once = shown(moving);
            assertEquals(2, once.cost());
            assertTrue(once.rolls().stream().noneMatch(r -> r.text().contains("Structural damage")));
            plan.turn(1);
            Snapshot twice = shown(moving);
            assertEquals(4, twice.cost());
            assertTrue(twice.rolls().stream().anyMatch(r -> r.coords().equals(once.destination())
                  && r.text().contains("Structural damage")), twice.rolls()::toString);
        }
    }

    @Test
    void standardSpaceNextTurnVelocityAlsoUsesThisTurnsThrust() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, false);
            GpuMovePlan plan = plan(moving);
            plan.advanceSpace(false);
            settle();
            plan.flyOn();
            assertTrue(shown(moving).legal());
            for (int i = 0; i < fighter.getRunMP(); i++) {
                moving.command(MoveCommand.MOVE_ACCELERATION);
            }
            assertFalse(speedEnabled(moving, MoveCommand.MOVE_ACCELERATION));
            moving.command(MoveCommand.MOVE_ACCELERATION);
            assertEquals(fighter.getRunMP(), shown(moving).traits().flight().thrust());
            assertTrue(shown(moving).legal());
        }
    }

    private static boolean speedEnabled(GpuMovementFixture moving, MoveCommand command) throws Exception {
        return onSwing(() -> moving.display.getActionButtons().stream()
              .filter(button -> command.getCmd().equals(button.getActionCommand())).findFirst().orElseThrow().isEnabled());
    }

    @Test
    void groundMapFlightRejectsEarlyAndRepeatedTurns() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            GpuMovePlan plan = plan(moving);
            plan.turn(-1);
            assertTrue(stepTypes(moving).isEmpty());

            flyTo(moving, new Coords(4, 4));
            GpuFlight flight = shown(moving).traits().flight();
            plan.turn(1);
            plan.turn(1);
            Snapshot turned = shown(moving);
            assertEquals(1, turned.facing());
            assertEquals(flight.turnRight().cost(), turned.cost());
            assertFalse(turned.traits().flight().turnRight().able());
            plan.undo();
            assertEquals(0, shown(moving).facing());
        }
    }

    @Test
    void flightRingOnlyOffersReachableHeadingsAtTheCurrentHex() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectFighter(moving, 1, new Coords(4, 12));
            GpuMovePlan plan = plan(moving);
            assertTrue(shown(moving).facingCosts().isEmpty());
            Coords at = new Coords(4, 4);
            flyTo(moving, at);
            Snapshot ready = shown(moving);
            assertEquals(List.of(0, 0, -1, -1, -1, 0), ready.facingCosts());
            plan.faceFlightAt(fighter.getId(), at, 0, 2);
            plan.faceFlightAt(fighter.getId(), at.translated(0), 0, 1);
            plan.faceFlightAt(fighter.getId(), at, 1, 1);
            plan.faceFlightAt(fighter.getId() + 1, at, 0, 1);
            assertEquals(ready.route(), shown(moving).route());
            plan.faceFlightAt(fighter.getId(), at, 0, 5);
            Snapshot turned = shown(moving);
            assertEquals(5, turned.facing());
            assertEquals(0, turned.cost());
            assertTrue(turned.facingCosts().isEmpty());
            plan.undo();
            assertEquals(ready.route(), shown(moving).route());
        }
    }

    @Test
    void standardSpaceFlightTurnsAfterOneHexAndFliesTheRemainingVelocity() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, false);
            GpuMovePlan plan = plan(moving);
            GpuFlight flight = shown(moving).traits().flight();
            assertEquals(5, flight.owed().size());
            assertEquals(new Coords(4, 7), flight.space().end());
            assertFalse(flight.turnRight().able());
            assertTrue(shown(moving).facingCosts().isEmpty());
            plan.turn(1);
            assertTrue(stepTypes(moving).isEmpty());
            plan.advanceSpace(false);
            flight = shown(moving).traits().flight();
            assertTrue(flight.turnRight().able());
            assertEquals(4, flight.togo());
            Snapshot ready = shown(moving);
            assertEquals(2, ready.facingCosts().get(1));
            assertEquals(4, ready.facingCosts().get(2));
            plan.faceFlightAt(fighter.getId(), ready.destination(), 0, 1);
            GpuFlight turned = shown(moving).traits().flight();
            assertEquals(flight.turnRight().cost(), turned.thrust());
            Coords end = fighter.getPosition().translated(0).translated(1, 4);
            assertEquals(end, turned.space().end());
            plan.flyOn();
            assertEquals(end, shown(moving).destination());
            assertEquals(0, shown(moving).traits().flight().left());
            assertTrue(shown(moving).legal());
            plan.undo();
            assertEquals(turned, shown(moving).traits().flight());
        }
    }

    @Test
    void vectorRamCanOnlyReachTheProjectedEndAndUndoRestoresDrift() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, true);
            Coords end = fighter.getPosition().translated(1, 4);
            addEnemyFighter(moving, 11, end, true);
            addEnemyFighter(moving, 12, end.translated(1), true);
            GpuMovePlan plan = plan(moving);
            plan.ram();
            var picking = shown(moving).traits().flight().actions().ramming();
            assertEquals(1, picking.able(), picking.targets().toString());
            assertEquals(11, picking.targets().getFirst().id());
            megamekClick(moving, end);
            assertEquals(11, shown(moving).traits().flight().actions().ramming().armed().id());
            plan.undo();
            Snapshot coast = shown(moving);
            assertTrue(coast.route().isEmpty());
            assertEquals(end, coast.traits().flight().space().end());
        }
    }

    @Test
    void vectorTrackUsesOnlyConfirmedDriftAndYieldsToTheActivePreview() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, true);
            GpuMovePlan plan = plan(moving);
            plan.advanceSpace(true);
            Coords end = shown(moving).traits().flight().space().end();
            onSwing(() -> {
                var view = moving.board.view;
                var vector = view.getMovementVectors().stream().filter(v -> v.unitId() == fighter.getId())
                      .findFirst().orElseThrow();
                assertEquals(fighter.getPosition().translated(1, 4), vector.end());
                assertEquals(end, vector.end().translated(0));
                var marks = new BoardTacticalMarks();
                var active = marks.capture(view, true, fighter.getId(), List.of());
                var confirmed = marks.capture(view, true, Entity.NONE, List.of());
                assertTrue(confirmed.duringPlayback(confirmed, true).fills().size()
                      > active.duringPlayback(active, true).fills().size());
                return null;
            });
        }
    }

    @Test
    void vectorTracksKeepTheirOwnerThroughFiringAndFollowTheVisibleBoard() throws Exception {
        try (GpuBoardFixture board = GpuBoardFixture.create()) {
            Entity fighter = new MekFileParser(new File("testresources/megamek/common/units/Cheetah F-11.blk")).getEntity();
            onSwing(() -> {
                var view = board.view;
                var game = board.game;
                game.getBoard().setBoardType(megamek.common.board.BoardType.FAR_SPACE);
                game.getOptions().getOption(OptionsConstants.ADVANCED_AERO_RULES_ADVANCED_MOVEMENT).setValue(true);
                fighter.setId(4);
                fighter.setOwner(board.player);
                fighter.setDeployed(true);
                fighter.setPosition(new Coords(4, 12));
                fighter.setVectors(new int[] { 0, 4, 0, 0, 0, 0 });
                fighter.setDone(true);
                game.addEntity(fighter, false);
                var marks = new BoardTacticalMarks();
                for (var phase : List.of(GamePhase.MOVEMENT, GamePhase.MOVEMENT_REPORT, GamePhase.OFFBOARD,
                      GamePhase.OFFBOARD_REPORT, GamePhase.PRE_FIRING, GamePhase.FIRING)) {
                    game.setPhase(phase);
                    var track = view.getMovementVectors().stream().filter(v -> v.unitId() == fighter.getId())
                          .findFirst().orElseThrow();
                    assertEquals(fighter.getOwner().getColour().getColour(false), track.color());
                }
                var firing = marks.capture(view, false, fighter.getId(), List.of());
                fighter.setVectors(new int[] { 30, 0, 0, 0, 0, 0 });
                assertEquals(Color.RED, view.getMovementVectors().stream().filter(v -> v.unitId() == fighter.getId())
                      .findFirst().orElseThrow().color());
                fighter.setDestroyed(true);
                var removed = marks.capture(view, false, fighter.getId(), List.of());
                assertTrue(firing.duringPlayback(firing, true).fills().size()
                      > removed.duringPlayback(removed, true).fills().size());
                fighter.setDestroyed(false);
                game.setPhase(GamePhase.FIRING_REPORT);
                assertTrue(view.getMovementVectors().stream().anyMatch(v -> v.unitId() == fighter.getId()));
                game.setPhase(GamePhase.PHYSICAL);
                assertTrue(view.getMovementVectors().isEmpty());
                return null;
            });
        }
    }

    @Test
    void vectorCoastHasAGhostAndSubmitsSidewaysTravelWithoutAnEdit() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, true);
            plan(moving);
            Snapshot coast = shown(moving);
            assertTrue(coast.route().isEmpty());
            assertFalse(coast.canUndo());
            BoardScene scene = onSwing(() -> {
                moving.board.source.refresh();
                return moving.board.source.takeFrame().scene();
            });
            BoardScene.Unit actor = scene.units().stream().filter(u -> u.id() == fighter.getId()).findFirst().orElseThrow();
            var route = GpuMoveRoute.build(scene, new BoardSurface.Cache(), coast, actor, Entity.NONE);
            Coords end = fighter.getPosition().translated(1, 4);
            assertEquals(end, route.ghost().arrival().coords());
            assertEquals(0, route.ghost().arrival().facing());
            assertEquals(1, route.legs().size());
            scriptTurns(moving, LOCAL, OPPONENT);
            onSwing(() -> {
                moving.display.ready();
                return null;
            });
            verify(moving.client).moveEntity(eq(fighter.getId()), argThat(path ->
                  path.getLastStep().getPosition().equals(end) && path.getFinalFacing() == 0
                        && path.getHexesMoved() == 4 && path.getMpUsed() == 0));
        }
    }

    @Test
    void vectorThrustCancelsDriftAndSplitPreviewsLeaveNoPassageOnTheUnit() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, true);
            onSwing(() -> {
                fighter.setVectors(new int[] { 0, 0, 0, 1, 0, 0 });
                var path = new MovePath(moving.board.game, fighter);
                var burn = GpuFlight.thrust(path);
                var stopped = GpuFlight.of((IAero) fighter, fighter, burn, moving.board.game.getBoard());
                assertEquals(fighter.getPosition(), stopped.space().end());
                assertEquals(0, stopped.velocity());
                assertFalse(stopped.stalls());
                assertTrue(burn.isMoveLegal());
                fighter.setVectors(new int[] { 1, 1, 0, 0, 0, 0 });
                var before = List.copyOf(fighter.getPassedThrough());
                MovePath preview = SharedUtility.previewVectorMove(path);
                assertEquals(path.getFinalCoords(), preview.getLastStep().getPosition());
                assertEquals(0, path.length());
                assertEquals(before, fighter.getPassedThrough());
                return null;
            });
        }
    }

    @Test
    void vectorDragReplacesItsTurnsAndNeverFliesToAnArbitraryHex() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, true);
            GpuMovePlan plan = plan(moving);
            Coords end = fighter.getPosition().translated(1, 4);
            plan.faceToward(end.translated(2), 0);
            assertEquals(2, shown(moving).facing());
            plan.faceToward(end.translated(5), 0);
            assertEquals(1, shown(moving).traits().flight().thrust());
            assertEquals(List.of(MoveStepType.TURN_LEFT), stepTypes(moving));
            plan.undo();
            assertTrue(shown(moving).route().isEmpty());
        }
    }

    @Test
    void vectorWalkOnUsesTheEntryFacingForFreeAndSubmitsTheCombinedMovement() throws Exception {
        RulesManager rules = Game.rulesManager;
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = new MekFileParser(new File("testresources/data/mekfiles/Shilone SL-17.blk")).getEntity();
            Coords entry = new Coords(6, 16);
            Coords coast = entry.translated(1, 4);
            onSwing(() -> {
                Game game = moving.board.game;
                game.initializeRulesManager(OptionsConstants.RULES_CORE);
                game.getBoard().setBoardType(megamek.common.board.BoardType.FAR_SPACE);
                game.getOptions().getOption(OptionsConstants.ADVANCED_AERO_RULES_ADVANCED_MOVEMENT).setValue(true);
                fighter.setId(8);
                fighter.setOwner(moving.board.player);
                fighter.setStartingPos(Board.START_S);
                fighter.setDeployRound(0);
                ((IAero) fighter).setCurrentVelocity(4);
                ((IAero) fighter).setNextVelocity(4);
                game.addEntity(fighter, false);
                moving.display.selectEntity(fighter.getId());
                return null;
            });
            GpuMovePlan plan = plan(moving);
            megamekClick(moving, entry);
            assertTrue(shown(moving).setsUpEntry());
            assertEquals(4, ((IAero) fighter).getCurrentVelocityActual());
            assertTrue(fighter.wasNeverDeployed());
            plan.faceToward(entry, entry.translated(1), 0);
            assertEquals(coast, shown(moving).traits().flight().space().end());
            plan.turn(-1);
            assertEquals(entry.translated(0, 4), shown(moving).traits().flight().space().end());
            plan.clearOrWithdraw();
            assertTrue(shown(moving).traits().entering());
            assertTrue(fighter.wasNeverDeployed());
            megamekClick(moving, entry);
            plan.faceToward(entry, entry.translated(1), 0);
            var placing = shown(moving).traits().flight();
            assertEquals("4 NE", placing.space().drift());
            assertEquals(0, placing.thrust());
            moving.board.source.setEntered(fighter.getId(), true);
            assertFalse(shown(moving).setsUpEntry());
            plan.turn(-1);
            var turned = shown(moving);
            assertEquals(0, turned.facing());
            assertEquals(coast, turned.traits().flight().space().end());
            plan.advanceSpace(true);
            var flight = shown(moving).traits().flight();
            assertEquals(2, flight.thrust());
            assertEquals("1 N + 4 NE", flight.space().drift());
            assertEquals(coast, flight.space().plan().unpowered());
            assertEquals(coast.translated(0), flight.space().end());
            plan.undo();
            assertFalse(shown(moving).traits().flight().space().changed());
            plan.undo();
            assertEquals(1, shown(moving).facing());
            assertArrayEquals(new int[6], fighter.getVectors());
            plan.turn(-1);
            plan.advanceSpace(true);
            assertEquals(coast.translated(0), shown(moving).destination());
            scriptTurns(moving, LOCAL, OPPONENT);
            onSwing(() -> {
                moving.display.ready();
                return null;
            });
            verify(moving.client).moveEntity(eq(fighter.getId()), argThat(path ->
                  path.getStep(0).getType() == MoveStepType.DEPLOY && path.getMpUsed() == 2
                        && path.getLastStep().getPosition().equals(coast.translated(0)) && path.getFinalFacing() == 0));
        } finally {
            Game.rulesManager = rules;
        }
    }

    @Test
    void vectorRingRotatesAtTheProjectedEndWithoutChangingMomentumAndUndoesAsOneOrder() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, true);
            GpuMovePlan plan = plan(moving);
            Snapshot before = shown(moving);
            var coast = before.traits().flight().space();
            assertEquals(List.of(0, 1, 2, 3, 2, 1), before.facingCosts());
            plan.faceFlightAt(fighter.getId(), fighter.getPosition(), 0, 3);
            assertTrue(stepTypes(moving).isEmpty());
            plan.faceFlightAt(fighter.getId(), coast.end(), 0, 3);
            Snapshot turned = shown(moving);
            assertEquals(3, turned.facing());
            assertEquals(3, turned.cost());
            assertEquals(coast.end(), turned.destination());
            assertEquals(coast.drift(), turned.traits().flight().space().drift());
            assertEquals(coast.end().translated(3), turned.traits().flight().space().next());
            plan.undo();
            assertTrue(stepTypes(moving).isEmpty());
            assertEquals(before.traits().flight(), shown(moving).traits().flight());
        }
    }

    @Test
    void vectorRotationAtMaximumThrustKeepsTheLastLegalFacingAndDrift() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            spaceFighter(moving, true);
            GpuMovePlan plan = plan(moving);
            int max = shown(moving).traits().flight().max();
            for (int i = 0; i < max - 1; i++) {
                plan.turn(1);
            }
            Snapshot last = shown(moving);
            assertEquals(-1, last.facingCosts().get((last.facing() + 2) % 6));
            plan.faceFlightAt(last.entityId(), last.destination(), 0, (last.facing() + 2) % 6);
            assertEquals(max - 1, shown(moving).cost());
            plan.turn(1);
            Snapshot full = shown(moving);
            assertEquals(max, full.cost());
            assertFalse(full.traits().flight().turnRight().able());
            assertTrue(full.facingCosts().isEmpty());
            plan.turn(1);
            Snapshot after = shown(moving);
            assertTrue(after.legal());
            assertEquals(full.facing(), after.facing());
            assertEquals(full.traits().flight(), after.traits().flight());
        }
    }

    @Test
    void vectorFlightRotatesWithoutMovingTheEndAndThrustChangesTheSubmittedDestination() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = spaceFighter(moving, true);
            GpuMovePlan plan = plan(moving);
            GpuFlight flight = shown(moving).traits().flight();
            Coords end = fighter.getPosition().translated(1, 4);
            assertEquals(end, flight.space().end());
            assertEquals("4 NE", flight.space().drift());
            assertEquals(end.translated(0), flight.space().next());
            assertTrue(flight.owed().isEmpty());
            assertEquals(0, flight.left());
            plan.flyOn();
            assertTrue(stepTypes(moving).isEmpty());
            plan.turn(1);
            Snapshot turned = shown(moving);
            assertEquals(1, turned.facing());
            assertEquals(end, turned.traits().flight().space().end());
            Coords next = end.translated(1);
            assertEquals(next, turned.traits().flight().space().next());
            plan.advanceSpace(true);
            Snapshot burned = shown(moving);
            assertEquals(next, burned.destination());
            assertEquals(end, burned.traits().flight().space().plan().unpowered());
            assertEquals(2, burned.traits().flight().thrust());
            assertEquals("5 NE", burned.traits().flight().space().drift());
            plan.turn(-1);
            var rotated = shown(moving).traits().flight().space();
            assertEquals(end, rotated.plan().unpowered());
            assertEquals("1 thrust NE", rotated.plan().thrustLabel());
            plan.advanceSpace(true);
            var combined = shown(moving).traits().flight().space();
            assertEquals(end, combined.plan().unpowered());
            assertEquals("Thrust", combined.plan().thrustLabel());
            plan.undo();
            plan.undo();
            assertArrayEquals(new int[] { 0, 4, 0, 0, 0, 0 }, fighter.getVectors());
            plan.undo();
            assertEquals(end, shown(moving).destination());
            assertEquals(List.of(MoveStepType.TURN_RIGHT), stepTypes(moving));
            plan.advanceSpace(true);
            assertEquals(next, shown(moving).destination());
            scriptTurns(moving, LOCAL, OPPONENT);
            onSwing(() -> {
                moving.display.ready();
                return null;
            });
            verify(moving.client).moveEntity(eq(fighter.getId()), argThat(path ->
                  path.getLastStep().getPosition().equals(next) && path.getFinalFacing() == 1
                        && path.getHexesMoved() == 5 && path.getMpUsed() == 2));
        }
    }

    private static Snapshot entry(boolean walkedOn, GpuMovePlan.Traits traits) {
        return new Snapshot(true, false, false, 1, Mode.OTHER, false, "", List.of(), List.of(), List.of(),
              walkedOn ? GpuMovementFixture.START : null, 0, 0, 0, EntityMovementType.MOVE_NONE, "", false, 0, 0,
              true, List.of(), false, false, true, Map.of(), Set.of(), 0, walkedOn, walkedOn, traits);
    }

    @Test
    void backwardsStepsUseTheirOwnColorBand() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            plan(moving);
            onSwing(() -> {
                Coords behind = GpuMovementFixture.START.translated(3);
                moving.board.game.getBoard().setHex(behind, new Hex());
                MovePath path = new MovePath(moving.board.game, moving.unit).addStep(MoveStepType.BACKWARDS);
                assertTrue(path.isMoveLegal());
                moving.display.plotPath(path);
                return null;
            });
            assertEquals(Band.BACK, shown(moving).route().getLast().band());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void backwardsWaypointCanTurnLeftAndContinueForward(boolean turnBeforeToggle) throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Coords behind = GpuMovementFixture.START.translated(3, 2);
            Coords destination = behind.translated(5);
            onSwing(() -> {
                moving.unit.setOriginalWalkMP(6);
                for (Coords coords : List.of(GpuMovementFixture.START.translated(3), behind, destination)) {
                    moving.board.game.getBoard().setHex(coords, new Hex());
                }
                return null;
            });
            GpuMovePlan plan = plan(moving);
            plan.setMode(Mode.BACK);
            plan.planTo(behind, 0, true);
            Snapshot backed = shown(moving);
            assertEquals(List.of(Band.BACK, Band.BACK), backed.route().stream().map(Step::band).toList());
            assertEquals(List.of(behind), pinHexes(backed));

            if (turnBeforeToggle) {
                plan.turn(-1);
            }
            Snapshot beforeToggle = shown(moving);
            plan.setMode(Mode.BACK);
            Snapshot forward = shown(moving);
            assertEquals(Mode.AUTO, forward.mode());
            assertEquals(beforeToggle.route(), forward.route(), "Changing direction keeps the planned steps");
            assertEquals(beforeToggle.pins(), forward.pins(), "Changing direction keeps the waypoints");
            if (!turnBeforeToggle) {
                plan.turn(-1);
            }
            Snapshot turned = shown(moving);
            assertEquals(5, turned.facing());
            assertEquals(5, turned.pins().getLast().facing(), "The waypoint retains its chosen facing");

            plan.planTo(destination, 0, false);
            Snapshot continued = shown(moving);
            assertEquals(turned.route(), continued.route().subList(0, turned.route().size()));
            assertEquals(List.of(MoveStepType.BACKWARDS, MoveStepType.BACKWARDS, MoveStepType.TURN_LEFT,
                  MoveStepType.FORWARDS), onSwing(() -> moving.display.getPlannedMovement().getStepVector().stream()
                  .map(MoveStep::getType).toList()));
            assertEquals(destination, continued.destination());
            assertEquals(4, continued.cost());
            assertEquals(EntityMovementType.MOVE_WALK, continued.type());
            assertTrue(continued.legal());
            assertEquals(turned.pins(), continued.pins());

            plan.undo();
            assertEquals(turned.route(), shown(moving).route());
            // Undo the turn and direction change in either order, including the waypoint's original facing.
            plan.undo();
            plan.undo();
            Snapshot undone = shown(moving);
            assertEquals(Mode.BACK, undone.mode());
            assertEquals(backed.route(), undone.route());
            assertEquals(backed.pins(), undone.pins());
            verify(moving.gui, never()).addToast(any(), anyString());
        }
    }

    @Test
    void directionChangesKeepPinnedAndDraftStepsAndCanBeUndoneOrCleared() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            onSwing(() -> {
                moving.board.game.getBoard().setHex(GpuMovementFixture.START, new Hex());
                return null;
            });
            GpuMovePlan plan = plan(moving);
            plan.planTo(NORTH_1, 0, true);
            plan.planTo(NORTH_2, 0, false);
            Snapshot before = shown(moving);
            plan.setMode(Mode.BACK);
            Snapshot backwards = shown(moving);
            assertEquals(Mode.BACK, backwards.mode());
            assertEquals(before.route(), backwards.route());
            assertEquals(before.pins(), backwards.pins());

            // The new backward leg replaces only the unpinned draft after the forward waypoint.
            plan.planTo(GpuMovementFixture.START, 0, true);
            Snapshot mixed = shown(moving);
            assertEquals(List.of(Band.WALK, Band.BACK), mixed.route().stream().map(Step::band).toList());
            assertEquals(List.of(NORTH_1, GpuMovementFixture.START), pinHexes(mixed));
            assertEquals(2, mixed.cost());
            plan.setMode(Mode.BACK);
            assertEquals(mixed.route(), shown(moving).route());
            plan.planTo(NORTH_1, 0, false);
            Snapshot continued = shown(moving);
            assertEquals(List.of(Band.WALK, Band.BACK, Band.WALK),
                  continued.route().stream().map(Step::band).toList());
            assertEquals(3, continued.cost());
            assertTrue(continued.legal());

            plan.clearRoute();
            Snapshot cleared = shown(moving);
            assertTrue(cleared.route().isEmpty() && cleared.pins().isEmpty());
            plan.undo();
            assertEquals(continued.route(), shown(moving).route());
            assertEquals(continued.pins(), shown(moving).pins());

            plan.setMode(Mode.JUMP);
            Snapshot jumping = shown(moving);
            assertEquals(Mode.JUMP, jumping.mode());
            assertTrue(jumping.route().isEmpty() && jumping.pins().isEmpty());
            plan.undo();
            assertEquals(Mode.AUTO, shown(moving).mode());
            assertEquals(continued.route(), shown(moving).route());
            assertEquals(continued.pins(), shown(moving).pins());
        }
    }

    /** interaction-test.mjs 33-52: automatic walk and run, undo, explicit walk and back, a pin, its continuation, X. */
    @Test
    void plotsPinsContinuesUndoesTurnsAndChangesModeAsThePrototype() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = plan(moving);
            // Line 33: a click plots automatic walking; the Walk button is outlined (the route's band), not pressed.
            plan.planTo(NORTH_2, 0, false);
            Snapshot walk = shown(moving);
            assertEquals(List.of("11,10 f0 WALK", "11,9 f0 WALK"), route(walk.route()));
            assertTrue(walk.active() && walk.planner() && walk.auto() && !walk.explicit() && !walk.external());
            assertEquals(Mode.AUTO, walk.mode());
            assertEquals(EntityMovementType.MOVE_WALK, walk.type());
            assertEquals(Messages.getString("GpuBoard.hud.move.walk"), walk.typeLabel());
            assertEquals(List.of(2, 3, 0), List.of(walk.cost(), walk.budget(), walk.facing()));
            assertEquals(NORTH_2, walk.destination());
            assertEquals(26, walk.envelope().size(), "The unit's envelope (GpuMoveEnvelopeCharacterizationTest)");

            // Line 36: a longer route runs.
            plan.planTo(NORTH_4, 0, false);
            Snapshot run = shown(moving);
            assertEquals(Band.RUN, run.route().getLast().band());
            assertEquals(EntityMovementType.MOVE_RUN, run.type());
            assertEquals(Messages.getString("GpuBoard.hud.move.run"), run.typeLabel());
            assertEquals(List.of(4, 5), List.of(run.cost(), run.budget()));
            assertTrue(run.auto());

            // Line 38: Backspace restores the walking draft.
            plan.undo();
            assertEquals(route(walk.route()), route(shown(moving).route()));

            // Line 41: 1 constrains to walking: pressed, the route cleared, the run band hidden.
            plan.setMode(Mode.WALK);
            Snapshot walking = shown(moving);
            assertEquals(Mode.WALK, walking.mode());
            assertTrue(walking.explicit() && !walking.auto());
            assertEquals(List.of(), walking.route());
            assertEquals(Set.of(Band.WALK), Set.copyOf(walking.envelope().values()));

            // Line 43: 1 again is automatic walking and running.
            plan.setMode(Mode.WALK);
            Snapshot automatic = shown(moving);
            assertEquals(Mode.AUTO, automatic.mode());
            assertFalse(automatic.explicit());
            assertEquals(Set.of(Band.WALK, Band.RUN), Set.copyOf(automatic.envelope().values()));

            // Ctrl+click pins a waypoint.
            plan.planTo(NORTH_1, 0, true);
            Snapshot pinned = shown(moving);
            assertEquals(List.of(NORTH_1), pinHexes(pinned));
            assertEquals(List.of("11,10 f0 WALK"), route(pinned.route()));

            // Line 50: the next click continues from the waypoint with the MP so far (from the unit it costs 2 MP),
            // and the envelope is the waypoint's, with the MP left.
            plan.planTo(NORTH_EAST, 0, false);
            Snapshot continued = shown(moving);
            assertEquals(List.of("11,10 f0 WALK", "11,10 f1 WALK", "11,10 f2 WALK", "12,11 f2 RUN"),
                  route(continued.route()));
            assertEquals(List.of(NORTH_1), pinHexes(continued));
            assertEquals(4, continued.cost());
            assertEquals(17, continued.envelope().size());

            // Line 52: X turns the final facing.
            plan.turn(1);
            Snapshot turned = shown(moving);
            assertEquals((continued.facing() + 1) % 6, turned.facing());
            assertEquals(NORTH_EAST, turned.destination());
            assertEquals(5, turned.cost());
        }
    }

    /** G9: the facing is the cheaper legal one of a re-route ending in it and a turn at the destination. */
    @Test
    void turningReRoutesWhenThatCostsLessThanTurningAtTheDestination() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = plan(moving);
            // Rough ground at the run MP: turning either way there is beyond it, and so is every re-route.
            plan.planTo(ROUGH, 0, false);
            Snapshot rough = shown(moving);
            assertEquals(-1, rough.facingCosts().get((rough.facing() + 1) % 6));
            assertEquals(-1, rough.facingCosts().get((rough.facing() + 5) % 6));
            assertEquals(List.of("11,10 f0 WALK", "11,9 f0 WALK", "11,9 f1 WALK", "12,9 f1 RUN"), route(rough.route()));
            plan.turn(1);
            plan.turn(-1);
            assertEquals(route(rough.route()), route(shown(moving).route()));
            verify(moving.gui, times(2)).addToast(ToastLevel.WARNING,
                  Messages.getString("GpuBoard.hud.move.noMpToFace"));
        }
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            // Light woods north of the unit: the hex ahead right costs 4 MP both through them (facing north-east)
            // and around them (facing north).
            onSwing(() -> {
                moving.board.game.getBoard().getHex(NORTH_1).addTerrain(new Terrain(Terrains.WOODS, 1));
                return null;
            });
            GpuMovePlan plan = plan(moving);
            plan.planTo(AHEAD_RIGHT, 0, false);
            Snapshot through = shown(moving);
            assertEquals(List.of("11,10 f0 WALK", "11,10 f1 WALK", "12,10 f1 RUN"), route(through.route()));
            assertEquals(4, through.cost());
            assertEquals(4, through.facingCosts().get(0), "Price the cheaper path, not a step added at the end");
            plan.turn(-1);
            Snapshot around = shown(moving);
            // Turning left at the destination would cost 5 MP.
            assertEquals(List.of("11,11 f1 WALK", "12,11 f1 WALK", "12,11 f0 WALK", "12,10 f0 RUN"),
                  route(around.route()));
            assertEquals(List.of(4, 0), List.of(around.cost(), around.facing()));
            verify(moving.gui, never()).addToast(any(), anyString());
            // Undo puts the route through the woods back.
            plan.undo();
            assertEquals(route(through.route()), route(shown(moving).route()));
        }
    }

    @Test
    void aRouteShowsItsPilotingRollsOnTheirHexes() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            onSwing(() -> {
                moving.board.game.getBoard().getHex(NORTH_1).addTerrain(new Terrain(Terrains.RUBBLE, 1));
                return null;
            });
            GpuMovePlan plan = plan(moving);
            plan.planTo(NORTH_2, 0, false);
            Snapshot shown = shown(moving);
            assertEquals(1, shown.rolls().size());
            GpuMovePlan.Roll roll = shown.rolls().get(0);
            assertEquals(NORTH_1, roll.coords());
            assertTrue(roll.text().matches("PSR \\d+\\+"), roll.text());
            // The plate's hover card breaks it down: the reason, the base skill first, and what it needs.
            assertEquals(1, roll.checks().size());
            GpuMovePlan.Check check = roll.checks().get(0);
            assertFalse(check.reason().isEmpty());
            assertFalse(check.modifiers().isEmpty());
            assertTrue(check.needs().startsWith("Needs " + roll.text().substring(4) + " on 2d6"), check.needs());
            assertFalse(shown.warnings().isEmpty());
        }
    }

    /** A VTOL flanking past its cruise MP and turning sideslips (TW): its roll shows where it turns into a new hex. */
    @Test
    void aFlankingVtolsTurnShowsItsSideslipRoll() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity vtol = new MekFileParser(new File("testresources/megamek/common/units/Cobra Transport VTOL.blk"))
                  .getEntity();
            onSwing(() -> {
                vtol.setElevation(2);
                return null;
            });
            select(moving, vtol, 7, new Coords(3, 16));
            GpuMovePlan plan = plan(moving);
            int cruise = vtol.getWalkMP();
            // Straight on to a hex past the cruise MP, then a turn into the next.
            plan.planTo(new Coords(3, 16 - cruise), 0, true);
            Coords turned = new Coords(4, 16 - cruise - 1);
            plan.planTo(turned, 0, false);
            Snapshot shown = shown(moving);
            assertEquals(EntityMovementType.MOVE_VTOL_RUN, shown.type());
            assertEquals(1, shown.rolls().size(), () -> "" + shown.rolls());
            assertEquals(turned, shown.rolls().get(0).coords());
            assertTrue(shown.rolls().get(0).text().matches("PSR \\d+\\+"), shown.rolls().get(0).text());
        }
    }

    @Test
    void orientationKeepsTheDestinationAndPinsAndUndoesInOneStep() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = plan(moving);
            plan.planTo(NORTH_1, 0, true);
            plan.planTo(NORTH_2, 0, false);
            Snapshot before = shown(moving);

            plan.faceToward(NORTH_2.translated(2), 0);
            Snapshot oriented = shown(moving);
            assertEquals(2, oriented.facing());
            assertEquals(before.destination(), oriented.destination());
            assertEquals(before.pins(), oriented.pins());
            assertTrue(onSwing(() -> moving.display.getPlannedMovement().isMoveLegal()));

            // Same-hex and other-board clicks add no command to undo.
            plan.faceToward(NORTH_2, 0);
            plan.faceToward(NORTH_2.translated(3), 1);
            assertEquals(route(oriented.route()), route(shown(moving).route()));
            plan.undo();
            Snapshot undone = shown(moving);
            assertEquals(route(before.route()), route(undone.route()));
            assertEquals(before.pins(), undone.pins());
            verify(moving.gui, never()).addToast(any(), anyString());
        }
    }

    /** G6, G10: an explicit walk refuses a running route; Run shows its whole reach and cuts an illegal tail. */
    @Test
    void explicitModesFilterTheRouteByItsMovementType() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = plan(moving);
            plan.setMode(Mode.WALK);
            plan.planTo(NORTH_4, 0, false);
            assertEquals(List.of(), shown(moving).route());
            verify(moving.gui).addToast(ToastLevel.WARNING, Messages.getString("GpuBoard.hud.move.notReachable",
                  Messages.getString("GpuBoard.hud.move.walk").toUpperCase(Locale.ROOT)));
            // The refusal left no undo step: one undo takes back the mode change.
            plan.undo();
            Snapshot undone = shown(moving);
            assertEquals(Mode.AUTO, undone.mode());
            assertFalse(undone.canUndo());
            plan.setMode(Mode.WALK);
            plan.planTo(NORTH_2, 0, false);
            assertEquals(List.of("11,10 f0 WALK", "11,9 f0 WALK"), route(shown(moving).route()));

            // Run: the walking and running reach as one run band; a walking route says it walks.
            plan.setMode(Mode.RUN);
            Snapshot running = shown(moving);
            assertEquals(List.of(), running.route(), "A mode change clears the route");
            assertEquals(Set.of(Band.RUN), Set.copyOf(running.envelope().values()));
            plan.planTo(NORTH_2, 0, false);
            assertEquals(Messages.getString("GpuBoard.hud.move.walkRunOnly"), shown(moving).typeLabel());

            // Beyond the run MP: the illegal tail is cut off, with the mode's toast.
            plan.planTo(NORTH_5, 0, false);
            assertEquals(List.of("11,10 f0 WALK", "11,9 f0 WALK", "11,8 f0 WALK", "11,7 f0 RUN"),
                  route(shown(moving).route()));
            verify(moving.gui).addToast(ToastLevel.WARNING, Messages.getString("GpuBoard.hud.move.notReachable",
                  Messages.getString("GpuBoard.hud.move.run").toUpperCase(Locale.ROOT)));

            // Automatic movement names the run MP.
            plan.setMode(Mode.RUN);
            plan.planTo(NORTH_5, 0, false);
            settle();
            verify(moving.gui).addToast(ToastLevel.WARNING, Messages.getString("GpuBoard.hud.move.beyondRunningMp"));

            // Jump: one landing hex, no waypoints; Jump again is automatic movement.
            plan.setMode(Mode.JUMP);
            Snapshot jumping = shown(moving);
            assertEquals(Mode.JUMP, jumping.mode());
            assertEquals(Set.of(Band.JUMP), Set.copyOf(jumping.envelope().values()));
            plan.planTo(NORTH_2, 0, true);
            settle();
            verify(moving.gui).addToast(ToastLevel.WARNING, Messages.getString("GpuBoard.hud.move.jumpSingleHex"));
            plan.planTo(NORTH_2, 0, false);
            Snapshot jumped = shown(moving);
            assertEquals(Band.JUMP, jumped.route().getLast().band());
            assertFalse(jumped.canPin());
            int landing = (jumped.facing() + 3) % 6;
            assertEquals(jumped.cost(), jumped.facingCosts().get(landing));
            plan.faceAt(jumped.entityId(), NORTH_2, 0, landing);
            Snapshot landed = shown(moving);
            assertEquals(landing, landed.facing());
            assertEquals(jumped.cost(), landed.cost());
            assertEquals(NORTH_2, landed.destination());
            int toward = (landing + 2) % 6;
            plan.faceToward(NORTH_2.translated(toward, 3), 0);
            Snapshot aimed = shown(moving);
            assertEquals(toward, aimed.facing());
            assertEquals(NORTH_2, aimed.destination());
            assertEquals(jumped.cost(), aimed.cost());
            assertEquals(Band.JUMP, aimed.route().getLast().band());
            plan.setMode(Mode.JUMP);
            assertEquals(Mode.AUTO, shown(moving).mode());
        }
    }

    /** A.7: a path changed elsewhere is kept as pinned, continued by a click and undone step by step. */
    @Test
    void aPathChangedElsewhereTurnsThePlanExternal() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = plan(moving);
            plan.planTo(NORTH_2, 0, false);
            assertFalse(shown(moving).external());
            // A Swing click extends MegaMek's path from its end.
            onSwing(() -> {
                for (int type : new int[] { BoardViewEvent.BOARD_HEX_DRAGGED, BoardViewEvent.BOARD_HEX_CLICKED }) {
                    moving.display.hexMoused(new BoardViewEvent(moving.board.view, NORTH_3, type, 0,
                          MouseEvent.BUTTON1));
                }
                return null;
            });
            Snapshot clicked = shown(moving);
            assertTrue(clicked.external() && clicked.canUndo());
            assertEquals(List.of(NORTH_3), pinHexes(clicked), "Everything so far is pinned");
            assertEquals(List.of("11,10 f0 WALK", "11,9 f0 WALK", "11,8 f0 WALK"), route(clicked.route()));

            plan.planTo(NORTH_4, 0, false);
            assertEquals(List.of("11,10 f0 WALK", "11,9 f0 WALK", "11,8 f0 WALK", "11,7 f0 RUN"),
                  route(shown(moving).route()));
            plan.undo();
            assertEquals(route(clicked.route()), route(shown(moving).route()), "The plan's own step is undone");
            // Then MegaMek's Backspace: one step at a time.
            plan.undo();
            Snapshot backspace = shown(moving);
            assertEquals(List.of("11,10 f0 WALK", "11,9 f0 WALK"), route(backspace.route()));
            assertEquals(List.of(NORTH_2), pinHexes(backspace));

            // A gear chosen elsewhere (Swing's Jump command clears the path): the plan follows its mode.
            moving.command(MoveCommand.MOVE_JUMP);
            Snapshot jump = shown(moving);
            assertEquals(Mode.JUMP, jump.mode());
            assertTrue(jump.explicit());
            assertEquals(List.of(), jump.route());
            assertFalse(jump.external() || jump.canUndo());
            assertEquals(List.of(), jump.pins());
        }
    }

    /** G11: undo covers the last sixty plan commands. */
    @Test
    void undoKeepsTheLastSixtyPlanCommands() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = plan(moving);
            for (int command = 0; command <= GpuMovePlan.UNDO_LIMIT; command++) {
                plan.planTo(((command % 2) == 0) ? NORTH_1 : NORTH_2, 0, false);
            }
            assertEquals(NORTH_1, shown(moving).destination());
            for (int command = 0; command < GpuMovePlan.UNDO_LIMIT; command++) {
                plan.undo();
            }
            Snapshot oldest = shown(moving);
            assertEquals(List.of("11,10 f0 WALK"), route(oldest.route()), "The first plot; its own undo step is gone");
            assertFalse(oldest.canUndo());
            plan.undo();
            assertEquals(route(oldest.route()), route(shown(moving).route()));
        }
    }

    /** G19: switching units discards the plan, its mode and its undo steps. */
    @Test
    void switchingUnitsDiscardsThePlan() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = plan(moving);
            plan.setMode(Mode.WALK);
            plan.planTo(NORTH_1, 0, true);
            plan.planTo(NORTH_2, 0, false);
            assertEquals(List.of(NORTH_1), pinHexes(shown(moving)));
            for (Entity unit : List.of(moving.board.entity, moving.unit)) {
                onSwing(() -> {
                    moving.display.selectEntity(unit.getId());
                    return null;
                });
                Snapshot selected = shown(moving);
                assertEquals(unit.getId(), selected.entityId());
                assertEquals(Mode.AUTO, selected.mode());
                assertEquals(List.of(), selected.route());
                assertEquals(List.of(), selected.pins());
                assertFalse(selected.canUndo());
            }
        }
    }

    @Test
    void standFacingIsFreeAndAbsoluteAndDoesNotCommitTheMove() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            onSwing(() -> {
                moving.board.game.getOptions()
                      .getOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_CAREFUL_STAND).setValue(true);
                moving.unit.setProne(true);
                moving.display.selectEntity(moving.unit.getId());
                return null;
            });
            GpuMovePlan plan = plan(moving);
            plan.toggleStand();
            Snapshot stood = shown(moving);
            assertEquals(moving.unit.getPosition(), stood.destination());
            assertEquals(java.util.Collections.nCopies(6, stood.cost()), stood.facingCosts());
            plan.faceAt(stood.entityId(), stood.destination(), 0, 3);
            Snapshot turned = shown(moving);
            assertEquals(3, turned.facing());
            assertEquals(stood.cost(), turned.cost());
            assertEquals(stood.rolls(), turned.rolls());
            assertTrue(moving.unit.isProne());
            assertEquals(0, moving.unit.getFacing());
            plan.faceAt(stood.entityId(), stood.destination(), 0, 1);
            assertEquals(List.of(MoveStepType.GET_UP, MoveStepType.TURN_RIGHT), stepTypes(moving));
            plan.undo();
            assertEquals(turned.route(), shown(moving).route());
            plan.undo();
            assertEquals(stood.route(), shown(moving).route());
            plan.standCarefully(true);
            Snapshot careful = shown(moving);
            assertEquals(java.util.Collections.nCopies(6, careful.cost()), careful.facingCosts());
            plan.faceAt(careful.entityId(), careful.destination(), 0, 1);
            assertEquals(1, shown(moving).facing());
            plan.standCarefully(false);
            plan.planTo(NORTH_EAST, 0, false);
            assertEquals(NORTH_EAST, shown(moving).destination());
            assertEquals(MoveStepType.GET_UP, stepTypes(moving).getFirst());
            assertEquals(MoveStepType.TURN_RIGHT, stepTypes(moving).get(1));
        }
    }

    /**
     * A prone Mek's stand is part of the plan: Stand up puts MegaMek's Get Up first, a plotted route keeps it, the
     * careful choice swaps it for a careful stand without losing the route, and Stand up again takes it, and the route
     * after it, out.
     */
    @Test
    void aProneMekPlansItsStand() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            onSwing(() -> {
                moving.board.game.getOptions()
                      .getOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_CAREFUL_STAND).setValue(true);
                moving.unit.setProne(true);
                moving.display.selectEntity(moving.unit.getId());
                return null;
            });
            GpuMovePlan plan = plan(moving);
            GpuStandUp down = shown(moving).traits().stand();
            assertNotNull(down, "A prone Mek has a stand");
            assertEquals("not while down", shown(moving).traits().held().jump(), "A Mek down can't jump");
            assertNull(shown(moving).traits().held().move(), "but it may stand and walk");
            assertTrue(down.able());
            assertFalse(down.planned());
            assertTrue(down.normal().rolls());
            assertNotNull(down.carefulRoll(), "Careful standing is on and the Sagittaire walks 3");
            assertTrue(down.carefulRoll().target() < down.normal().target(), "A careful stand is easier");

            plan.toggleStand();
            assertTrue(shown(moving).traits().stand().planned());
            assertEquals(List.of(MoveStepType.GET_UP), stepTypes(moving));
            plan.planTo(NORTH_1, 0, false);
            assertEquals(MoveStepType.GET_UP, stepTypes(moving).getFirst());
            assertEquals(NORTH_1, shown(moving).destination());

            // The careful stand spends the walk MP: the route after it is cut, and undo brings it back.
            plan.standCarefully(true);
            GpuStandUp careful = shown(moving).traits().stand();
            assertTrue(careful.planned() && careful.careful());
            assertEquals(List.of(MoveStepType.CAREFUL_STAND), stepTypes(moving));
            assertFalse(careful.retry(), "A failed careful stand ends the move");
            plan.undo();
            assertEquals(MoveStepType.GET_UP, stepTypes(moving).getFirst());
            assertFalse(onSwing(moving.unit::isCarefulStand), "Undo stands normally again");
            assertEquals(NORTH_1, shown(moving).destination(), "Undo restores the route after the stand");

            plan.toggleStand();
            assertFalse(shown(moving).traits().stand().planned());
            assertEquals(List.of(), stepTypes(moving));
            plan.undo();
            assertEquals(MoveStepType.GET_UP, stepTypes(moving).getFirst(), "Undo puts the stand back");
        }
    }

    private static List<MoveStepType> stepTypes(GpuMovementFixture moving) throws Exception {
        settle();
        return onSwing(() -> moving.display.getPlannedMovement().getStepVector().stream().map(MoveStep::getType)
              .toList());
    }

    /**
     * A carrier's passengers (mock 8): Unload adds the platoon's unload and stays lit, a new route keeps it at the
     * route's end, pressing it again takes it back, and one Undo restores it. Driving onto a platoon doesn't load it;
     * its Load chip does, and Confirm sends the load. A carrier that loads can't also unload.
     */
    @Test
    void aCarrierUnloadsAndLoadsAtItsRoutesEnd() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity apc = selectApc(moving);
            GpuMovePlan plan = plan(moving);
            GpuTransport aboard = shown(moving).traits().transport();
            assertNotNull(aboard, "A ground carrier has a transport");
            GpuTransport.Cargo platoon = aboard.cargo().getFirst();
            assertEquals(8, platoon.id());
            assertTrue(platoon.able(), String.valueOf(platoon.why()));
            assertFalse(platoon.beside(), "Infantry leave into the carrier's hex");

            plan.unload(8);
            assertEquals(List.of(MoveStepType.UNLOAD), stepTypes(moving));
            assertTrue(shown(moving).traits().transport().cargo().getFirst().planned());
            plan.planTo(TWO_NORTH_OF_TANK, 0, false);
            assertEquals(MoveStepType.UNLOAD, stepTypes(moving).getLast(), "The unload follows the route");
            assertTrue(stepTypes(moving).size() > 1);
            plan.unload(8);
            assertFalse(stepTypes(moving).contains(MoveStepType.UNLOAD), "Unload again takes it back");
            plan.undo();
            assertEquals(MoveStepType.UNLOAD, stepTypes(moving).getLast(), "One Undo restores it");

            plan.unload(8);
            addPlatoon(moving, 9, NORTH_OF_TANK);
            assertEquals(List.of(9), shown(moving).traits().transport().reachable().stream()
                  .map(GpuTransport.Rider::id).toList(), "A platoon the carrier can drive to is ringed");
            plan.planTo(NORTH_OF_TANK, 0, false);
            assertFalse(stepTypes(moving).contains(MoveStepType.LOAD), "Routing onto it only drives there");
            assertFalse(shown(moving).traits().transport().riders().getFirst().planned());
            plan.load(9);
            assertEquals(MoveStepType.LOAD, stepTypes(moving).getLast(), "Load boards it");
            plan.load(9);
            assertFalse(stepTypes(moving).contains(MoveStepType.LOAD), "Load again takes it back");
            assertEquals(NORTH_OF_TANK, shown(moving).destination(), "and keeps the route");
            plan.load(9);
            assertEquals(MoveStepType.LOAD, stepTypes(moving).getLast());
            GpuTransport loading = shown(moving).traits().transport();
            assertEquals(1, loading.loads());
            assertFalse(loading.cargo().getFirst().able(), "A carrier that loads can't unload");
            plan.unload(8);
            assertFalse(stepTypes(moving).contains(MoveStepType.UNLOAD), "and its Unload is refused");
            assertEquals(apc.getId(), shown(moving).entityId());
            scriptTurns(moving, LOCAL, OPPONENT);
            onSwing(() -> {
                moving.display.ready();
                return null;
            });
            verify(moving.client).moveEntity(eq(apc.getId()), argThat(path -> path.contains(MoveStepType.LOAD)));
        }
    }

    /**
     * A ground unit's Evade (mock 8, panel 5) is a step at the route's end: a new route keeps it, Evade again takes it
     * out and one Undo restores it. A jump drops it, and Evade is refused while the route jumps.
     */
    @Test
    void aMekEvadesAtItsRoutesEndButNotAfterAJump() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            onSwing(() -> {
                moving.board.game.getOptions().getOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_EVADE)
                      .setValue(true);
                moving.display.selectEntity(moving.unit.getId());
                return null;
            });
            GpuMovePlan plan = plan(moving);
            GpuGroundActions.Evade evade = shown(moving).traits().ground().evade();
            assertNotNull(evade, "TacOps evade gives a Mek the Evade slot");
            assertEquals(1, evade.bonus());
            assertEquals(2, evade.heat());

            plan.planTo(NORTH_1, 0, false);
            plan.groundEvade();
            assertEquals(MoveStepType.EVADE, stepTypes(moving).getLast());
            assertTrue(shown(moving).traits().ground().evade().planned());
            plan.planTo(NORTH_2, 0, false);
            assertEquals(MoveStepType.EVADE, stepTypes(moving).getLast(), "A new route keeps the evade");
            assertEquals(NORTH_2, shown(moving).destination());
            plan.groundEvade();
            assertFalse(stepTypes(moving).contains(MoveStepType.EVADE), "Evade again takes it out");
            int still = shown(moving).tmm();
            plan.undo();
            assertEquals(MoveStepType.EVADE, stepTypes(moving).getLast(), "One Undo restores it");
            assertEquals(still + evade.bonus(), shown(moving).tmm(), "Attackers add the evasion to the move's TMM");

            plan.setMode(Mode.JUMP);
            plan.planTo(NORTH_2, 0, false);
            assertFalse(stepTypes(moving).contains(MoveStepType.EVADE), "A jump drops the evade");
            assertNotNull(shown(moving).traits().ground().evade().why());
            plan.groundEvade();
            assertFalse(stepTypes(moving).contains(MoveStepType.EVADE), "and Evade is refused while it jumps");
        }
    }

    /** Lay mine (mock 8, panel 6) lays the dispenser's mine where the route ends, and keeps it there on a new route. */
    @Test
    void aTankLaysAMineWhereItsRouteEnds() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity tank = new MekFileParser(new File("testresources/megamek/common/units/Bulldog Medium Tank.blk"))
                  .getEntity();
            tank.addEquipment(EquipmentType.get("ISVehicularMineDispenser"), Tank.LOC_BODY);
            tank.addEquipment(EquipmentType.get("ISVehicularMineDispenser"), Tank.LOC_RIGHT);
            int carried = tank.getMisc().stream().filter(mount -> mount.getType().hasFlag(
                  MiscType.F_VEHICLE_MINE_DISPENSER)).mapToInt(MiscMounted::getUsableShotsLeft).sum();
            select(moving, tank, 6, TANK);
            GpuMovePlan plan = plan(moving);
            List<GpuGroundActions.Mine> mines = shown(moving).traits().ground().mines();
            assertEquals(1, mines.size(), "Two dispensers of one type are one choice");
            GpuGroundActions.Mine mine = mines.getFirst();
            assertTrue(mine.left() > 0);
            assertEquals(carried, mine.left(), "The choice counts the mines in both dispensers");

            plan.layMine(mine.index(), mine.setting());
            assertEquals(List.of(MoveStepType.LAY_MINE), stepTypes(moving), "Without a route it lays in its own hex");
            assertNotNull(shown(moving).traits().ground().laying());
            assertTrue(onSwing(() -> moving.display.getButDone().isEnabled()), "Done sends a mine laid in place");
            plan.cancelMine();

            plan.planTo(NORTH_OF_TANK, 0, false);
            plan.layMine(mine.index(), mine.setting());
            assertEquals(MoveStepType.LAY_MINE, stepTypes(moving).getLast());
            assertNotNull(shown(moving).traits().ground().laying());
            plan.planTo(TWO_NORTH_OF_TANK, 0, false);
            assertEquals(MoveStepType.LAY_MINE, stepTypes(moving).getLast(), "A new route keeps the mine at its end");
            assertEquals(List.of(TWO_NORTH_OF_TANK), shown(moving).rolls().stream()
                  .filter(roll -> roll.tone() == GpuMovePlan.Tone.GO)
                  .filter(roll -> roll.text().equals(Messages.getString("GpuBoard.hud.roll.mine", mine.name())))
                  .map(GpuMovePlan.Roll::coords).toList(), "A plate marks the hex the mine goes in");
            plan.cancelMine();
            assertFalse(stepTypes(moving).contains(MoveStepType.LAY_MINE));
            assertNull(shown(moving).traits().ground().laying());
            assertTrue(shown(moving).rolls().stream().noneMatch(roll -> roll.tone() == GpuMovePlan.Tone.GO));
        }
    }

    /** G20: a non-planner aerospace unit's route is MegaMek's path; the plan's commands leave it alone. */
    @Test
    void anAerospaceUnitsRouteIsMegaMeksPath() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            onSwing(() -> {
                // MegaMek's board click (GpuBoardSource.click) plots it.
                for (int type : new int[] { BoardViewEvent.BOARD_HEX_DRAGGED, BoardViewEvent.BOARD_HEX_CLICKED }) {
                    moving.display.hexMoused(new BoardViewEvent(moving.board.view, new Coords(4, 9), type, 0,
                          MouseEvent.BUTTON1));
                }
                return null;
            });
            GpuMovePlan plan = plan(moving);
            Snapshot aero = shown(moving);
            assertTrue(aero.active());
            assertFalse(aero.planner() || aero.canPin());
            assertTrue(aero.canUndo(), "A flight undoes its last step");
            assertNotNull(aero.traits().flight());
            assertTrue(GpuMovePlan.drawsRoute(aero), "The board draws the flight's route as the planner's");
            assertEquals(Mode.OTHER, aero.mode());
            List<Coords> path = onSwing(() -> moving.display.getPlannedMovement().getStepVector().stream()
                  .map(MoveStep::getPosition).toList());
            assertEquals(List.of(new Coords(4, 11), new Coords(4, 10), new Coords(4, 9)), path);
            assertEquals(path, aero.route().stream().map(Step::coords).toList(), "The route is the path");
            assertEquals(List.of(), aero.pins());

            plan.planTo(new Coords(4, 8), 0, false);
            plan.setMode(Mode.WALK);
            assertEquals(path, shown(moving).route().stream().map(Step::coords).toList());
        }
    }

    /**
     * A flight owes its velocity's hexes straight ahead: they run to the map's edge, where it would fly off with the
     * rest unused. Its turns wait for the hexes a ground map wants first; Fly on flies up to where the first turn opens
     * up, then on, and one undo takes each run back.
     */
    @Test
    void aFlightOwesItsHexesStraightAheadAndFliesThemOnInOneUndo() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            onSwing(() -> {
                for (int type : new int[] { BoardViewEvent.BOARD_HEX_DRAGGED, BoardViewEvent.BOARD_HEX_CLICKED }) {
                    moving.display.hexMoused(new BoardViewEvent(moving.board.view, new Coords(4, 9), type, 0,
                          MouseEvent.BUTTON1));
                }
                return null;
            });
            GpuMovePlan plan = plan(moving);
            GpuFlight flight = shown(moving).traits().flight();
            assertEquals(3, flight.flown());
            assertEquals(48, flight.total(), "Velocity 3 is 48 hexes on a ground map");
            List<Coords> owed = flight.owed().stream().map(GpuFlight.Owed::coords).toList();
            assertEquals(new Coords(4, 8), owed.getFirst());
            assertEquals(new Coords(4, 0), owed.getLast());
            assertNotNull(flight.exit());
            assertEquals(GpuFlight.Edge.NORTH, flight.exit().edge());
            assertEquals(new Coords(4, 0), flight.exit().from());
            assertEquals(45 - owed.size(), flight.exit().unused());
            assertFalse(flight.turnLeft().able(), "A ground map wants 8 hexes before the first turn");
            assertEquals(Messages.getString("GpuBoard.hud.flight.turn.briefIn", 5), flight.turnLeft().brief());
            assertEquals(GpuFlight.Mark.NONE, flight.owed().getFirst().mark());
            assertTrue(flight.owed().stream().anyMatch(hex -> hex.mark() != GpuFlight.Mark.NONE),
                  "Turns open up along the way");

            assertEquals(new GpuFlight.FlyOn(5, GpuFlight.Stop.TURN), flight.flyOn(),
                  "Fly on stops where the first turn opens up");

            plan.flyOn();
            GpuFlight turning = shown(moving).traits().flight();
            assertEquals(new Coords(4, 4), shown(moving).route().getLast().coords());
            assertTrue(turning.turnLeft().able(), "It may turn where Fly on stopped");
            Coords before = new Coords(4, 4);
            for (int i = 0; i < 4 && !shown(moving).traits().flight().owed().isEmpty(); i++) {
                before = shown(moving).route().getLast().coords();
                plan.flyOn();
            }
            GpuFlight on = shown(moving).traits().flight();
            assertEquals(List.of(), on.owed());
            assertEquals(new Coords(4, 0), shown(moving).route().getLast().coords());
            assertEquals(flight.exit().unused(), on.exit().unused(), "The edge leaves the same hexes unused");
            plan.undo();
            assertEquals(before, shown(moving).route().getLast().coords(), "One undo takes Fly on back");
        }
    }

    /**
     * A flight's actions follow MegaMek's rules: at velocity 3 a loop needs 4, an Immelmann is open before the first
     * hex and closed after it; Evade costs 2 thrust and gives attackers +3, toggles on and off in the path, and its
     * thrust is spent and given back.
     */
    @Test
    void aFlightsActionsFollowTheRulesAndEvadeTogglesInThePath() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectAirborneFighter(moving);
            GpuMovePlan plan = plan(moving);
            GpuFlight flight = shown(moving).traits().flight();
            GpuFlightActions actions = flight.actions();
            GpuFlightActions.Maneuver loop = actions.maneuvers().getFirst();
            assertEquals(ManeuverType.MAN_LOOP, loop.type());
            assertEquals(Messages.getString("GpuBoard.hud.flight.why.velocity", 4, 3), loop.why());
            assertTrue(actions.maneuvers().get(ManeuverType.MAN_IMMELMAN - 1).able(), "Immelmann is open at velocity 3");
            assertEquals(new GpuFlightActions.Evade(false, 2, fighter.getEvasionBonus(), false, null),
                  actions.evade());

            plan.evade(true);
            GpuFlight evading = shown(moving).traits().flight();
            assertTrue(evading.actions().evade().planned());
            assertEquals(flight.thrust() + 2, evading.thrust(), "Evading spends 2 thrust");
            assertTrue(onSwing(() -> moving.display.getPlannedMovement().contains(MoveStepType.EVADE)));
            plan.evade(false);
            assertFalse(shown(moving).traits().flight().actions().evade().planned());
            assertEquals(flight.thrust(), shown(moving).traits().flight().thrust(), "Its thrust is given back");

            flyTo(moving, new Coords(4, 9));
            GpuFlightActions flown = shown(moving).traits().flight().actions();
            assertEquals(Messages.getString("GpuBoard.hud.flight.why.first"),
                  flown.maneuvers().get(ManeuverType.MAN_IMMELMAN - 1).why(), "Only before the first hex");
            assertFalse(flown.evade().planned());
        }
    }

    /**
     * A maneuver plots its steps as MegaMek's addManeuver does: a Split-S at altitude 5 dives 2 and speeds up. It is
     * then the turn's maneuver, and one Undo takes all its steps back. A loop at velocity 3 is refused and leaves the
     * path as it was.
     */
    @Test
    void aManeuverPlotsItsStepsAndOneUndoTakesItBack() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            GpuMovePlan plan = plan(moving);
            assertTrue(shown(moving).traits().flight().actions().maneuvers().get(ManeuverType.MAN_SPLIT_S - 1).able());
            int length = onSwing(() -> moving.display.getPlannedMovement().length());

            plan.maneuver(ManeuverType.MAN_LOOP);
            assertEquals(length, onSwing(() -> moving.display.getPlannedMovement().length()), "A loop needs velocity 4");

            plan.maneuver(ManeuverType.MAN_SPLIT_S);
            assertTrue(onSwing(() -> moving.display.getPlannedMovement().contains(MoveStepType.MANEUVER)));
            assertEquals(length + 4, onSwing(() -> moving.display.getPlannedMovement().length()),
                  "Maneuver, down, down and accelerate");
            GpuFlight split = shown(moving).traits().flight();
            assertEquals(ManeuverType.MAN_SPLIT_S, split.actions().planned());
            assertEquals(3, shown(moving).traits().elevation(), "It dives 2 levels");

            plan.undo();
            assertEquals(length, onSwing(() -> moving.display.getPlannedMovement().length()), "One Undo takes it back");
            assertEquals(ManeuverType.MAN_NONE, shown(moving).traits().flight().actions().planned());
        }
    }

    /**
     * After a Split-S the facing it comes out on is open: a turn there is one of its own free steps and leaves it open,
     * the route's plate at its hex names it and its thrust, and one Undo still takes the whole maneuver back.
     */
    @Test
    void aSplitSTurnsFreeToItsFacingAndItsPlateNamesIt() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            GpuMovePlan plan = plan(moving);
            int length = onSwing(() -> moving.display.getPlannedMovement().length());
            plan.maneuver(ManeuverType.MAN_SPLIT_S);
            GpuMovePlan.Snapshot split = shown(moving);
            assertEquals(ManeuverType.MAN_SPLIT_S, split.traits().flight().actions().facing());
            String name = GpuFlightActions.name(ManeuverType.MAN_SPLIT_S);
            assertTrue(split.rolls().stream().anyMatch(roll -> roll.text().startsWith(name + " · ")),
                  "The plate names the maneuver");
            int used = onSwing(() -> moving.display.getPlannedMovement().getMpUsed());

            plan.turn(1);
            plan.turn(1);
            GpuMovePlan.Snapshot turned = shown(moving);
            assertEquals((split.facing() + 2) % 6, turned.facing(), "Two turns right");
            assertEquals(used, (int) onSwing(() -> moving.display.getPlannedMovement().getMpUsed()), "Free");
            assertEquals(ManeuverType.MAN_SPLIT_S, turned.traits().flight().actions().facing(), "Still open");
            plan.turn(-1);
            assertEquals((split.facing() + 1) % 6, shown(moving).facing(), "A turn back replaces one");
            assertEquals(length + 5, onSwing(() -> moving.display.getPlannedMovement().length()));
            assertEquals(java.util.Collections.nCopies(6, used), split.facingCosts());
            plan.faceFlightAt(split.entityId(), split.destination(), 0, (split.facing() + 3) % 6);
            assertEquals((split.facing() + 3) % 6, shown(moving).facing());
            assertEquals(used, shown(moving).cost());

            plan.undo();
            assertEquals(length, onSwing(() -> moving.display.getPlannedMovement().length()), "One Undo takes it back");
        }
    }

    /**
     * A spheroid in atmosphere turns free in place, though MegaMek's display disables its Turn command: the turn
     * arrows and a drag toward a hex both turn it, spending no thrust.
     */
    @Test
    void aSpheroidInAtmosphereTurnsFreeInPlace() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity union = selectCarrier(moving);
            GpuMovePlan plan = plan(moving);
            int facing = shown(moving).facing();

            plan.turn(1);
            assertEquals((facing + 1) % 6, shown(moving).facing(), "The turn arrow turns it");
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().getMpUsed()), "for free");
            assertEquals(union.getPosition(), onSwing(() -> moving.display.getPlannedMovement().getFinalCoords()));

            plan.faceToward(union.getPosition().translated((facing + 3) % 6), 0);
            assertEquals((facing + 3) % 6, shown(moving).facing(), "A drag turns it to face the hex");
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().getMpUsed()));

            GpuFlight flight = shown(moving).traits().flight();
            assertNotNull(flight.spheroid(), "It moves as a spheroid");
            assertEquals(8, flight.spheroid().reach());
            assertTrue(flight.spheroid().sinks(), "Spending no thrust drops it an altitude");
            assertTrue(flight.owed().isEmpty(), "Its velocity owes nothing");

            Coords target = union.getPosition().translated((facing + 3) % 6, 3);
            onSwing(() -> {
                moving.display.plotTo(target, 0);
                return null;
            });
            flight = shown(moving).traits().flight();
            assertEquals(1, flight.thrust(), "A move costs 1 thrust");
            assertFalse(flight.spheroid().sinks(), "and holds its altitude");
        }
    }

    /**
     * A flight at altitude 1 arms its landing (mock 7): the path becomes MegaMek's single LAND step, the strip is the 8
     * hexes straight ahead with its control roll, and the route's plate names it. One Undo disarms it.
     */
    @Test
    void aLandingArmsWithItsStripAndOneUndoDisarmsIt() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Coords start = selectLowFighter(moving).getPosition();
            GpuMovePlan plan = plan(moving);
            GpuFlightActions.Approach strip = shown(moving).traits().flight().actions().landing().strip();
            assertTrue(strip.able(), String.valueOf(strip.why()));
            assertEquals(5, strip.length(), "A STOL fighter");
            assertEquals(5, strip.hexes().size());
            assertEquals(start.translated(0), strip.hexes().getFirst(), "Straight ahead, north");
            assertEquals(start.translated(0, 5), strip.hexes().getLast());

            plan.previewFlight(shown(moving).entityId(), MoveStepType.LAND);
            var preview = shown(moving).traits().flight().actions().landing();
            assertEquals(MoveStepType.LAND, preview.preview());
            assertNull(preview.armed());
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().length()));
            plan.previewFlight(shown(moving).entityId(), null);
            assertNull(shown(moving).traits().flight().actions().landing().preview());

            plan.land(false);
            GpuMovePlan.Snapshot armed = shown(moving);
            assertEquals(MoveStepType.LAND, armed.traits().flight().actions().landing().armed());
            assertEquals(1, onSwing(() -> moving.display.getPlannedMovement().length()));
            String named = Messages.getString("GpuBoard.hud.roll.land", 5);
            assertTrue(armed.rolls().stream().anyMatch(roll -> roll.text().startsWith(named)), "The plate names it");
            assertTrue(armed.rolls().stream().noneMatch(roll -> roll.text().contains("End Phase")),
                  "The landing control roll resolves during movement");
            // MegaMek keeps the airborne sentinel elevation (999) on the LAND step; the route sets down on the hex.
            assertTrue(armed.route().getLast().level() < 5, "The route ends on the ground, not 999 levels up");

            plan.flyOn();
            assertEquals(1, onSwing(() -> moving.display.getPlannedMovement().length()), "Nothing follows a landing");

            plan.undo();
            assertNull(shown(moving).traits().flight().actions().landing().armed(), "One Undo disarms it");
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().length()));

            plan.land(false);
            int actor = shown(moving).entityId();
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
            doReturn(JOptionPane.YES_OPTION).when(moving.gui).askYesNo(anyString(), anyString(), any());
            scriptTurns(moving, LOCAL, OPPONENT);
            onSwing(() -> {
                moving.display.ready();
                return null;
            });
            verify(moving.client).moveEntity(eq(actor), argThat(path -> path.contains(MoveStepType.LAND)));
        }
    }

    /** A ground unit on the strip blocks the landing: the strip says how far ahead and why, and Land plots nothing. */
    @Test
    void aBlockedStripSaysWhereAndWontArm() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Coords start = selectLowFighter(moving).getPosition();
            Entity tank = new MekFileParser(new File("testresources/megamek/common/units/Bulldog Medium Tank.blk"))
                  .getEntity();
            onSwing(() -> {
                tank.setId(9);
                tank.setOwner(moving.board.player);
                tank.setPosition(start.translated(0, 4));
                tank.setDeployed(true);
                moving.board.game.addEntity(tank, false);
                moving.board.source.refresh();
                return null;
            });
            GpuMovePlan plan = plan(moving);
            GpuFlightActions.Approach strip = shown(moving).traits().flight().actions().landing().strip();
            assertFalse(strip.able());
            assertNotNull(strip.why());
            assertEquals(start.translated(0, 4), strip.blocked());
            assertEquals(4, strip.distance());

            plan.previewFlight(shown(moving).entityId(), MoveStepType.LAND);
            assertEquals(MoveStepType.LAND, shown(moving).traits().flight().actions().landing().preview());
            plan.land(false);
            assertNull(shown(moving).traits().flight().actions().landing().armed());
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().length()));
        }
    }

    @Test
    void ramOddsIncludePilotResolveEvenForAnAutomaticHit() {
        Coords hex = new Coords(4, 4);
        assertEquals(8.3, new GpuFlightActions.Ram(11, "Stuka", hex, 0, TargetRoll.AUTOMATIC_SUCCESS,
              32, 48, null).odds());
        assertEquals(0.2, new GpuFlightActions.Ram(11, "Stuka", hex, 0, 12, 32, 48, null).odds());
        assertEquals(0, new GpuFlightActions.Ram(11, "Stuka", hex, 0, 7, 0, 0, "Out of reach").odds());
    }

    /**
     * A fighter at the end of the flight can be rammed. A pending one and one reached too early cannot.
     */
    @Test
    void aRamPicksItsTargetOnTheMapAndOneUndoDisarmsIt() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectRammer(moving);
            Coords near = fighter.getPosition().translated(0, 16);
            addEnemyFighter(moving, 11, near, true);
            addEnemyFighter(moving, 12, fighter.getPosition().translated(0, 4), false);
            addEnemyFighter(moving, 13, fighter.getPosition().translated(0, 2), true);
            GpuMovePlan plan = plan(moving);

            plan.ram();
            GpuFlightActions.Ramming picking = shown(moving).traits().flight().actions().ramming();
            assertTrue(picking.picking());
            assertEquals(3, picking.targets().size());
            assertEquals(1, picking.able());
            assertEquals(Messages.getString("GpuBoard.hud.flight.ramPending"),
                  picking.targets().stream().filter(t -> t.id() == 12).findFirst().orElseThrow().why());
            assertEquals(Messages.getString("GpuBoard.hud.flight.ramTooSoon"),
                  picking.targets().stream().filter(t -> t.id() == 13).findFirst().orElseThrow().why());
            GpuFlightActions.Ram target = picking.targets().getFirst();
            assertEquals(11, target.id(), "Able targets first");
            assertTrue(target.deals() > 0 && target.takes() > 0);
            assertNotNull(picking.targets().getLast().why());
            assertEquals(3, shown(moving).rolls().size(), "A plate on each");
            var plate = shown(moving).rolls().stream().filter(r -> r.coords().equals(near)).findFirst().orElseThrow();
            assertTrue(plate.text().contains("Ram " + target.odds() + "%"));
            assertTrue(plate.checks().getFirst().needs().contains("Pilot resolve 11+ (8.3%)"));
            assertTrue(plate.checks().getFirst().needs().contains("To hit " + target.target() + "+"));

            moving.board.source.hover(near, 0);
            Snapshot preview = shown(moving);
            assertEquals(target, preview.traits().flight().actions().ramming().preview());
            assertEquals(near, preview.route().getLast().coords());
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().length()));
            megamekClick(moving, near);
            GpuFlightActions.Ramming armed = shown(moving).traits().flight().actions().ramming();
            assertFalse(armed.picking());
            assertNotNull(armed.armed());
            assertEquals(11, armed.armed().id());
            assertTrue(onSwing(() -> moving.display.getPlannedMovement().contains(MoveStepType.RAM)));

            plan.undo();
            GpuFlightActions.Ramming undone = shown(moving).traits().flight().actions().ramming();
            assertNull(undone.armed(), "One Undo disarms it");
            assertFalse(undone.picking());
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().length()));
        }
    }

    @Test
    void aNameplatePreviewsAndArmsOneAircraftInAStackWithoutPickingAHex() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectRammer(moving);
            Coords end = fighter.getPosition().translated(0, 16);
            addEnemyFighter(moving, 11, end, true);
            addEnemyFighter(moving, 12, end, true);
            flyTo(moving, fighter.getPosition().translated(0, 1));
            GpuMovePlan plan = plan(moving);
            Snapshot original = shown(moving);
            var rams = original.traits().flight().actions().ramming();
            assertEquals(2, rams.able());
            assertFalse(rams.picking());
            assertTrue(original.rolls().isEmpty());
            var attack = rams.nameplates(fighter.getId()).choices().stream().filter(a -> a.target() == 12)
                  .findFirst().orElseThrow();
            plan.showAttack(attack, false);
            Snapshot preview = shown(moving);
            assertEquals(end, preview.route().getLast().coords());
            assertEquals(12, preview.traits().flight().actions().ramming().preview().id());
            assertEquals(1, onSwing(() -> moving.display.getPlannedMovement().length()));
            plan.leaveAttack(attack);
            assertEquals(original.route(), shown(moving).route());
            plan.showAttack(attack, true);
            assertEquals(12, shown(moving).traits().flight().actions().ramming().armed().id());
            verify(moving.gui, never()).input(anyString(), anyString(), anyInt(), any(Object[].class), any());
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
            plan.undo();
            assertEquals(original.route(), shown(moving).route());
            onSwing(() -> {
                moving.board.game.getEntity(12).setAltitude(4);
                moving.board.source.refresh();
                return null;
            });
            assertEquals(1, shown(moving).traits().flight().actions().ramming().able());
            plan.showAttack(attack, true);
            assertNull(shown(moving).traits().flight().actions().ramming().armed());
            verify(moving.gui).addToast(ToastLevel.WARNING, Messages.getString("GpuBoard.hud.attack.changed"));
        }
    }

    @Test
    void aBlockedRamExplainsWhyWithoutEnteringThePicker() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectRammer(moving);
            addEnemyFighter(moving, 11, fighter.getPosition().translated(0, 2), true);
            GpuMovePlan plan = plan(moving);
            plan.ram();
            var rams = shown(moving).traits().flight().actions().ramming();
            assertFalse(rams.picking());
            assertTrue(rams.nameplates(fighter.getId()).choices().isEmpty());
            plan.previewFlight(fighter.getId(), MoveStepType.RAM);
            assertEquals(1, shown(moving).rolls().size());
            assertEquals(Messages.getString("GpuBoard.hud.flight.ramTooSoon"), rams.targets().getFirst().why());
        }
    }

    @Test
    void ramPreviewAndConfirmationRespectAltitudeAndVisibility() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectRammer(moving);
            Coords near = fighter.getPosition().translated(0, 16);
            addEnemyFighter(moving, 11, near, true);
            addEnemyFighter(moving, 12, near, true);
            addEnemyFighter(moving, 13, near, true);
            onSwing(() -> {
                moving.board.game.getEntity(12).setAltitude(4);
                moving.board.game.getEntity(13).setHidden(true);
                return null;
            });
            GpuMovePlan plan = plan(moving);
            plan.previewFlight(fighter.getId(), MoveStepType.RAM);
            Snapshot preview = shown(moving);
            assertFalse(preview.traits().flight().actions().ramming().picking());
            assertEquals(1, preview.rolls().size());
            plan.previewFlight(fighter.getId(), null);
            assertTrue(shown(moving).rolls().isEmpty());
            plan.ram();
            var picking = shown(moving).traits().flight().actions().ramming();
            assertEquals(2, picking.targets().size());
            assertEquals(1, picking.able());
            assertEquals(Messages.getString("GpuBoard.hud.flight.ramAltitude", 4, 5),
                  picking.targets().getLast().why());
            megamekClick(moving, near);
            assertEquals(11, shown(moving).traits().flight().actions().ramming().armed().id());
            onSwing(() -> {
                moving.board.game.getEntity(11).setAltitude(3);
                moving.display.ready();
                return null;
            });
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
            verify(moving.gui).addToast(ToastLevel.WARNING, Messages.getString("GpuBoard.hud.attack.changed"));
        }
    }

    @Test
    void aStackedRamChoosesTheExactCraftBeforeConfirming() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectRammer(moving);
            Coords near = fighter.getPosition().translated(0, 16);
            addEnemyFighter(moving, 11, near, true);
            addEnemyFighter(moving, 12, near, true);
            doReturn(null).doAnswer(invocation -> {
                Object[] rows = invocation.getArgument(3);
                return rows[1];
            }).when(moving.gui).input(anyString(), anyString(), anyInt(), any(Object[].class), any());
            plan(moving).ram();
            var picking = shown(moving).traits().flight().actions().ramming();
            assertEquals(2, picking.able());
            int chosen = picking.targets().get(1).id();
            megamekClick(moving, near);
            assertTrue(shown(moving).traits().flight().actions().ramming().picking());
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().length()));
            megamekClick(moving, near);
            assertEquals(chosen, shown(moving).traits().flight().actions().ramming().armed().id());
            assertTrue(onSwing(() -> moving.display.getButDone().isEnabled()));
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
            scriptTurns(moving, LOCAL, OPPONENT);
            onSwing(() -> {
                moving.display.ready();
                return null;
            });
            verify(moving.client).moveEntity(eq(fighter.getId()), argThat(path ->
                  path.getLastStep().getType() == MoveStepType.RAM
                        && path.getLastStep().getTarget(moving.board.game).getId() == chosen));
        }
    }

    /**
     * Launch (mock 7): a Union with two Cheetahs aboard launches the ticked ones as MegaMek's one LAUNCH step, by the
     * index the server finds the bay at; ticking again replaces it, and one Undo takes the launch back.
     */
    @Test
    void aCarrierLaunchesTheTickedCraftAsOneStepAndOneUndoTakesItBack() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectCarrier(moving, 21, 22);
            GpuMovePlan plan = plan(moving);
            GpuFlightActions.Launching launching = shown(moving).traits().flight().actions().launching();
            assertNull(launching.why(), "Nothing left to fly at velocity 0");
            assertEquals(1, launching.bays().size());
            GpuFlightActions.Bay bay = launching.bays().getFirst();
            assertTrue(bay.able());
            assertEquals(List.of(21, 22), bay.craft().stream().map(GpuFlightActions.Craft::id).toList());

            plan.launch(Map.of(bay.index(), List.of(21, 22)), Map.of());
            assertEquals(2, shown(moving).traits().flight().actions().launching().planned());
            assertEquals(1, onSwing(() -> moving.display.getPlannedMovement().length()));
            plan.launch(Map.of(bay.index(), List.of(22)), Map.of());
            GpuFlightActions.Launching changed = shown(moving).traits().flight().actions().launching();
            assertEquals(1, changed.planned(), "A new choice replaces the launch");
            assertTrue(changed.bays().getFirst().craft().getLast().planned());
            assertEquals(1, onSwing(() -> moving.display.getPlannedMovement().length()));

            plan.undo();
            assertEquals(0, shown(moving).traits().flight().actions().launching().planned(), "One Undo");
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().length()));
        }
    }

    @Test
    void launchRollsShareOneCardAtArrivalAndClearAtSafeCapacity() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity carrier = selectCarrier(moving, 21, 22, 23, 24, 25, 26);
            Coords end = carrier.getPosition().translated(0, 1);
            flyTo(moving, end);
            GpuMovePlan plan = plan(moving);
            int bay = shown(moving).traits().flight().actions().launching().bays().getFirst().index();
            plan.launch(Map.of(bay, List.of(21, 22, 23, 24, 25, 26)), Map.of());
            Snapshot launched = shown(moving);
            var plates = launched.rolls().stream().filter(r -> end.equals(r.coords())).toList();
            assertEquals(1, plates.size());
            var check = plates.getFirst().checks().getFirst();
            assertTrue(check.reason().contains("1 in 36"));
            assertTrue(check.needs().contains("10 damage"));
            var rolling = launched.traits().flight().actions().launching().rolling();
            assertEquals(6, rolling.size());
            assertEquals(6, check.modifiers().size());
            for (int i = 0; i < rolling.size(); i++) {
                var row = check.modifiers().get(i);
                var craft = rolling.get(i).craft();
                var roll = rolling.get(i).roll();
                assertTrue(row.startsWith(craft.name() + " #" + craft.id() + "\t"));
                assertTrue(row.contains(roll.label()) && row.contains(roll.odds() + "%"));
            }
            plan.launch(Map.of(bay, List.of(21, 22, 23, 24)), Map.of());
            assertTrue(shown(moving).rolls().stream().noneMatch(r -> r.title().equals(plates.getFirst().title())));
        }
    }

    @Test
    void aSmallCraftTakesPassengersOnlyWhenItsLaunchIsConfirmed() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity carrier = selectCarrier(moving);
            File file = new File("testresources/megamek/common/units/Mowang Courier (Clandestine).blk");
            Entity craft = new MekFileParser(file).getEntity();
            onSwing(() -> {
                carrier.setNPassenger(5);
                carrier.addTransporter(new SmallCraftBay(1, 1, 55));
                craft.setId(21);
                craft.setOwner(moving.board.player);
                moving.board.game.addEntity(craft, false);
                carrier.load(craft, false);
                craft.setTransportId(carrier.getId());
                moving.board.source.refresh();
                return null;
            });
            GpuMovePlan plan = plan(moving);
            int bay = carrier.getFighterBays().size() - 1;
            plan.launch(Map.of(bay, List.of(21)), Map.of());
            assertEquals(1, shown(moving).traits().flight().actions().launching().planned());
            String title = Messages.getString("MovementDisplay.FillSmallCraftPassengerDialog.Title");
            verify(moving.gui, never()).doYesNoDialog(eq(title), anyString());
            doReturn(JOptionPane.YES_OPTION).when(moving.gui).askYesNo(anyString(), anyString(), any());
            doReturn(true).when(moving.gui).doYesNoDialog(eq(title), anyString());
            scriptTurns(moving, LOCAL, OPPONENT);
            onSwing(() -> {
                moving.display.ready();
                return null;
            });
            verify(moving.gui).doYesNoDialog(eq(title), anyString());
            assertEquals(0, carrier.getNPassenger());
            verify(moving.client).sendUpdateEntity(craft);
            verify(moving.client).moveEntity(eq(carrier.getId()), argThat(path -> path.contains(MoveStepType.LAUNCH)));
        }
    }

    /** The server spreads 5 craft over 2 doors 3 and 2, so the 3 through the first door roll at +1 (TW p. 86). */
    @Test
    void craftBeyondTwoPerDoorRollWithTheExcess() {
        GpuFlightActions.Bay bay = new GpuFlightActions.Bay(0, 1, false, 2, 4, List.of());
        assertArrayEquals(new int[] { 1, 1, 1, 0, 0 }, bay.modifiers(5));
        var threeDoors = new GpuFlightActions.Bay(0, 1, false, 3, 6, List.of());
        assertArrayEquals(new int[] { 1, 1, 1, 1, 1, 1, 0, 0 }, threeDoors.modifiers(8));
        assertArrayEquals(new int[] { 0, 0, 0, 0 }, bay.modifiers(4));
    }

    /** Leaving a ram while it picks its target restores the flight it had plotted. */
    @Test
    void leavingARamWhilePickingKeepsTheFlight() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectRammer(moving);
            addEnemyFighter(moving, 11, fighter.getPosition().translated(0, 16), true);
            flyTo(moving, fighter.getPosition().translated(0, 1));
            GpuMovePlan plan = plan(moving);
            int flown = onSwing(() -> moving.display.getPlannedMovement().length());
            assertTrue(flown > 0);

            plan.ram();
            assertTrue(shown(moving).traits().flight().actions().ramming().picking());
            plan.leaveRam();
            assertFalse(shown(moving).traits().flight().actions().ramming().picking());
            assertEquals(flown, onSwing(() -> moving.display.getPlannedMovement().length()));
        }
    }

    /**
     * Drag turning is generic: a flight, which the planner leaves to MegaMek, turns its path's end toward the dragged
     * hex as MegaMek's Turn does, once it flew the 8 hexes a ground map wants. Its turns at the end are replaced, so a
     * drag that swings back spends nothing.
     */
    @Test
    void aFlightTurnsTowardTheDraggedHexAndASwingBackSpendsNothing() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            Coords end = new Coords(4, 4);
            flyTo(moving, end);
            GpuMovePlan plan = plan(moving);
            int facing = shown(moving).facing();
            int length = onSwing(() -> moving.display.getPlannedMovement().length());

            plan.faceToward(end.translated((facing + 1) % 6), 0);
            assertEquals((facing + 1) % 6, shown(moving).facing());
            plan.faceToward(end.translated((facing + 5) % 6), 0);
            assertEquals((facing + 5) % 6, shown(moving).facing());
            assertEquals(length + 1, onSwing(() -> moving.display.getPlannedMovement().length()),
                  "The right turn is replaced by one left turn");
            plan.faceToward(end.translated(facing), 0);
            assertEquals(facing, shown(moving).facing());
            assertEquals(length, onSwing(() -> moving.display.getPlannedMovement().length()),
                  "Swinging back leaves no turn");
        }
    }
    /**
     * A drag turn MegaMek refuses keeps the path: 3 hexes in, a ground map wants 8 before the first turn. A drag from a
     * hex ahead where the flight may turn flies it there and turns there, and one undo takes both back.
     */
    @Test
    void aFlightDragTurnsOnlyWhereItMayAndFliesOnToATurnAhead() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            Coords end = new Coords(4, 9);
            flyTo(moving, end);
            GpuMovePlan plan = plan(moving);
            int facing = shown(moving).facing();
            int length = onSwing(() -> moving.display.getPlannedMovement().length());

            plan.faceToward(end.translated((facing + 1) % 6), 0);
            assertEquals(facing, shown(moving).facing(), "An illegal turn is not plotted");
            assertEquals(length, onSwing(() -> moving.display.getPlannedMovement().length()));

            GpuFlight.Owed ahead = shown(moving).traits().flight().owed().stream()
                  .filter(hex -> hex.mark() != GpuFlight.Mark.NONE).findFirst().orElseThrow();
            plan.faceToward(ahead.coords(), ahead.coords().translated((ahead.facing() + 1) % 6), 0);
            assertEquals(ahead.coords(), shown(moving).route().getLast().coords(), "It flies on to the turn");
            assertEquals((ahead.facing() + 1) % 6, shown(moving).facing());
            plan.faceToward(ahead.coords(), ahead.coords().translated((ahead.facing() + 5) % 6), 0);
            assertEquals((ahead.facing() + 5) % 6, shown(moving).facing(), "The drag swings its turn");
            plan.undo();
            assertEquals(end, shown(moving).route().getLast().coords(), "One undo takes the run and its turn back");
            assertEquals(facing, shown(moving).facing());
        }
    }

    @Test
    void eachFlightClickUndoesItsWholeLegIncludingTheTurn() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            GpuMovePlan plan = plan(moving);
            Snapshot start = shown(moving);
            Coords first = new Coords(4, 4);
            megamekClick(moving, first);
            Snapshot straight = shown(moving);
            assertEquals(8, straight.traits().flight().flown());

            Coords second = first.translated(1, 3);
            megamekClick(moving, second);
            Snapshot turned = shown(moving);
            assertEquals(second, turned.route().getLast().coords());
            assertEquals(1, turned.facing());
            megamekClick(moving, second);

            plan.undo();
            Snapshot back = shown(moving);
            assertEquals(straight.route(), back.route());
            assertEquals(straight.facing(), back.facing());
            assertEquals(straight.traits().flight().togo(), back.traits().flight().togo());
            plan.undo();
            Snapshot home = shown(moving);
            assertEquals(start.route(), home.route());
            assertFalse(home.canUndo());
        }
    }

    @Test
    void groundAttackPinsOnlyFlownHexesAndUndoLeavesTheFlight() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            GpuMovePlan plan = plan(moving);
            megamekClick(moving, new Coords(4, 6));
            Snapshot plotted = shown(moving);
            assertTrue(plotted.traits().flight().actions().ground());
            plan.groundRun();
            assertFalse(shown(moving).traits().flight().actions().run().pinned());
            plan.groundMode(AirGroundAttack.Kind.STRAFE);
            var high = shown(moving).traits().flight().actions().run();
            assertTrue(high.warning());
            assertFalse(high.ready());
            megamekClick(moving, new Coords(4, 10));
            Snapshot preview = shown(moving);
            var pinned = preview.traits().flight().actions().run();
            assertTrue(pinned.pinned());
            assertEquals("Ranged Attack Phase", pinned.attackPhase());
            assertEquals(new Coords(4, 10), pinned.preview().hexes().getFirst());
            assertEquals(5, pinned.preview().hexes().size());
            assertEquals(List.of("0 enemy / 0 friendly"), preview.rolls().stream()
                  .filter(roll -> pinned.preview().hexes().contains(roll.coords())).map(GpuMovePlan.Roll::text).toList());
            plan.editGroundRun(GpuGroundRun.Edit.SHORTER);
            assertEquals(4, shown(moving).traits().flight().actions().run().preview().hexes().size());
            megamekClick(moving, new Coords(3, 6));
            assertEquals(new Coords(4, 10), shown(moving).traits().flight().actions().run().preview().hexes().getFirst());
            plan.undo();
            assertNull(shown(moving).traits().flight().actions().run());
            assertEquals(plotted.route(), shown(moving).route());
            plan.undo();
            assertFalse(shown(moving).canUndo());
        }
    }

    @Test
    void groundAttackFootprintOutlastsTheEditorButNotFiring() throws Exception {
        try (GpuBoardFixture board = GpuBoardFixture.create()) {
            onSwing(() -> {
                var fighter = new MekFileParser(new File("testresources/megamek/common/units/Cheetah F-11.blk")).getEntity();
                fighter.setOwner(board.player);
                fighter.setId(2);
                fighter.setDeployed(true);
                fighter.setPosition(new Coords(4, 6));
                fighter.setAltitude(3);
                board.game.addEntity(fighter, false);
                var marks = new BoardTacticalMarks();
                var view = board.view;
                board.entity.setPosition(new Coords(4, 9));
                var before = marks.capture(view, true);
                board.game.getOptions().getOption(OptionsConstants.RULES_SYSTEM).setValue(OptionsConstants.RULES_TW);
                fighter.getPassedThrough().addAll(List.of(new Coords(4, 10), new Coords(4, 9), new Coords(4, 8),
                      new Coords(4, 7), fighter.getPosition()));
                view.addFlyOverPath(fighter);
                var flown = marks.capture(view, true);
                var ribbon = flown.fills().stream().filter(fill -> !before.fills().contains(fill)).toList();
                assertFalse(ribbon.isEmpty());
                fighter.setGroundAttack(new AirGroundAttack.Footprint(AirGroundAttack.Kind.STRAFE,
                      List.of(new Coords(4, 10), new Coords(4, 9))));
                var declared = marks.capture(view, true);
                assertEquals(1, declared.runs().size());
                assertEquals("Weapon Attack Phase", declared.runs().getFirst().attackPhase());
                assertEquals(fighter.getGroundAttack(), declared.runs().getFirst().area());
                assertEquals(1, declared.runs().getFirst().friends());
                var runs = declared.fills().stream().filter(fill -> !flown.fills().contains(fill)).toList();
                assertEquals(2, runs.size());
                var moving = before.duringPlayback(declared, true);
                assertTrue(moving.fills().containsAll(ribbon));
                assertTrue(moving.fills().containsAll(runs));
                assertEquals(declared.runs(), moving.runs());
                assertTrue(declared.duringPlayback(before, true).runs().isEmpty());
                board.game.setPhase(GamePhase.FIRING);
                assertTrue(marks.capture(view, true).fills().containsAll(runs));
                Player enemy = new Player(42, "Red");
                enemy.setTeam(2);
                board.game.addPlayer(enemy.getId(), enemy);
                fighter.setOwner(enemy);
                board.game.getOptions().getOption(OptionsConstants.ADVANCED_DOUBLE_BLIND).setValue(true);
                board.game.getOptions().getOption(OptionsConstants.ADVANCED_TAC_OPS_SENSORS).setValue(true);
                assertTrue(marks.capture(view, true).runs().isEmpty());
                fighter.addBeenDetectedBy(board.player);
                assertTrue(marks.capture(view, true).runs().isEmpty());
                fighter.addBeenSeenBy(board.player);
                assertEquals(1, marks.capture(view, true).runs().size());
                board.game.setPhase(GamePhase.PHYSICAL);
                assertTrue(marks.capture(view, true).fills().stream().noneMatch(runs::contains));
                assertTrue(marks.capture(view, true).runs().isEmpty());
                return null;
            });
        }
    }

    @Test
    void aFlightClickSurvivesARejectedClickAndUndoingFlyOn() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            GpuMovePlan plan = plan(moving);
            megamekClick(moving, new Coords(4, 9));
            Snapshot clicked = shown(moving);
            assertEquals(3, clicked.traits().flight().flown());
            megamekClick(moving, new Coords(4, 12));
            assertEquals(clicked.route(), shown(moving).route());
            plan.flyOn();
            assertEquals(8, shown(moving).traits().flight().flown());
            plan.undo();
            assertEquals(clicked.route(), shown(moving).route());
            plan.undo();
            assertFalse(shown(moving).canUndo());
        }
    }

    /**
     * A flight's click behind it, which MegaMek's pathfinder reaches only by turning three times on the spot, keeps the
     * route as it was: the board tool, like the planner, plots no path its unit cannot fly.
     */
    @Test
    void aFlightsClickBehindItKeepsTheRoute() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            selectAirborneFighter(moving);
            Coords end = new Coords(4, 4);
            flyTo(moving, end);
            plan(moving);
            int facing = shown(moving).facing();
            int length = onSwing(() -> moving.display.getPlannedMovement().length());

            moving.board.source.hover(new Coords(4, 7), 0);
            moving.board.source.click(new Coords(4, 7), false, 0);
            settle();
            assertEquals(length, onSwing(() -> moving.display.getPlannedMovement().length()));
            assertEquals(end, shown(moving).route().getLast().coords());
            assertEquals(facing, shown(moving).facing());

            moving.board.source.hover(new Coords(4, 2), 0);
            moving.board.source.click(new Coords(4, 2), false, 0);
            settle();
            assertEquals(new Coords(4, 2), shown(moving).route().getLast().coords(), "A hex ahead is flown to");
        }
    }

    /** Plots the airborne fighter's path straight to {@code hex}, as MegaMek's drag and click do. */
    private static void flyTo(GpuMovementFixture moving, Coords hex) throws Exception {
        onSwing(() -> {
            for (int type : new int[] { BoardViewEvent.BOARD_HEX_DRAGGED, BoardViewEvent.BOARD_HEX_CLICKED }) {
                moving.display.hexMoused(new BoardViewEvent(moving.board.view, hex, type, 0, MouseEvent.BUTTON1));
            }
            return null;
        });
    }

    /**
     * E2d: while the display picks the landing hex of a vehicle's escape pod, the unit is no planner and the plan's
     * commands are dropped; the board click the HUD then sends (MegaMek's board tool) launches the pod to that hex.
     */
    @Test
    void anEscapePodLandingHexIsPickedByTheBoardClickAndNotPlotted() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            // The launch ends the unit's turn, so the game gets turns (scripted, as for the hold tests).
            scriptTurns(moving, LOCAL, OPPONENT);
            Entity tank = selectEscapePodTank(moving);
            GpuMovePlan plan = plan(moving);
            assertTrue(shown(moving).planner(), "A ground vehicle is planned");
            moving.command(MoveCommand.MOVE_LAUNCH_ESCAPE_POD);
            Snapshot picking = shown(moving);
            assertTrue(picking.active());
            assertFalse(picking.planner() || picking.canPin() || picking.canUndo());
            assertEquals(Mode.OTHER, picking.mode());
            assertFalse(onSwing(moving::envelopeMarks).isEmpty(), "MegaMek's board highlights the pick's hexes");
            assertEquals(Map.of(), picking.envelope(), "and shows no movement envelope");

            // A command of an older frame is dropped: nothing is plotted and the pick still waits.
            plan.planTo(BEHIND_TANK, 0, false);
            plan.faceToward(BEHIND_TANK, 0);
            assertEquals(List.of(), shown(moving).route());
            assertTrue(onSwing(moving.display::isSelectingHex));

            megamekClick(moving, BEHIND_TANK);
            verify(moving.client).moveEntity(eq(tank.getId()), argThat(path -> launchesPodTo(path, BEHIND_TANK)));
        }
    }

    /**
     * The user's crash report of 2026-10-03: with walk-on deployment a unit enters the board in its first movement
     * turn. Until MegaMek's click on its entry hex places it, the unit is no planner and the plan's commands are
     * dropped, so no path is searched from a unit without a position (MovePath.findPathTo threw). Once placed, it is
     * planned from the entry hex, and the placement stays at the start of the path as a jump's start does.
     */
    @Test
    void aWalkOnUnitEntersByTheBoardClickAndIsPlannedFromItsEntryHex() throws Exception {
        RulesManager rules = Game.rulesManager;
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Game.rulesManager = new TWRulesManager();
            Game.rulesManager.getRulesGame().setWalkOnDeployment(true);
            // The south edge of the 16 x 17 board, where the unit walks on.
            Coords entry = new Coords(11, 16);
            Coords inland = new Coords(11, 14);
            Entity walker = new MekFileParser(new File("testresources/megamek/common/units/Sagittaire SGT-14D.mtf"))
                  .getEntity();
            onSwing(() -> {
                walker.setId(8);
                walker.setOwner(moving.board.player);
                walker.setStartingPos(Board.START_S);
                walker.setDeployRound(0);
                moving.board.game.addEntity(walker, false);
                moving.display.selectEntity(walker.getId());
                return null;
            });
            GpuMovePlan plan = plan(moving);
            assertFalse(shown(moving).planner(), "Not on the board yet: MegaMek's board click places it");
            plan.planTo(inland, 0, false);
            assertEquals(List.of(), shown(moving).route(), "Nothing is searched from no position");

            megamekClick(moving, entry);
            assertEquals(List.of(true, entry), onSwing(() -> List.of(walker.isDeployed(), walker.getPosition())));
            assertTrue(shown(moving).planner());
            plan.planTo(inland, 0, false);
            Snapshot planned = shown(moving);
            assertEquals(inland, planned.route().getLast().coords());
            assertEquals(MoveStepType.DEPLOY, onSwing(() -> moving.display.getPlannedMovement().getStep(0).getType()),
                  "The route continues the placement");
            plan.clearRoute();
            assertEquals(List.of(MoveStepType.DEPLOY), onSwing(() -> moving.display.getPlannedMovement()
                  .getStepVector().stream().map(MoveStep::getType).toList()), "Clearing the route keeps the entry");
        } finally {
            Game.rulesManager = rules;
        }
    }

    /**
     * E2d: while the display picks the hexes of a bridge build, its own selection takes the board click; once MegaMek's
     * cancel ends the pick, the unit is planned again and a click plots as before.
    @Test
    void aBridgeBuildPickTakesTheBoardClickAndPlanningResumesAfterIt() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity engineers = selectBridgeEngineers(moving);
            GpuMovePlan plan = plan(moving);
            moving.command(MoveCommand.MOVE_BUILD_BRIDGE);
            assertFalse(shown(moving).planner());
            plan.planTo(BRIDGE_HEX, 0, false);
            assertEquals(List.of(), shown(moving).route(), "The plan plots nothing over the pick");

            megamekClick(moving, BRIDGE_HEX);
            verify(moving.gui).addToast(ToastLevel.INFO, Messages.getString(
                  "MovementDisplay.BuildBridge.toast.sectionSet", BRIDGE_HEX.getBoardNum()), engineers);
            assertFalse(shown(moving).planner(), "The bridge's far end is picked next");

            moving.command(MoveCommand.MOVE_CANCEL);
            assertTrue(shown(moving).planner());
            plan.planTo(NORTH_OF_ENGINEERS, 0, false);
            assertEquals(List.of("10,9 f0 WALK"), route(shown(moving).route()));
        }
    }

    /**
     * BCS: MegaMek's own highlight of an escape pod pick reaches the native frame. Its envelope sprites live in the
     * board state, which the source captures as tactical geometry, so no Legacy 2D board view is needed (the fixture
     * builds none). The frame draws the outline of the picked hexes and nothing else in that colour.
     */
    @Test
    void theEscapePodPickHighlightReachesTheNativeFrame() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            scriptTurns(moving, LOCAL, OPPONENT);
            selectEscapePodTank(moving);
            moving.command(MoveCommand.MOVE_LAUNCH_ESCAPE_POD);
            Set<Coords> pick = onSwing(() -> moving.envelopeMarks().stream()
                  .map(Envelope::coords).collect(Collectors.toSet()));
            assertFalse(pick.isEmpty(), "MegaMek's board state highlights the pick's hexes");
            onSwing(() -> {
                moving.board.source.refresh();
                return null;
            });
            int walk = GUIPreferences.getInstance().getMoveDefaultColor().getRGB() & 0xFFFFFF;
            Set<Coords> drawn = moving.board.source.takeFrame().scene().tactical().fills().stream()
                  .filter(fill -> ((fill.argb() & 0xFFFFFF) == walk) && (fill.planeAnchor() != null))
                  .map(fill -> hexAt(fill.planeAnchor())).collect(Collectors.toSet());
            Set<Coords> outline = pick.stream()
                  .filter(hex -> hex.allAdjacent().stream().anyMatch(neighbour -> !pick.contains(neighbour)))
                  .collect(Collectors.toSet());
            assertEquals(outline, drawn, "The native frame draws the pick's outline, and only it");
        }
    }

    /**
     * G3, rule 9: the hover route is searched in its own job after the capture, never while a dialog waits, and is
     * the route a click on the hex plots.
     */
    @Test
    void theHoverRouteIsSearchedAfterTheCaptureAndIsWhatAClickPlots() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = plan(moving);
            GpuBoardSource source = moving.board.source;
            // While a dialog waits, captures still publish, but nothing is searched.
            DialogRequest request = new DialogRequest(0, DialogKind.MESSAGE, "Confirm", "Continue?", false,
                  List.of("Yes", "No"), 0, 1, List.of(), List.of(), "", false, "", null, null, List.of());
            FutureTask<DialogAnswer> asked = new FutureTask<>(() -> source.ask(request));
            SwingUtilities.invokeLater(asked);
            DialogRequest shown = GpuDialogFixture.awaitDialog(source);
            assertEquals(List.of(), hoverAfterCapture(source, NORTH_2));
            settle();
            assertEquals(List.of(), hoverAfterCapture(source, NORTH_2), "No search inside the dialog's loop");
            source.answer(shown.id(), new DialogAnswer(0, List.of(), null, false, List.of()));
            asked.get(20, SECONDS);

            // The capture asks for the search; the route appears once the job ran.
            assertEquals(List.of(), hoverAfterCapture(source, NORTH_2));
            settle();
            List<Step> hovered = shown(moving).hover();
            assertEquals(List.of("11,10 f0 WALK", "11,9 f0 WALK"), route(hovered));
            plan.planTo(NORTH_2, 0, false);
            Snapshot plotted = shown(moving);
            assertEquals(route(hovered), route(plotted.route()));
            assertEquals(List.of(), plotted.hover(), "No hover route while a route is plotted");

            // A hex out of reach has no hover route and asks for no search.
            plan.clearRoute();
            assertEquals(List.of(), hoverAfterCapture(source, NORTH_5));
            settle();
            assertEquals(List.of(), shown(moving).hover());
        }
    }

    /**
     * G15: Hold all holds the selected unit at once and the other own unit on the next own turn, with MegaMek's skip
     * (a move without steps); nothing on the opponent's turn, and nothing more in a turn the server has not ended yet.
     * The count shows on every turn of the phase, and the hold ends with the last own unit.
     */
    @Test
    void holdAllSkipsOnTheOwnTurnsOfThePhaseOnly() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity atlas = moving.board.entity;
            scriptTurns(moving, LOCAL, OPPONENT, LOCAL, OPPONENT);
            GpuMovePlan plan = plan(moving);
            plan.holdAll();
            Snapshot started = afterHold(moving);
            verify(moving.gui).addToast(ToastLevel.INFO, Messages.getString("GpuBoard.hud.move.holdStarted", 2));
            verify(moving.client).moveEntity(eq(moving.unit.getId()), argThat(GpuMovePlanTest::held));
            // The skip ended the local turn; both units count until the server answers.
            assertEquals(Snapshot.idle(2), started);
            // Until then the client still has the turn, and the player can select the Atlas, whose Skip MegaMek keeps
            // disabled until a new turn begins: the hold neither sends nor ends in this turn.
            moving.board.source.selectUnit(atlas.getId());
            Snapshot selected = afterHold(moving);
            assertEquals(List.of(atlas.getId(), 2), List.of(selected.entityId(), selected.holdingRemaining()));
            verify(moving.client, times(1)).moveEntity(anyInt(), any(MovePath.class));

            // The opponent's turn: nothing is sent; the dock still shows the hold.
            nextTurn(moving, moving.unit);
            assertEquals(Snapshot.idle(1), afterHold(moving));
            verify(moving.client, times(1)).moveEntity(anyInt(), any(MovePath.class));

            // The next own turn starts without a unit ("auto-select next unit" off): Next unit picks the Atlas.
            GUIPreferences preferences = GUIPreferences.getInstance();
            boolean autoSelect = preferences.getAutoSelectNextUnit();
            try {
                onSwing(() -> {
                    preferences.setAutoSelectNextUnit(false);
                    return null;
                });
                nextTurn(moving);
                afterHold(moving);
            } finally {
                onSwing(() -> {
                    preferences.setAutoSelectNextUnit(autoSelect);
                    return null;
                });
            }
            verify(moving.client).moveEntity(eq(atlas.getId()), argThat(GpuMovePlanTest::held));

            // The server's answer leaves no own unit to move: the hold is over.
            nextTurn(moving, atlas);
            assertEquals(Snapshot.EMPTY, afterHold(moving));
            verify(moving.client, times(2)).moveEntity(anyInt(), any(MovePath.class));
        }
    }

    /** G15: the hold ends with its movement phase; the next round's movement turns are the player's again. */
    @Test
    void holdEndsWithTheMovementPhase() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            holdTheFirstTurn(moving);
            assertEquals(1, afterHold(moving).holdingRemaining());
            // The server ends the phase (scripted: the Atlas has not moved).
            onSwing(() -> {
                moving.board.game.setPhase(GamePhase.FIRING);
                return null;
            });
            assertEquals(Snapshot.EMPTY, afterHold(moving));

            // The next round's movement phase begins with the local player's turn; MegaMek selects the Atlas.
            onSwing(() -> {
                Game game = moving.board.game;
                game.setRoundCount(game.getRoundCount() + 1);
                moving.unit.setDone(false);
                game.setPhase(GamePhase.MOVEMENT);
                game.setTurnVector(List.of(new GameTurn(LOCAL), new GameTurn(OPPONENT)));
                game.setTurnIndex(0, OPPONENT);
                return null;
            });
            Snapshot planning = afterHold(moving);
            assertTrue(planning.active());
            assertEquals(moving.board.entity.getId(), planning.entityId());
            assertEquals(0, planning.holdingRemaining());
            verify(moving.client, times(1)).moveEntity(anyInt(), any(MovePath.class));
        }
    }

    /**
     * G15: a unit that cannot hold ends the hold with a toast: one whose Skip MegaMek disables (here: a route plotted
     * as its turn began), and one whose skip MegaMek refuses (an airborne fighter must use its velocity).
     */
    @Test
    void aUnitThatCannotHoldEndsTheHold() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity atlas = moving.board.entity;
            holdTheFirstTurn(moving);
            // The own turn begins with the Atlas selected, and a step north is plotted at once (a Swing click).
            boolean skipEnabled = onSwing(() -> {
                Game game = moving.board.game;
                game.setTurnIndex(game.getTurnIndex() + 1, OPPONENT);
                moving.display.plotTo(new Coords(5, 4), 0);
                return moving.display.getCompletionButtons().getLast().isEnabled();
            });
            assertFalse(skipEnabled, "MegaMek disables Skip while the unit has a route");
            Snapshot stopped = afterHold(moving);
            verify(moving.gui).addToast(ToastLevel.WARNING,
                  Messages.getString("GpuBoard.hud.move.holdStopped", atlas.getShortName()));
            verify(moving.client, never()).moveEntity(eq(atlas.getId()), any(MovePath.class));
            assertEquals(List.of(true, 0), List.of(stopped.active(), stopped.holdingRemaining()));
            assertEquals(List.of("5,4 f0 WALK"), route(stopped.route()), "The player's route stays");
        }
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity fighter = selectAirborneFighter(moving);
            scriptTurns(moving, LOCAL, OPPONENT);
            GpuMovePlan plan = plan(moving);
            plan.holdAll();
            assertEquals(0, afterHold(moving).holdingRemaining());
            verify(moving.gui).addToast(ToastLevel.WARNING,
                  Messages.getString("GpuBoard.hud.move.holdStopped", fighter.getShortName()));
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
        }
    }

    /** G15: Stop on the opponent's turn ends the hold, and the next own turn is the player's. */
    @Test
    void stopEndsTheHold() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            GpuMovePlan plan = holdTheFirstTurn(moving);
            assertEquals(1, afterHold(moving).holdingRemaining());
            plan.stopHolding();
            assertEquals(Snapshot.EMPTY, afterHold(moving));
            nextTurn(moving);
            Snapshot planning = afterHold(moving);
            assertTrue(planning.active());
            assertEquals(moving.board.entity.getId(), planning.entityId());
            assertEquals(0, planning.holdingRemaining());
            verify(moving.client, never()).moveEntity(eq(moving.board.entity.getId()), any(MovePath.class));
        }
    }

    /**
     * G15, B.1 rule 4: while the phase display ignores input (as under the bot's hex picker) or a native dialog
     * waits, the hold sends nothing and stays on; after the answer it holds the unit.
     */
    @Test
    void aPendingDialogPausesTheHold() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            int atlas = moving.board.entity.getId();
            holdTheFirstTurn(moving);
            // The own turn begins with the Atlas selected, and the display is set to ignore input at once.
            onSwing(() -> {
                Game game = moving.board.game;
                game.setTurnIndex(game.getTurnIndex() + 1, OPPONENT);
                moving.display.setIgnoringEvents(true);
                return null;
            });
            assertEquals(1, afterHold(moving).holdingRemaining());
            // A native dialog appears, and the display takes input again while it waits.
            GpuBoardSource source = moving.board.source;
            DialogRequest request = new DialogRequest(0, DialogKind.MESSAGE, "Confirm", "Continue?", false,
                  List.of("Yes", "No"), 0, 1, List.of(), List.of(), "", false, "", null, null, List.of());
            FutureTask<DialogAnswer> asked = new FutureTask<>(() -> source.ask(request));
            SwingUtilities.invokeLater(asked);
            DialogRequest shown = GpuDialogFixture.awaitDialog(source);
            onSwing(() -> {
                moving.display.setIgnoringEvents(false);
                return null;
            });
            assertEquals(1, afterHold(moving).holdingRemaining());
            afterHold(moving);
            verify(moving.client, never()).moveEntity(eq(atlas), any(MovePath.class));

            source.answer(shown.id(), new DialogAnswer(0, List.of(), null, false, List.of()));
            asked.get(20, SECONDS);
            afterHold(moving);
            verify(moving.client).moveEntity(eq(atlas), argThat(GpuMovePlanTest::held));
        }
    }

    @Test
    void infantryCanPreviewAndMoveBetweenFloorsWithoutLeavingTheHex() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity infantry = buildingUnit(moving, "Foot Platoon (AFFS) (Laser 3067+).blk", 20);
            GpuMovePlan plan = plan(moving);
            List<Step> preview = floorHover(moving, GpuMovementFixture.START, 21);
            assertEquals(24, preview.getLast().level(), "Floor 21 above terrain level 3");
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(21));
            Snapshot up = shown(moving);
            assertEquals(preview, up.route());
            assertEquals(1, up.cost());
            assertEquals(20, infantry.getElevation(), "Planning must not move the authoritative unit");
            assertTrue(up.legal());

            plan.undo();
            assertTrue(shown(moving).route().isEmpty());
            assertEquals(22, floorHover(moving, GpuMovementFixture.START, 19).getLast().level(),
                  "Changing the hovered floor in the same hex must invalidate the preview");
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(19));
            assertEquals(22, shown(moving).route().getLast().level());
            assertEquals(1, shown(moving).cost());
        }
    }

    @Test
    void buildingWaypointsAndTurnsKeepTheirFloorAndAllowGroundAndRoofTargets() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            buildingUnit(moving, "Foot Platoon (AFFS) (Laser 3067+).blk", 2);
            GpuMovePlan plan = plan(moving);
            plan.planTo(GpuMovementFixture.START, 0, true, floorZ(1));
            assertEquals(1, shown(moving).pins().size());
            plan.planTo(GpuMovementFixture.START, 0, true, floorZ(0));
            Snapshot ground = shown(moving);
            assertEquals(2, ground.pins().size(), "Different floors in one hex are distinct waypoints");
            assertEquals(List.of(4f, 3f), ground.pins().stream().map(Step::level).toList(),
                  "Waypoint rendering retains each floor even when both pins share one hex");
            assertEquals(3, ground.route().getLast().level());
            assertEquals(2, ground.cost());
            plan.undo();
            assertEquals(4, shown(moving).route().getLast().level());
            assertEquals(1, shown(moving).pins().size());

            plan.planTo(NORTH_1, 0, false, floorZ(2));
            Snapshot adjacent = shown(moving);
            assertEquals(5, adjacent.route().getLast().level());
            plan.turn(1);
            assertEquals(5, shown(moving).route().getLast().level(), "A cheaper facing route must not change floor");

            onSwing(() -> {
                moving.display.currentEntity().setElevation(23);
                moving.display.selectEntity(moving.display.currentEntity().getId());
                return null;
            });
            plan = plan(moving);
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(24));
            assertEquals(27, shown(moving).route().getLast().level(), "The roof is a valid vertical destination");
        }
    }

    @Test
    void adjacentBuildingFloorsUseTheSameLegalRouteForHoverAndClick() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            buildingUnit(moving, "Foot Platoon (AFFS) (Laser 3067+).blk", 2);
            GpuMovePlan plan = plan(moving);
            List<Step> preview = floorHover(moving, NORTH_1, 1);
            assertEquals(4, preview.getLast().level());
            plan.planTo(NORTH_1, 0, false, floorZ(1));
            Snapshot plotted = shown(moving);
            assertEquals(preview, plotted.route());
            assertEquals(NORTH_1, plotted.destination());
            assertEquals(2, plotted.cost(), "One hex and one infantry floor change");
            assertTrue(plotted.legal());

            plan.planTo(NORTH_1, 0, false, floorZ(20));
            assertEquals(plotted.route(), shown(moving).route(), "An unaffordable floor must preserve the draft");
            verify(moving.gui).addToast(ToastLevel.WARNING,
                  Messages.getString("GpuBoard.hud.move.floorUnreachable", 20));
        }
    }

    @Test
    void protoMekFloorChangesUseTheEngineMovementCost() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            buildingUnit(moving, "Centaur.blk", 20);
            GpuMovePlan plan = plan(moving);
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(21));
            Snapshot up = shown(moving);
            assertTrue(up.legal());
            assertEquals(24, up.route().getLast().level());
            assertEquals(2, up.cost());
        }
    }

    @Test
    void mekCanStillJumpToARoofButCannotSelectAnInteriorLanding() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            buildingUnit(moving, null, 24);
            GpuMovePlan plan = plan(moving);
            plan.setMode(Mode.JUMP);
            shown(moving);
            List<Step> preview = floorHover(moving, NORTH_1, 24);
            assertEquals(27, preview.getLast().level());
            plan.planTo(NORTH_1, 0, false, floorZ(24));
            Snapshot roof = shown(moving);
            assertEquals(preview, roof.route());
            assertEquals(Band.JUMP, roof.route().getLast().band());
            assertTrue(roof.legal());

            plan.planTo(NORTH_1, 0, false, floorZ(23));
            assertEquals(roof.route(), shown(moving).route());
        }
    }

    @Test
    void floorSelectionPreservesBuildingEntryAndExit() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity infantry = buildingUnit(moving, "Foot Platoon (AFFS) (Laser 3067+).blk", 0);
            Coords outside = GpuMovementFixture.START.translated(3);
            onSwing(() -> {
                moving.board.game.getBoard().setHex(outside, new Hex(3));
                infantry.setPosition(outside);
                moving.display.selectEntity(infantry.getId());
                return null;
            });
            GpuMovePlan plan = plan(moving);
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(1));
            Snapshot entry = shown(moving);
            assertEquals(GpuMovementFixture.START, entry.destination());
            assertEquals(4, entry.route().getLast().level());
            assertEquals(2, entry.cost());
            assertTrue(entry.legal());

            onSwing(() -> {
                infantry.setPosition(GpuMovementFixture.START);
                infantry.setElevation(1);
                infantry.setFacing(3);
                moving.display.selectEntity(infantry.getId());
                return null;
            });
            plan = plan(moving);
            plan.planTo(outside, 0, false, floorZ(0));
            Snapshot exit = shown(moving);
            assertEquals(outside, exit.destination());
            assertEquals(3, exit.route().getLast().level());
            assertTrue(exit.legal());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void mekFloorAccessRespectsRulesetAndCannotSilentlyChangeFloor(boolean core) throws Exception {
        RulesManager rules = Game.rulesManager;
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Game.rulesManager = core ? new CoreRulesManager() : new TWRulesManager();
            buildingUnit(moving, null, 20);
            GpuMovePlan plan = plan(moving);
            assertTrue(floorHover(moving, GpuMovementFixture.START, 19).isEmpty());
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(19));
            assertTrue(shown(moving).route().isEmpty());
            verify(moving.gui).addToast(ToastLevel.WARNING,
                  Messages.getString("GpuBoard.hud.move.floorUnreachable", 19));

            plan.planTo(NORTH_1, 0, false, floorZ(20));
            Snapshot sameFloor = shown(moving);
            if (core) {
                assertTrue(sameFloor.route().isEmpty(), "CORE forbids entering another hex's interior floor too");
            } else {
                assertEquals(NORTH_1, sameFloor.destination());
                assertEquals(23, sameFloor.route().getLast().level());
            }
            plan.planTo(NORTH_1, 0, false, floorZ(2));
            assertEquals(sameFloor.route(), shown(moving).route());
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(0));
            assertEquals(sameFloor.route(), shown(moving).route());
        } finally {
            Game.rulesManager = rules;
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void coreMekCanEnterAtGroundOrJumpOntoRoof(boolean jump) throws Exception {
        RulesManager rules = Game.rulesManager;
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Game.rulesManager = new CoreRulesManager();
            buildingUnit(moving, null, 0);
            Coords outside = GpuMovementFixture.START.translated(3);
            onSwing(() -> {
                moving.board.game.getBoard().setHex(outside, new Hex(3));
                moving.board.game.getBoard().setHex(GpuMovementFixture.START,
                      new Hex(3, "building:2;bldg_elev:2;bldg_cf:120;bldg_basement_type:1", ""));
                moving.unit.setPosition(outside);
                moving.display.selectEntity(moving.unit.getId());
                return null;
            });
            GpuMovePlan plan = plan(moving);
            plan.setMode(jump ? Mode.JUMP : Mode.WALK);
            assertTrue(floorHover(moving, GpuMovementFixture.START, 1).isEmpty());
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(1));
            assertTrue(shown(moving).route().isEmpty(), "An interior floor cannot become a plotted destination");
            int elevation = jump ? 2 : 0;
            plan.planTo(GpuMovementFixture.START, 0, false, floorZ(elevation));
            Snapshot entry = shown(moving);
            assertTrue(entry.legal());
            assertEquals(GpuMovementFixture.START, entry.destination());
            assertEquals(3 + elevation, entry.route().getLast().level());
        } finally {
            Game.rulesManager = rules;
        }
    }

    /** Three connected building hexes on elevated ground; real units and movement compiler, no legality mocks. */
    private static Entity buildingUnit(GpuMovementFixture moving, String filename, int elevation) throws Exception {
        Entity unit = filename == null ? moving.unit : new MekFileParser(
              new File("testresources/megamek/common/units/" + filename)).getEntity();
        onSwing(() -> {
            Board board = moving.board.game.getBoard();
            for (Coords coords : List.of(GpuMovementFixture.START, NORTH_1, NORTH_2)) {
                board.setHex(coords, new Hex(3, "building:2;bldg_elev:24;bldg_cf:120;bldg_basement_type:1", ""));
            }
            for (Coords coords : List.of(GpuMovementFixture.START, NORTH_1, NORTH_2)) {
                if (board.getBuildingAt(coords) == null) {
                    board.addBuildingToBoard(new BuildingTerrain(coords, board, Terrains.BUILDING, BasementType.NONE));
                }
            }
            // Keep enough MP for a multi-hex floor route; still enforce the compiler's real per-step costs and cap.
            if (unit instanceof ConvInfantry) { unit.setOriginalWalkMP(6); }
            unit.setElevation(elevation);
            if (unit != moving.unit) { moving.unit.setPosition(new Coords(14, 14)); }
            return null;
        });
        return select(moving, unit, unit == moving.unit ? unit.getId() : 7, GpuMovementFixture.START);
    }

    private static List<Coords> pinHexes(Snapshot plan) {
        return plan.pins().stream().map(Step::coords).toList();
    }

    private static float floorZ(int elevation) {
        return (3 + elevation) * BoardGeometry.level();
    }

    private static List<Step> floorHover(GpuMovementFixture moving, Coords coords, int elevation) throws Exception {
        onSwing(() -> {
            moving.board.source.setHover(coords, floorZ(elevation));
            moving.board.source.refresh();
            return null;
        });
        return shown(moving).hover();
    }

    /** An airborne Cheetah F-11 of the local player at (4, 12), velocity 3 at altitude 5, selected in the display. */
    private static Entity selectAirborneFighter(GpuMovementFixture moving) throws Exception {
        return selectFighter(moving, 3, new Coords(4, 12));
    }

    private static Entity selectRammer(GpuMovementFixture moving) throws Exception {
        return selectFighter(moving, 1, new Coords(4, 16));
    }

    private static Entity selectFighter(GpuMovementFixture moving, int velocity, Coords start) throws Exception {
        Entity fighter = new MekFileParser(new File("testresources/megamek/common/units/Cheetah F-11.blk")).getEntity();
        ((IAero) fighter).setCurrentVelocity(velocity);
        ((IAero) fighter).setNextVelocity(velocity);
        fighter.setAltitude(5);
        return select(moving, fighter, 5, start);
    }

    /**
     * The Cheetah of {@link #selectAirborneFighter} at altitude 1 over the first hex of the board whose 5 hexes north,
     * the strip a STOL landing needs, are clear and level with it.
     */
    private static Entity selectLowFighter(GpuMovementFixture moving) throws Exception {
        Board board = moving.board.game.getBoard(0);
        Coords start = null;
        for (int y = board.getHeight() - 1; (y >= 5) && (start == null); y--) {
            for (int x = 0; (x < board.getWidth()) && (start == null); x++) {
                Coords at = new Coords(x, y);
                int level = board.getHex(at).getLevel();
                boolean clear = true;
                for (int ahead = 1; ahead <= 5; ahead++) {
                    Hex hex = board.getHex(at.translated(0, ahead));
                    clear &= (hex != null) && hex.isClearForLanding() && (hex.getLevel() == level);
                }
                start = clear ? at : null;
            }
        }
        assertNotNull(start, "The board has a flat strip");
        Entity fighter = new MekFileParser(new File("testresources/megamek/common/units/Cheetah F-11.blk")).getEntity();
        ((IAero) fighter).setCurrentVelocity(3);
        ((IAero) fighter).setNextVelocity(3);
        fighter.setAltitude(1);
        return select(moving, fighter, 5, start);
    }

    /**
     * A Union at altitude 5 and velocity 0, nothing left to fly, with a Cheetah of the local player aboard its fighter
     * bay for each of {@code craft}, selected in the display.
     */
    private static Entity selectCarrier(GpuMovementFixture moving, int... craft) throws Exception {
        Entity union = new MekFileParser(new File("testresources/megamek/common/units/Union (3055).blk")).getEntity();
        ((IAero) union).setCurrentVelocity(0);
        ((IAero) union).setNextVelocity(0);
        union.setAltitude(5);
        if (craft.length > 2) {
            union.removeTransporter(union.getFighterBays().getFirst());
            union.addTransporter(new ASFBay(craft.length, 2, 3));
        }
        List<Entity> fighters = new ArrayList<>();
        File cheetah = new File("testresources/megamek/common/units/Cheetah F-11.blk");
        for (int i = 0; i < craft.length; i++) {
            fighters.add(new MekFileParser(cheetah).getEntity());
        }
        onSwing(() -> {
            for (int i = 0; i < craft.length; i++) {
                Entity fighter = fighters.get(i);
                fighter.setId(craft[i]);
                fighter.setOwner(moving.board.player);
                moving.board.game.addEntity(fighter, false);
                union.load(fighter, false);
                fighter.setTransportId(5);
            }
            return null;
        });
        return select(moving, union, 5, new Coords(4, 12));
    }

    /**
     * An opponent's Cheetah at {@link #selectAirborneFighter}'s altitude at the hex, done moving or not (a ram's
     * target must be); the opponent joins on its own team the first time.
     */
    private static void addEnemyFighter(GpuMovementFixture moving, int id, Coords hex, boolean done) throws Exception {
        Entity enemy = new MekFileParser(new File("testresources/megamek/common/units/Cheetah F-11.blk")).getEntity();
        ((IAero) enemy).setCurrentVelocity(2);
        enemy.setAltitude(5);
        addEnemy(moving, enemy, id, hex, done);
    }

    private static void addEnemy(GpuMovementFixture moving, Entity enemy, int id, Coords hex, boolean done)
          throws Exception {
        onSwing(() -> {
            Game game = moving.board.game;
            if (game.getPlayer(OPPONENT) == null) {
                Player opponent = new Player(OPPONENT, "Opponent");
                opponent.setTeam(2);
                game.addPlayer(OPPONENT, opponent);
            }
            enemy.setId(id);
            enemy.setOwner(game.getPlayer(OPPONENT));
            enemy.setPosition(hex);
            enemy.setFacing(3);
            enemy.setDeployed(true);
            enemy.setDone(done);
            game.addEntity(enemy, false);
            moving.board.source.refresh();
            return null;
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void nameplateAttackPreviewsPlansThenConfirmsOnce(boolean dfa) throws Exception {
        RulesManager rules = Game.rulesManager;
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Game.rulesManager = new TWRulesManager();
            Entity target = new MekFileParser(new File("testresources/megamek/common/units/Sagittaire SGT-14D.mtf"))
                  .getEntity();
            addEnemy(moving, target, 11, NORTH_3, true);
            GpuMovePlan plan = plan(moving);
            var options = shown(moving).attacks().choices();
            assertEquals(2, options.size(), options::toString);
            var attack = options.stream().filter(choice -> choice.dfa() == dfa).findFirst().orElseThrow();
            assertEquals(11, attack.target());
            assertEquals(dfa ? 29 : 19, attack.deals());
            assertEquals(dfa ? 19 : 10, attack.takes());
            assertEquals(dfa, !attack.landing().isEmpty());
            assertEquals(dfa ? "8+" : "6+", attack.roll());
            assertEquals(dfa ? 42 : 72, attack.odds());
            if (dfa) {
                assertEquals("10+", attack.landing());
                assertEquals(17, attack.landingOdds());
            }
            plan.showAttack(attack, false);
            Snapshot peek = shown(moving);
            assertEquals(NORTH_3, peek.hover().getLast().coords());
            assertTrue(peek.route().isEmpty());
            plan.leaveAttack(attack);
            assertNull(shown(moving).attacks().shown());
            plan.showAttack(attack, true);
            Snapshot armed = shown(moving);
            assertTrue(armed.attacks().planned());
            assertEquals(peek.hover(), armed.route());
            assertEquals(0, onSwing(() -> moving.display.getPlannedMovement().length()));
            assertTrue(armed.canUndo());
            plan.undo();
            assertTrue(shown(moving).route().isEmpty());
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
            plan.showAttack(options.stream().filter(choice -> choice.dfa() != dfa).findFirst().orElseThrow(), true);
            assertEquals(!dfa, shown(moving).attacks().shown().dfa());
            plan.showAttack(attack, true);
            assertEquals(attack, shown(moving).attacks().shown());
            plan.confirmAttack(attack);
            plan.confirmAttack(attack);
            settle();
            verify(moving.client).moveEntity(eq(moving.unit.getId()), argThat(path ->
                  path.getLastStep().getType() == attack.type()
                        && path.getLastStep().getTarget(moving.board.game) == target));
        } finally {
            Game.rulesManager = rules;
        }
    }

    @Test
    void undoAttackRestoresTheDraftAndItsWaypoint() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity enemy = new MekFileParser(new File("testresources/megamek/common/units/Sagittaire SGT-14D.mtf"))
                  .getEntity();
            enemy.setShutDown(true);
            addEnemy(moving, enemy, 11, NORTH_3, false);
            GpuMovePlan plan = plan(moving);
            plan.planTo(NORTH_1, 0, true);
            Snapshot draft = shown(moving);
            assertFalse(draft.pins().isEmpty());
            assertEquals(1, draft.attacks().choices().size(), "A shutdown enemy can be charged before its turn");
            var charge = draft.attacks().choices().getFirst();
            assertFalse(charge.dfa());
            plan.showAttack(charge, true);
            assertEquals(NORTH_3, shown(moving).destination());
            plan.planTo(NORTH_2, 0, false);
            plan.confirmAt(NORTH_1, 0);
            assertTrue(shown(moving).attacks().planned());
            plan.undo();
            Snapshot restored = shown(moving);
            assertEquals(draft.route(), restored.route());
            assertEquals(draft.pins(), restored.pins());
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
        }
    }

    @Test
    void switchingUnitsDropsTheAttackAndRejectsQueuedClicks() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity enemy = new MekFileParser(new File("testresources/megamek/common/units/Sagittaire SGT-14D.mtf"))
                  .getEntity();
            addEnemy(moving, enemy, 11, NORTH_3, true);
            GpuMovePlan plan = plan(moving);
            var attack = shown(moving).attacks().choices().getFirst();
            plan.showAttack(attack, true);
            assertTrue(shown(moving).attacks().planned());
            onSwing(() -> {
                moving.display.selectEntity(moving.board.entity.getId());
                moving.board.source.refresh();
                plan.showAttack(attack, true);
                plan.confirmAttack(attack);
                return null;
            });
            Snapshot selected = shown(moving);
            assertEquals(moving.board.entity.getId(), selected.entityId());
            assertNull(selected.attacks().shown());
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
        }
    }

    @Test
    void attackRequiresAnEligibleTargetEvenAtConfirmation() throws Exception {
        try (GpuMovementFixture moving = GpuMovementFixture.create()) {
            Entity enemy = new MekFileParser(new File("testresources/megamek/common/units/Sagittaire SGT-14D.mtf"))
                  .getEntity();
            addEnemy(moving, enemy, 11, NORTH_4, false);
            GpuMovePlan plan = plan(moving);
            assertTrue(shown(moving).attacks().choices().isEmpty());
            onSwing(() -> {
                enemy.setDone(true);
                moving.board.source.refresh();
                return null;
            });
            var choices = shown(moving).attacks().choices();
            assertEquals(1, choices.size(), "Within run but outside jump range");
            var charge = choices.getFirst();
            assertFalse(charge.dfa());
            plan.showAttack(charge, true);
            assertTrue(shown(moving).attacks().planned());
            onSwing(() -> {
                enemy.setPosition(NORTH_5);
                plan.confirmAttack(charge);
                return null;
            });
            assertNull(shown(moving).attacks().shown());
            verify(moving.client, never()).moveEntity(anyInt(), any(MovePath.class));
        }
    }

    /** A Bulldog with a 10-ton infantry compartment and foot platoon 8 aboard, selected in the display at TANK. */
    private static Entity selectApc(GpuMovementFixture moving) throws Exception {
        Entity apc = new MekFileParser(new File("testresources/megamek/common/units/Bulldog Medium Tank.blk"))
              .getEntity();
        apc.addTransporter(new InfantryCompartment(10));
        Entity platoon = platoon();
        onSwing(() -> {
            platoon.setId(8);
            platoon.setOwner(moving.board.player);
            platoon.setDeployed(true);
            moving.board.game.addEntity(platoon, false);
            apc.load(platoon, false);
            platoon.setTransportId(6);
            // It boarded on an earlier turn, so it may leave this one
            platoon.setLoadedThisTurn(false);
            return null;
        });
        return select(moving, apc, 6, TANK);
    }

    /** A foot platoon of the local player standing at the hex. */
    private static void addPlatoon(GpuMovementFixture moving, int id, Coords hex) throws Exception {
        Entity platoon = platoon();
        onSwing(() -> {
            platoon.setId(id);
            platoon.setOwner(moving.board.player);
            platoon.setPosition(hex);
            platoon.setDeployed(true);
            moving.board.game.addEntity(platoon, false);
            moving.board.source.refresh();
            return null;
        });
    }

    private static Entity platoon() throws Exception {
        return new MekFileParser(new File("testresources/megamek/common/units/Foot Platoon (AFFS) (Laser 3067+).blk"))
              .getEntity();
    }

    /** A Bulldog Medium Tank with a Combat Vehicle Escape Pod in the rear, selected in the display at TANK. */
    private static Entity selectEscapePodTank(GpuMovementFixture moving) throws Exception {
        Entity tank = new MekFileParser(new File("testresources/megamek/common/units/Bulldog Medium Tank.blk"))
              .getEntity();
        tank.addEquipment(EquipmentType.get("ISCombatVehicleEscapePod"), Tank.LOC_REAR);
        return select(moving, tank, 6, TANK);
    }

    /**
     * A foot platoon with the Bridge-Building Engineers specialization (and so its bridge kit), selected in the
     * display at ENGINEERS; asked for the bridge type, the player chooses a light bridge.
     */
    private static Entity selectBridgeEngineers(GpuMovementFixture moving) throws Exception {
        ConvInfantry engineers = (ConvInfantry) new MekFileParser(
              new File("testresources/megamek/common/units/Foot Platoon (AFFS) (Laser 3067+).blk")).getEntity();
        engineers.setSpecializations(ConvInfantry.BRIDGE_ENGINEERS);
        doReturn(Messages.getString("MovementDisplay.BuildBridgeDialog.light")).when(moving.gui)
              .input(anyString(), anyString(), anyInt(), any(), any());
        return select(moving, engineers, 7, ENGINEERS);
    }

    /** Puts a unit of the local player on the board facing north and selects it in the display. */
    private static Entity select(GpuMovementFixture moving, Entity unit, int id, Coords position) throws Exception {
        onSwing(() -> {
            unit.setId(id);
            unit.setOwner(moving.board.player);
            unit.setPosition(position);
            unit.setFacing(0);
            unit.setDeployed(true);
            moving.board.game.addEntity(unit, false);
            moving.display.selectEntity(id);
            return null;
        });
        return unit;
    }

    /** A left click as GpuHud sends it for movement it does not plan: MegaMek's board tool, press and click. */
    private static void megamekClick(GpuMovementFixture moving, Coords hex) throws Exception {
        moving.board.source.hover(hex, 0);
        moving.board.source.click(hex, false, 0);
        settle();
    }

    /** A move that launches the escape pod to the hex (the step's data 0 and 1 are its x and y). */
    private static boolean launchesPodTo(MovePath path, Coords hex) {
        return path.getStepVector().stream().anyMatch(step -> (step.getType() == MoveStepType.LAUNCH_ESCAPE_POD)
              && Integer.valueOf(hex.getX()).equals(step.getAdditionalData(0))
              && Integer.valueOf(hex.getY()).equals(step.getAdditionalData(1)));
    }

    /** EDT, in one event: sets the hovered hex, captures, and returns the published hover route. */
    private static List<Step> hoverAfterCapture(GpuBoardSource source, Coords hex) throws Exception {
        return onSwing(() -> {
            source.setHover(hex);
            source.refresh();
            return source.takeFrame().panels().move().hover();
        });
    }

    /**
     * The source's plan over the fixture's real display, which is the source's phase panel from now on, after a
     * capture: the HUD only sends commands for a plan it was shown.
     */
    private static GpuMovePlan plan(GpuMovementFixture moving) throws Exception {
        moving.board.panel = moving.display;
        shown(moving);
        return moving.board.source.moves();
    }

    /** The hex whose centre is the given annotation plane anchor, in tactical capture pixels (scale 1). */
    private static Coords hexAt(BoardTactical.Point centre) {
        int x = Math.round((centre.x() - 42) / 63f);
        return new Coords(x, Math.round((centre.y() - 36 - ((x & 1) == 1 ? 36 : 0)) / 72f));
    }

    /** The plan the source published after every posted command, search and republish ran. */
    private static Snapshot shown(GpuMovementFixture moving) throws Exception {
        settle();
        return onSwing(() -> {
            moving.board.source.refresh();
            return moving.board.source.takeFrame().panels().move();
        });
    }

    /** Lets posted commands run, then the search job they asked for and its republish. */
    private static void settle() throws Exception {
        for (int pass = 0; pass < 3; pass++) {
            onSwing(() -> null);
        }
    }

    /**
     * Scripted movement turns instead of a server: an opponent joins, the client follows the game's current turn as
     * Client.isMyTurn, getMyTurn, getFirstEntityNum and getNextEntityNum do, and the turns go to these players in
     * order; the first begins now.
     */
    private static void scriptTurns(GpuMovementFixture moving, int... players) throws Exception {
        onSwing(() -> {
            Game game = moving.board.game;
            Player opponent = new Player(OPPONENT, "Opponent");
            opponent.setTeam(2);
            game.addPlayer(OPPONENT, opponent);
            game.setTurnVector(Arrays.stream(players).mapToObj(GameTurn::new).toList());
            Client client = moving.client;
            when(client.isMyTurn()).thenAnswer(invocation -> (game.getTurn() != null)
                  && game.getTurn().isValid(LOCAL, game));
            when(client.getMyTurn()).thenAnswer(invocation -> game.getTurn());
            when(client.getFirstEntityNum()).thenAnswer(invocation -> game.getFirstEntityNum(game.getTurn()));
            when(client.getNextEntityNum(anyInt()))
                  .thenAnswer(invocation -> game.getNextEntityNum(game.getTurn(), invocation.getArgument(0)));
            game.setTurnIndex(0, Player.PLAYER_NONE);
            return null;
        });
    }

    /** The server's answer to a move: the units it moved are done, and the next scripted turn begins. */
    private static void nextTurn(GpuMovementFixture moving, Entity... moved) throws Exception {
        onSwing(() -> {
            Game game = moving.board.game;
            for (Entity unit : moved) {
                unit.setDone(true);
            }
            game.setTurnIndex(game.getTurnIndex() + 1, game.getTurn().playerId());
            return null;
        });
    }

    /**
     * Turns own, opponent, own, opponent: Hold all on the first holds the Sagittaire (its skip is sent), and the
     * server answers with the opponent's turn.
     */
    private static GpuMovePlan holdTheFirstTurn(GpuMovementFixture moving) throws Exception {
        scriptTurns(moving, LOCAL, OPPONENT, LOCAL, OPPONENT);
        GpuMovePlan plan = plan(moving);
        plan.holdAll();
        settle();
        verify(moving.client).moveEntity(eq(moving.unit.getId()), argThat(GpuMovePlanTest::held));
        nextTurn(moving, moving.unit);
        return plan;
    }

    /** The plan once a capture saw the change and the hold's own event, which that capture asked for, ran. */
    private static Snapshot afterHold(GpuMovementFixture moving) throws Exception {
        shown(moving);
        return shown(moving);
    }

    /** A move without steps: MegaMek's skip, the unit holds its position. */
    private static boolean held(MovePath path) {
        return path.length() == 0;
    }

    /** Each step as "x,y f{facing} {band}". */
    private static List<String> route(List<Step> steps) {
        return steps.stream().map(step -> step.coords().getX() + "," + step.coords().getY() + " f" + step.facing()
              + " " + step.band()).toList();
    }
}
