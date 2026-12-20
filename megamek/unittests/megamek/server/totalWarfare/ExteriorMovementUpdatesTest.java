/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.server.totalWarfare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.Vector;
import java.util.stream.Stream;

import megamek.common.Hex;
import megamek.common.Player;
import megamek.common.Report;
import megamek.common.battleArmor.BattleArmor;
import megamek.common.battleArmor.BattleArmorHandles;
import megamek.common.bays.ASFBay;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.GamePhase;
import megamek.common.enums.MoveStepType;
import megamek.common.event.GameReportEvent;
import megamek.common.game.Game;
import megamek.common.game.GameTurn;
import megamek.common.loaders.MekFileParser;
import megamek.common.moves.MovePath;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.packets.Packet;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.PilotingRollData;
import megamek.common.rolls.Roll;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.IAero;
import megamek.common.units.InfantryCompartment;
import megamek.common.units.UnitLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ExteriorMovementUpdatesTest {
    private record Update(int id, Coords position, List<UnitLocation> path, List<Integer> riders, EntityMovementType type) { }

    private static List<Update> captureUpdates(TWGameManager manager) {
        var updates = new ArrayList<Update>();
        doAnswer(call -> {
            Packet packet = call.getArgument(0);
            if (packet.command() == PacketCommand.ENTITY_UPDATE) {
                var entity = packet.getEntity(1);
                var path = packet.getUnitLocationVector(2);
                updates.add(new Update(entity.getId(), entity.getPosition(), path == null ? List.of() : List.copyOf(path),
                      entity.getExternalUnits().stream().map(Entity::getId).toList(), entity.moved));
            }
            return null;
        }).when(manager).send(any(Packet.class));
        doNothing().when(manager).sendServerChat(anyString());
        return updates;
    }

    @ParameterizedTest
    @CsvSource({"Cheetah F-11.blk, LAND, 9605, 9606", "Atlas AS7-D.mtf, GET_UP, 2180, 2185"})
    void checkFollowsTheUnitUpdateAndUsesThePhaseRoll(String file, MoveStepType action, int reason, int result)
          throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(new TWGameManager());
            var game = manager.getGame();
            game.initializeRulesManager(OptionsConstants.RULES_TW);
            game.addPlayer(0, new Player(0, "Movement review"));
            game.setBoard(new Board(9, 9, Stream.generate(Hex::new).limit(81).toArray(Hex[]::new)));
            game.setPhase(GamePhase.MOVEMENT);
            var unit = new MekFileParser(new File("testresources/megamek/common/units", file)).getEntity();
            unit.setId(1);
            unit.setOwner(game.getPlayer(0));
            unit.setPosition(new Coords(4, 7));
            unit.setFacing(0);
            unit.setDeployed(true);
            unit.getCrew().setPiloting(0, 0);
            if (unit instanceof IAero aero) {
                unit.setAltitude(1);
                aero.setCurrentVelocity(1);
            } else {
                unit.setProne(true);
            }
            game.addEntity(unit);
            List<Packet> packets = new ArrayList<>();
            doAnswer(call -> packets.add(call.getArgument(0, Packet.class))).when(manager).send(any(Packet.class));
            var path = new MovePath(game, unit).addStep(action);
            new MovePathHandler(manager, unit, path, null).processMovement();

            assertTrue(unit.isDone() && !unit.isAirborne() && !unit.isProne());
            var special = packets.stream().filter(p -> p.command() == PacketCommand.SENDING_REPORTS_SPECIAL)
                  .findFirst().orElseThrow();
            var update = packets.subList(0, packets.indexOf(special)).stream()
                  .filter(p -> p.command() == PacketCommand.ENTITY_UPDATE).findFirst().orElseThrow();
            assertEquals(unit.getId(), update.getEntity(1).getId());
            var lines = special.getReportList(0);
            assertTrue(new GameReportEvent(this, "", lines).isMovementCheck());
            assertTrue(lines.getLast().checkResult);
            assertEquals(lines.getFirst().checkId, lines.getLast().checkId);
            assertEquals(manager.getMainPhaseReport().stream()
                  .filter(r -> r.messageId == reason || r.messageId == result).toList(), lines);
        } finally { Game.rulesManager = previousRules; }
    }

    @Test
    void maneuverAndNonFallChecksShareDeliveryWithoutRepeatingDuringAnInterruption() throws Exception {
        var manager = spy(new TWGameManager());
        var game = manager.getGame();
        game.setPhase(GamePhase.MOVEMENT);
        var unit = new MekFileParser(new File("testresources/megamek/common/units/Cheetah F-11.blk")).getEntity();
        unit.setId(1);
        unit.setOwner(new Player(0, "Blue"));
        unit.setGame(game);
        var pos = new Coords(1, 2);
        var target = new PilotingRollData(unit.getId(), 13, "control");
        List<Packet> packets = new ArrayList<>();
        doAnswer(call -> packets.add(call.getArgument(0, Packet.class))).when(manager).send(any(Packet.class));
        doAnswer(call -> packets.add(call.getArgument(1, Packet.class))).when(manager).send(eq(0), any(Packet.class));
        manager.withMovementChecks(() -> {
            assertFalse(manager.doSkillCheckManeuver(unit, target, new Report(9604).with(unit).add("Immelmann")));
            assertTrue(manager.doSkillCheckWhileMoving(unit, 0, pos, pos, target, false) > 0);
            manager.sendNewSpecialReportsTo(0);
            assertTrue(packets.isEmpty(), "The interruption must not show checks ahead of the movement");
        });
        assertEquals(1, packets.size());
        var lines = packets.getFirst().getReportList(0);
        assertEquals(List.of(9604, 9600, 9601, 2195, 2190), lines.stream().map(line -> line.messageId).toList());
        assertEquals(2, lines.stream().map(line -> line.checkId).distinct().count());
        assertTrue(new GameReportEvent(this, "", lines).isMovementCheck());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 6})
    void carrierPublishesItsFlightThenTheFightersThenTheirLaunchChecks(int count) throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(new TWGameManager());
            List<Packet> packets = new ArrayList<>();
            doAnswer(call -> packets.add(call.getArgument(0, Packet.class))).when(manager).send(any(Packet.class));
            doNothing().when(manager).sendServerChat(anyString());
            var game = manager.getGame();
            game.initializeRulesManager(OptionsConstants.RULES_TW);
            game.addPlayer(0, new Player(0, "Launch review"));
            game.setBoard(new Board(9, 9, Stream.generate(Hex::new).limit(81).toArray(Hex[]::new)));
            game.setPhase(GamePhase.MOVEMENT);
            game.setTurnVector(List.of(new GameTurn(0)));
            game.setTurnIndex(0, Player.PLAYER_NONE);
            var carrier = new MekFileParser(new File("testresources/megamek/common/units/Union (3055).blk")).getEntity();
            carrier.setId(1);
            carrier.setOwner(game.getPlayer(0));
            carrier.setPosition(new Coords(4, 6));
            carrier.setDeployed(true);
            carrier.setFacing(1);
            carrier.setAltitude(5);
            ((IAero) carrier).setCurrentVelocity(0);
            ((IAero) carrier).setNextVelocity(0);
            game.addEntity(carrier);
            carrier.removeTransporter(carrier.getFighterBays().getFirst());
            var bay = new ASFBay(6, 2, 3);
            carrier.addTransporter(bay);
            var fighters = new Vector<Integer>();
            for (int i = 0; i < count; i++) {
                var fighter = new MekFileParser(new File("testresources/megamek/common/units/Cheetah F-11.blk")).getEntity();
                fighter.setId(i + 2);
                fighter.setOwner(game.getPlayer(0));
                fighter.setDeployed(true);
                fighter.setDone(true);
                fighter.getCrew().setPiloting(i == 5 ? 1 : 0, 0);
                game.addEntity(fighter);
                carrier.load(fighter, false);
                fighter.setTransportId(carrier.getId());
                fighters.add(fighter.getId());
            }
            var launch = new TreeMap<Integer, Vector<Integer>>();
            launch.put(0, fighters);
            var path = new MovePath(game, carrier);
            path.addStep(MoveStepType.FORWARDS).addStep(MoveStepType.LAUNCH, launch);
            assertTrue(path.isMoveLegal());
            var end = path.getFinalCoords();
            assertNotEquals(carrier.getPosition(), end);
            Roll two = mock(Roll.class);
            when(two.getIntValue()).thenReturn(2);
            when(two.getReport()).thenReturn("1 + 1");
            try (var dice = mockStatic(Compute.class, CALLS_REAL_METHODS)) {
                dice.when(() -> Compute.rollD6(2)).thenReturn(two);
                new MovePathHandler(manager, carrier, path, null).processMovement();
            }
            var updates = packets.stream().filter(p -> p.command() == PacketCommand.ENTITY_UPDATE).toList();
            assertEquals(count + 1, game.getTurnsList().size());
            boolean arrived = false;
            List<Integer> released = new ArrayList<>();
            for (var update : updates) {
                var fighter = update.getEntity(1);
                if (fighter.getId() == carrier.getId()) {
                    var route = update.getUnitLocationVector(2);
                    if (route != null && !route.isEmpty()) {
                        assertEquals(end, route.getLast().coords());
                        arrived = true;
                    }
                    continue;
                }
                assertTrue(arrived, "The carrier must arrive before any fighters appear");
                released.add(fighter.getId());
                assertEquals(end, fighter.getPosition());
                assertEquals(Entity.NONE, fighter.getTransportId());
                assertEquals(carrier.getFacing(), fighter.getFacing());
                assertEquals(carrier.getAltitude(), fighter.getAltitude());
                assertTrue(game.getTurnsList().getLast().isValidEntity(fighter, game));
            }
            assertEquals(fighters, released);
            var specials = packets.stream().filter(p -> p.command() == PacketCommand.SENDING_REPORTS_SPECIAL).toList();
            if (count == 1) {
                assertTrue(specials.isEmpty(), "A safe launch has no dice");
                return;
            }
            assertEquals(1, specials.size());
            assertTrue(packets.indexOf(updates.getLast()) < packets.indexOf(specials.getFirst()));
            var lines = specials.getFirst().getReportList(0);
            assertTrue(new GameReportEvent(this, "", lines).isMovementCheck());
            var checks = lines.stream().filter(line -> line.checkResult).toList();
            assertEquals(List.of(2, 3, 4, 1, 5, 6, 7, 1), checks.stream().map(line -> line.subject).toList());
            assertEquals(8, checks.stream().map(line -> line.checkId).distinct().count());
            assertEquals(0, bay.getCurrentDoors(), "Each third launch risks its own door");
            var totals = lines.stream().filter(line -> line.messageId == 9609).toList();
            assertEquals(1, totals.size());
            assertEquals(checks.get(6).checkId, totals.getFirst().checkId);
            assertEquals("10", totals.getFirst().data(2));
        } finally { Game.rulesManager = previousRules; }
    }

    @ParameterizedTest
    @CsvSource({ "true, 2", "true, 0", "false, 0" })
    void carrierPublishesItsUnloadWithTheRouteOnlyDuringMovement(boolean moving, int hexes) throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(new TWGameManager());
            var updates = captureUpdates(manager);
            var game = manager.getGame();
            game.initializeRulesManager(OptionsConstants.RULES_CORE);
            game.addPlayer(0, new Player(0, "Attachment review"));
            game.setBoard(new Board(7, 7, Stream.generate(Hex::new).limit(49).toArray(Hex[]::new)));
            game.setPhase(GamePhase.MOVEMENT);
            var carrier = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
            carrier.setId(1);
            carrier.setOwner(game.getPlayer(0));
            carrier.setPosition(new Coords(3, 5));
            carrier.setDeployed(true);
            game.addEntity(carrier);
            var armor = new BattleArmor();
            armor.setId(2);
            armor.setOwner(game.getPlayer(0));
            armor.setSquadSize(4);
            for (int member = 1; member <= 4; member++) { armor.initializeInternal(1, member); }
            armor.setOriginalWalkMP(1);
            armor.setDeployed(true);
            game.addEntity(armor);
            var handles = spy(new BattleArmorHandles());
            doReturn(true).when(handles).canLoad(armor);
            carrier.addTransporter(handles);
            handles.load(armor);
            armor.setTransportId(carrier.getId());
            armor.setPosition(null);

            var path = new MovePath(game, carrier);
            for (int step = 0; step < hexes; step++) { path.addStep(MoveStepType.FORWARDS); }
            var arrival = path.getFinalCoords();
            var destination = arrival.translated(1);
            if (moving) {
                path.addStep(MoveStepType.UNLOAD, armor, destination);
                assertTrue(path.isMoveLegal());
                new MovePathHandler(manager, carrier, path, null).processMovement();
            } else {
                assertTrue(manager.unloadUnit(carrier, armor, destination, 1, 0));
            }

            assertEquals(arrival, carrier.getPosition());
            assertEquals(destination, armor.getPosition());
            assertEquals(Entity.NONE, armor.getTransportId());
            var release = updates.stream().filter(update -> update.id() == carrier.getId() && update.riders().isEmpty())
                  .findFirst().orElseThrow();
            assertEquals(!moving, release.path().isEmpty(), "Movement unloads must publish the carrier with its route");
            assertEquals(arrival, release.position());
            if (moving) { assertEquals(arrival, release.path().getLast().coords()); }
            if (hexes > 0) { assertEquals(EntityMovementType.MOVE_WALK, release.type()); }
        } finally { Game.rulesManager = previousRules; }
    }

    /** As with an unload, a unit loaded on the way is sent after its carrier's route, so it stays until it boards. */
    @Test
    void carrierPublishesTheUnitItLoadsAfterItsRoute() throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(new TWGameManager());
            var updates = new ArrayList<String>();
            doAnswer(call -> {
                Packet packet = call.getArgument(0);
                if (packet.command() == PacketCommand.ENTITY_UPDATE) {
                    var entity = packet.getEntity(1);
                    var path = packet.getUnitLocationVector(2);
                    updates.add(entity.getId() + (path == null || path.isEmpty() ? "" : " route")
                          + (entity.getTransportId() == Entity.NONE ? "" : " aboard"));
                }
                return null;
            }).when(manager).send(any(Packet.class));
            doNothing().when(manager).sendServerChat(anyString());
            var game = manager.getGame();
            game.initializeRulesManager(OptionsConstants.RULES_CORE);
            game.addPlayer(0, new Player(0, "Transport review"));
            game.setBoard(new Board(7, 7, Stream.generate(Hex::new).limit(49).toArray(Hex[]::new)));
            game.setPhase(GamePhase.MOVEMENT);
            var carrier = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
            carrier.setId(1);
            carrier.setOwner(game.getPlayer(0));
            carrier.setPosition(new Coords(3, 5));
            carrier.setDeployed(true);
            game.addEntity(carrier);
            var path = new MovePath(game, carrier);
            path.addStep(MoveStepType.FORWARDS).addStep(MoveStepType.FORWARDS);
            var armor = new BattleArmor();
            armor.setId(2);
            armor.setOwner(game.getPlayer(0));
            armor.setSquadSize(4);
            for (int member = 1; member <= 4; member++) { armor.initializeInternal(1, member); }
            armor.setOriginalWalkMP(1);
            armor.setPosition(path.getFinalCoords());
            armor.setDeployed(true);
            game.addEntity(armor);
            var compartment = spy(new InfantryCompartment(10));
            doReturn(true).when(compartment).canLoad(armor);
            carrier.addTransporter(compartment);
            path.addStep(MoveStepType.LOAD, armor);
            assertTrue(path.isMoveLegal());

            new MovePathHandler(manager, carrier, path, null).processMovement();

            assertEquals(carrier.getId(), armor.getTransportId());
            assertEquals(List.of("1 route", "2 aboard"), updates);
        } finally { Game.rulesManager = previousRules; }
    }
}
