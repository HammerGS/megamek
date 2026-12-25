/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.server.totalWarfare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.Vector;
import java.util.stream.Stream;

import megamek.common.Hex;
import megamek.common.Player;
import megamek.common.Report;
import megamek.common.ResolvedAttack;
import megamek.common.actions.AirGroundAttack;
import megamek.common.actions.AirGroundAttack.Kind;
import megamek.common.actions.MovementAttack;
import megamek.common.actions.WeaponAttackAction;
import megamek.common.battleArmor.BattleArmor;
import megamek.common.battleArmor.BattleArmorHandles;
import megamek.common.bays.ASFBay;
import megamek.common.board.Board;
import megamek.common.board.BoardType;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.GamePhase;
import megamek.common.enums.MoveStepType;
import megamek.common.equipment.AmmoType;
import megamek.common.equipment.BombLoadout;
import megamek.common.equipment.enums.BombType.BombTypeEnum;
import megamek.common.event.GameReportEvent;
import megamek.common.game.Game;
import megamek.common.game.GameTurn;
import megamek.common.loaders.MekFileParser;
import megamek.common.moves.MovePath;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.marshalling.SanityInputFilter;
import megamek.common.net.packets.Packet;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.PilotingRollData;
import megamek.common.rolls.Roll;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.FallSide;
import megamek.common.units.IAero;
import megamek.common.units.IBomber;
import megamek.common.units.InfantryCompartment;
import megamek.common.units.ProneCause;
import megamek.common.units.Targetable;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import megamek.common.units.UnitLocation;
import megamek.common.util.SerializationHelper;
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

    /** A test-only non-aerospace order: pay heat on arrival, fire only if the target remains in the chosen hex. */
    private record FixedShot(int weapon, int target, Coords hex) implements MovementAttack {
        @Override
        public boolean canDeclare(MovePath path) {
            return path.getFinalCoords().distance(hex) == 1;
        }

        @Override
        public boolean canCommit(Entity actor, MovePath path) {
            return actor.getPosition().distance(hex) == 1 && canFire(actor);
        }

        @Override
        public List<Report> commit(Entity actor) {
            actor.heatBuildup++;
            return List.of();
        }

        @Override
        public boolean canFire(Entity actor) {
            Entity other = actor.getGame().getEntity(target);
            return other != null && hex.equals(other.getPosition());
        }

        @Override
        public List<WeaponAttackAction> attacks(Entity actor) {
            return List.of(new WeaponAttackAction(actor.getId(), Targetable.TYPE_ENTITY, target, weapon));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void movementAttackReservesAGroundUnitsTurnEvenIfTheTargetLaterMoves(boolean targetMoves) throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(new TWGameManager());
            captureUpdates(manager);
            doNothing().when(manager).send(anyInt(), any(Packet.class));
            Game game = manager.getGame();
            game.initializeRulesManager(OptionsConstants.RULES_TW);
            game.setBoard(new Board(9, 9, Stream.generate(Hex::new).limit(81).toArray(Hex[]::new)));
            game.setPhase(GamePhase.MOVEMENT);
            for (int id = 1; id <= 2; id++) {
                game.addPlayer(id, new Player(id, "Player " + id));
                var unit = new MekFileParser(new File("testresources/megamek/common/units", "Atlas AS7-D.mtf"))
                      .getEntity();
                unit.setOwner(game.getPlayer(id));
                unit.setId(id);
                unit.setFacing(0);
                unit.setPosition(new Coords(4, id == 1 ? 6 : 4));
                unit.setDeployed(true);
                game.addEntity(unit);
            }
            Entity actor = game.getEntity(1);
            var path = new MovePath(game, actor).addStep(MoveStepType.FORWARDS);
            var order = new FixedShot(actor.getWeaponList().getFirst().getEquipmentNum(), 2, new Coords(4, 4));
            path.setMovementAttack(order);
            assertTrue(order.canDeclare(path));
            new MovePathHandler(manager, actor, path, null).processMovement();
            assertEquals(1, actor.heatBuildup);
            assertFalse(game.addMovementAttack(1, order));
            game.setPhase(GamePhase.PRE_FIRING);
            manager.queueMovementAttacks();
            assertEquals(order, game.getMovementAttack(1));
            if (targetMoves) {
                game.getEntity(2).setPosition(new Coords(5, 4));
            }
            game.setPhase(GamePhase.FIRING);
            manager.resetEntityPhase(GamePhase.FIRING);
            manager.setIneligible(GamePhase.FIRING);
            assertFalse(actor.isSelectableThisTurn());
            assertTrue(game.getActionsVector().isEmpty());
            manager.queueMovementAttacks();
            manager.queueMovementAttacks();
            assertEquals(targetMoves ? 0 : 1, game.getActionsVector().size());
            assertFalse(actor.isSelectableThisTurn());
            assertEquals(1, actor.heatBuildup);
            if (targetMoves) {
                assertTrue(manager.getMainPhaseReport().stream().anyMatch(r -> r.messageId == 9618));
            } else {
                var shot = (WeaponAttackAction) game.getActionsVector().getFirst();
                assertTrue(shot.isDeclaredInMovement());
                assertEquals(2, shot.getTargetId());
            }
        } finally {
            Game.rulesManager = previousRules;
        }
    }

    @ParameterizedTest
    @CsvSource({"STRAFE,3,Total Warfare", "STRIKE,2,Core Rules", "ALTITUDE,3,Core Rules", "DIVE,1,Total Warfare"})
    void groundAttackCommitsInMovementAndOnlyFiresOnce(Kind kind, int endAltitude, String rules) throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(new TWGameManager());
            captureUpdates(manager);
            doNothing().when(manager).send(anyInt(), any(Packet.class));
            Game game = manager.getGame();
            game.initializeRulesManager(rules);
            List<ResolvedAttack> playback = new ArrayList<>();
            doAnswer(call -> {
                Packet packet = call.getArgument(1);
                if (packet.command() == PacketCommand.ENTITY_ATTACK_RESOLVED) {
                    playback.add((ResolvedAttack) packet.getObject(0));
                }
                return null;
            }).when(manager).send(eq(0), any(Packet.class));
            game.addPlayer(0, new Player(0, "Flight"));
            game.addPlayer(1, new Player(1, "Ground"));
            game.setBoard(new Board(11, 24, Stream.generate(Hex::new).limit(264).toArray(Hex[]::new)));
            game.setPhase(GamePhase.MOVEMENT);
            var fighter = new MekFileParser(new File("testresources/megamek/common/units", "Cheetah F-11.blk"))
                  .getEntity();
            fighter.setId(1);
            fighter.setOwner(game.getPlayer(0));
            fighter.setPosition(new Coords(5, 21));
            fighter.setFacing(0);
            fighter.setAltitude(kind == Kind.DIVE ? 4 : 3);
            // Keep even the lowest bomb roll's scatter on this small board so a landing is always emitted.
            fighter.getCrew().setGunnery(0, 0);
            fighter.setDeployed(true);
            game.addEntity(fighter);
            var bomber = (IBomber) fighter;
            BombLoadout loadout = new BombLoadout();
            loadout.put(BombTypeEnum.HE, 2);
            bomber.setExtBombChoices(loadout);
            bomber.applyBombs();
            fighter.newRound(1);
            ((IAero) fighter).setCurrentVelocity(1);
            var target = new MekFileParser(new File("testresources/megamek/common/units", "Atlas AS7-D.mtf"))
                  .getEntity();
            target.setId(2);
            target.setOwner(game.getPlayer(1));
            target.setPosition(new Coords(5, 14));
            target.setDeployed(true);
            game.addEntity(target);
            MovePath path = new MovePath(game, fighter);
            if (kind == Kind.DIVE) {
                path.addStep(MoveStepType.DOWN);
            }
            for (int i = 0; i < 16; i++) {
                path.addStep(MoveStepType.FORWARDS);
            }
            var bombs = fighter.getBombs(AmmoType.F_GROUND_BOMB);
            // Two identical stores: selecting the external one must leave the first, internal one aboard.
            bombs.getFirst().setInternalBomb(true);
            var cells = AirGroundAttack.run(AirGroundAttack.track(path), target.getPosition(), kind, 2);
            var weapons = kind.bombing() ? List.<Integer>of()
                  : AirGroundAttack.mounts(fighter, kind).stream().limit(kind == Kind.STRAFE ? 2 : 1)
                        .map(weapon -> weapon.getEquipmentNum()).toList();
            var payload = kind.bombing() ? bombs.reversed().stream().limit(cells.size()).map(b -> List.of(b.getEquipmentNum()))
                  .toList() : List.<List<Integer>>of();
            var run = new AirGroundAttack(kind, fighter.getBoardId(), cells, Targetable.TYPE_ENTITY, target.getId(),
                  weapons, payload);
            assertTrue(run.canDeclare(path), () -> "Flight " + path + ", cells " + cells + ", payload " + payload);
            path.setMovementAttack(run);
            MovePath received = path.clone();
            received.compile(game, fighter, false);
            assertTrue(run.canDeclare(received));
            var bytes = new ByteArrayOutputStream();
            try (var out = new ObjectOutputStream(bytes)) {
                out.writeObject(path.clone().getMovementAttack());
            }
            try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                in.setObjectInputFilter(new SanityInputFilter());
                assertEquals(run, in.readObject());
            }
            if (kind == Kind.ALTITUDE) {
                assertFalse(new AirGroundAttack(kind, fighter.getBoardId(), cells, 0, 0, weapons,
                      List.of(payload.getFirst(), payload.getFirst())).canDeclare(path));
            }
            new MovePathHandler(manager, fighter, path, null).processMovement();
            assertEquals(run, game.getMovementAttack(fighter.getId()));
            assertEquals(cells, fighter.getGroundAttackHexes());
            assertEquals(kind, fighter.getGroundAttack().kind());
            String saved = SerializationHelper.getSaveGameXStream().toXML(game.getMovementAttack(fighter.getId()));
            assertEquals(run, SerializationHelper.getLoadSaveGameXStream().fromXML(saved));
            assertEquals(endAltitude, fighter.getAltitude());
            assertTrue(game.getActionsVector().isEmpty());
            assertEquals(2, fighter.getBombs(AmmoType.F_GROUND_BOMB).size());
            if (kind == Kind.DIVE) {
                var checks = java.util.Collections.list(game.getControlRolls());
                assertEquals(1, checks.size());
                assertEquals(3, checks.getFirst().getValue());
            }
            game.setPhase(GamePhase.FIRING);
            manager.resetEntityPhase(GamePhase.FIRING);
            manager.setIneligible(GamePhase.FIRING);
            assertFalse(fighter.isSelectableThisTurn());
            manager.queueMovementAttacks();
            manager.queueMovementAttacks();
            assertFalse(fighter.isSelectableThisTurn());
            assertEquals(endAltitude, fighter.getAltitude());
            var shots = game.getActionsVector().stream().map(WeaponAttackAction.class::cast).toList();
            assertEquals(kind == Kind.STRAFE ? 3 * weapons.size() : cells.size(), shots.size());
            if (kind == Kind.STRAFE) {
                assertEquals(weapons, shots.stream().filter(WeaponAttackAction::isStrafingFirstShot)
                      .map(WeaponAttackAction::getWeaponId).toList());
                assertEquals(weapons, shots.subList(0, weapons.size()).stream().map(WeaponAttackAction::getWeaponId).toList());
            } else if (kind.bombing()) {
                assertEquals(cells.size(), shots.stream().map(WeaponAttackAction::getWeaponId).distinct().count());
                assertEquals(1, shots.getFirst().getBombPayload().getCount(BombTypeEnum.HE));
            }
            manager.resolveOnlyWeaponAttacks();
            assertTrue(game.getActionsVector().isEmpty());
            assertFalse(game.getAttacksVector().isEmpty());
            manager.handleAttacks();
            var fired = playback.stream().filter(event -> event.kind() == ResolvedAttack.Kind.SHOT).toList();
            assertFalse(fired.isEmpty());
            for (var event : fired) {
                var aim = event.target().coords();
                assertEquals(kind.bombing() ? aim : aim.translated(3), event.attacker().coords());
                assertEquals(0, event.attacker().facing());
                assertEquals(endAltitude + kind.loss, event.attacker().form().altitude());
                assertEquals(kind.bombing(), event.shot().artillery());
            }
            assertEquals(path.getFinalCoords(), fighter.getPosition());
            if (kind.bombing()) {
                assertEquals(2 - cells.size(), fighter.getBombs(AmmoType.F_GROUND_BOMB).size());
                assertEquals(kind == Kind.ALTITUDE ? 1 : 0, bomber.getUsedInternalBombs());
                assertFalse(bombs.getLast().hasUsableShotsLeft());
            }
            fighter.newRound(2);
            assertTrue(fighter.getGroundAttackHexes().isEmpty());
        } finally {
            Game.rulesManager = previousRules;
        }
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

    @ParameterizedTest
    @CsvSource({"GET_UP, 1, true", "GET_UP, 4, true", "CAREFUL_STAND, 1, true", "GET_UP, 1, false"})
    void gettingUpPublishesTheAttemptBeforeTheNextStepOrAnotherFall(MoveStepType action, int die, boolean fail)
          throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(TWGameManager.class);
            var updates = captureUpdates(manager);
            var game = manager.getGame();
            game.setBoard(new Board(9, 9, Stream.generate(Hex::new).limit(81).toArray(Hex[]::new)));
            var start = new Coords(4, 4);
            var unit = walker(manager, start, 3, 0, 0, OptionsConstants.RULES_TW);
            unit.setProne(ProneCause.FORCED);
            unit.setFallSide(FallSide.FRONT);
            var path = new MovePath(game, unit).addStep(action);
            if (action == MoveStepType.GET_UP) {
                path.addStep(MoveStepType.TURN_RIGHT).addStep(MoveStepType.FORWARDS);
            }
            assertTrue(path.isMoveLegal());
            var check = roll(fail ? 2 : 10);
            var safe = roll(8);
            try (var dice = mockStatic(Compute.class, CALLS_REAL_METHODS)) {
                dice.when(Compute::d6).thenReturn(die);
                dice.when(() -> Compute.d6(2)).thenReturn(7);
                dice.when(() -> Compute.rollD6(2)).thenReturn(check, safe);
                new MovePathHandler(manager, unit, path, null).processMovement();
            }

            assertEquals(1, updates.size());
            var steps = updates.getFirst().path();
            assertEquals(fail ? 2 : 3, steps.size());
            assertEquals(start, steps.getFirst().coords());
            assertEquals(3, steps.getFirst().facing());
            assertEquals(ProneCause.NONE, steps.getFirst().proneCause());
            assertEquals(fail, unit.isProne());
            assertEquals(fail ? start : start.translated(4), unit.getPosition());
            assertEquals(unit.getPosition(), steps.getLast().coords());
            assertEquals(unit.getFacing(), steps.getLast().facing());
            assertEquals(unit.getProneCause(), steps.getLast().proneCause());
            assertEquals(unit.getFallSide(), steps.getLast().fallSide());
        } finally {
            Game.rulesManager = previousRules;
        }
    }

    @ParameterizedTest
    @CsvSource({"0, 0, false, true", "0, 0, true, true", "0, 0, false, false", "0, 0, true, false",
          "0, 1, false, true", "1, 1, false, true", "0, 1, true, true", "1, 1, true, true", "1, 2, false, true",
          "0, 1, false, false", "1, 1, false, false", "0, 1, true, false", "1, 1, true, false"})
    void rubbleAndWaterEntryPublishTheResolvedStepOnce(int fromDepth, int toDepth, boolean approach, boolean fail)
          throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(TWGameManager.class);
            var updates = captureUpdates(manager);
            var game = manager.getGame();
            var board = new Board(9, 9, Stream.generate(Hex::new).limit(81).toArray(Hex[]::new));
            var from = new Coords(4, 4);
            var to = from.translated(0);
            if (fromDepth > 0) { board.getHex(from).addTerrain(new Terrain(Terrains.WATER, fromDepth)); }
            board.getHex(to).addTerrain(toDepth == 0 ? new Terrain(Terrains.RUBBLE, 1)
                  : new Terrain(Terrains.WATER, toDepth));
            game.setBoard(board);
            var unit = walker(manager, approach ? from.translated(3) : from, 0, approach ? 0 : -fromDepth, 0,
                  OptionsConstants.RULES_TW);
            var path = new MovePath(game, unit);
            if (approach) { path.addStep(MoveStepType.FORWARDS); }
            path.addStep(MoveStepType.FORWARDS);
            // An interrupted route must omit the untraveled step beyond the fall.
            if (fail && !approach && toDepth <= 1) { path.addStep(MoveStepType.FORWARDS); }
            assertTrue(path.isMoveLegal());
            // The approach succeeds. Keep subsequent damage and breach rolls away from critical results.
            var six = roll(6);
            var two = roll(2);
            try (var dice = mockStatic(Compute.class, CALLS_REAL_METHODS)) {
                dice.when(Compute::d6).thenReturn(3);
                dice.when(() -> Compute.d6(2)).thenReturn(7);
                var entry = fail ? two : six;
                if (approach && fromDepth > 0) {
                    dice.when(() -> Compute.rollD6(2)).thenReturn(six, entry, six);
                } else {
                    dice.when(() -> Compute.rollD6(2)).thenReturn(entry, six);
                }
                new MovePathHandler(manager, unit, path, null).processMovement();
            }

            assertEquals(1, updates.size());
            var update = updates.getFirst();
            assertEquals(EntityMovementType.MOVE_WALK, update.type());
            assertEquals(to, update.position());
            assertEquals(approach ? List.of(from, to) : List.of(to),
                  update.path().stream().map(UnitLocation::coords).toList());
            var end = update.path().getLast();
            assertEquals(-toDepth, end.elevation());
            assertEquals(unit.getFacing(), end.facing());
            assertEquals(fail ? ProneCause.FORCED : ProneCause.NONE, end.proneCause());
            assertEquals(unit.getFallSide(), end.fallSide());
        } finally {
            Game.rulesManager = previousRules;
        }
    }

    @ParameterizedTest
    @CsvSource({
          "Total Warfare, rubble, 1, FRONT, 3",
          "Total Warfare, rubble, 3, RIGHT, 5",
          "Total Warfare, water,  6, LEFT,  2",
          "Core Rules,    rubble, 1, REAR,  3",
          "Core Rules,    rubble, 3, FRONT, 3",
          "Core Rules,    water,  1, REAR,  3" })
    void terrainFallsUseTheFacingAfterCompletedTurns(String rules, String terrain, int die, FallSide side, int facing)
          throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(TWGameManager.class);
            var updates = captureUpdates(manager);
            var game = manager.getGame();
            var board = new Board(9, 9, Stream.generate(Hex::new).limit(81).toArray(Hex[]::new));
            var target = new Coords(4, 4);
            boolean water = terrain.equals("water");
            board.getHex(target).addTerrain(new Terrain(water ? Terrains.WATER : Terrains.RUBBLE, 1));
            game.setBoard(board);
            // Walk into water in TW. Core only checks running entry, so start two clear hexes farther back.
            int distance = water ? (rules.equals(OptionsConstants.RULES_CORE) ? 3 : 1) : 2;
            var unit = walker(manager, target.translated(0, distance), 1, 0, 0, rules);
            var path = new MovePath(game, unit).addStep(MoveStepType.TURN_RIGHT).addStep(MoveStepType.TURN_RIGHT);
            for (int i = 0; i < distance; i++) { path.addStep(MoveStepType.FORWARDS); }
            // This turn is beyond the failed entry, so the planned final facing must not be used either.
            if (!water) { path.addStep(MoveStepType.TURN_LEFT); }
            assertTrue(path.isMoveLegal());
            var two = roll(2);
            var six = roll(6);
            try (var dice = mockStatic(Compute.class, CALLS_REAL_METHODS)) {
                dice.when(() -> Compute.d6(1)).thenReturn(die);
                dice.when(() -> Compute.d6(2)).thenReturn(7);
                dice.when(() -> Compute.rollD6(2)).thenReturn(two, six);
                new MovePathHandler(manager, unit, path, null).processMovement();
            }

            assertEquals(1, updates.size());
            var steps = updates.getFirst().path();
            assertEquals(2 + distance, steps.size());
            assertEquals(3, steps.get(steps.size() - 2).facing());
            var landing = steps.getLast();
            assertEquals(target, landing.coords());
            assertEquals(ProneCause.FORCED, landing.proneCause());
            assertEquals(side, landing.fallSide());
            assertEquals(facing, landing.facing());
            assertEquals(facing, unit.getFacing());
            assertEquals(facing, unit.getSecondaryFacing());
        } finally {
            Game.rulesManager = previousRules;
        }
    }

    private static Entity walker(TWGameManager manager, Coords start, int facing, int elevation, int boardId,
          String rules) throws Exception {
        doNothing().when(manager).send(anyInt(), any(Packet.class));
        doNothing().when(manager).sendNewSpecialReportsTo(anyInt());
        var game = manager.getGame();
        game.initializeRulesManager(rules);
        game.addPlayer(0, new Player(0, "Movement review"));
        game.setPhase(GamePhase.MOVEMENT);
        var unit = new MekFileParser(new File("testresources/megamek/common/units/Dervish DV-11DK.mtf")).getEntity();
        unit.setId(1);
        unit.setOwner(game.getPlayer(0));
        unit.setBoardId(boardId);
        unit.setPosition(start);
        unit.setElevation(elevation);
        unit.setFacing(facing);
        unit.setSecondaryFacing(facing);
        unit.setDeployed(true);
        game.addEntity(unit);
        return unit;
    }

    private static Roll roll(int value) {
        var roll = mock(Roll.class);
        when(roll.getIntValue()).thenReturn(value);
        when(roll.getReport()).thenReturn(Integer.toString(value));
        return roll;
    }

    @ParameterizedTest
    @CsvSource({
          "cliff,              -1, '',                                   FORCED",
          "backwards downhill, -1, '',                                   FORCED",
          "backwards uphill,    1, '',                                   FORCED",
          "leap,               -3, '',                                   FORCED",
          "broken ice,          0, ice:1;water:1,                        FORCED",
          "turn on ice,         0, ice:1,                                FORCED",
          "turn on black ice,   0, pavement:1;black_ice:1,               FORCED",
          "reckless,            0, ice:1,                                FORCED",
          "jump woods,          0, woods:2,                              FORCED",
          "jump water,          0, water:1,                              FORCED",
          "jump ice,            0, ice:1;water:1,                        FORCED",
          "roof,                0, building:1:0;bldg_elev:1;bldg_cf:5,   FORCED",
          "bog,                 0, swamp:1,                              NONE",
          "uphill cliff,        1, cliff_top:1:8,                        NONE",
          "rough,               0, rough:1,                              NONE" })
    void terrainInterruptionsKeepTheActualLandingAndPosture(String move, int level, String terrain, ProneCause expected)
          throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(TWGameManager.class);
            var updates = captureUpdates(manager);
            var game = manager.getGame();
            var from = new Coords(4, 4);
            var to = from.translated(0);
            var hexes = Stream.generate(Hex::new).limit(81).toArray(Hex[]::new);
            if (move.equals("cliff")) { hexes[from.getY() * 9 + from.getX()] = new Hex(0, "cliff_top:1:1", ""); }
            hexes[to.getY() * 9 + to.getX()] = new Hex(level, terrain, "");
            var board = new Board();
            board.newData(9, 9, hexes, null);
            int boardId = move.equals("broken ice") || move.equals("jump ice") ? 1 : 0;
            if (boardId != 0) {
                game.setBoard(new Board(9, 9, Stream.generate(Hex::new).limit(81).toArray(Hex[]::new)));
                game.getBoard().getHex(to).addTerrain(new Terrain(Terrains.ICE, 1));
            }
            game.setBoard(boardId, board);
            boolean backwards = move.startsWith("backwards");
            boolean jump = move.startsWith("jump");
            boolean skid = move.startsWith("turn");
            var unit = walker(manager, from.translated(3), backwards ? 3 : 0, 0, boardId, OptionsConstants.RULES_TW);
            game.getOptions().getOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_WALK_BACKWARDS).setValue(true);
            game.getOptions().getOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_PSR_JUMP_HEAVY_WOODS).setValue(true);
            game.getOptions().getOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_LEAPING)
                  .setValue(move.equals("leap"));
            var path = new MovePath(game, unit);
            if (jump) { path.addStep(MoveStepType.START_JUMP); }
            if (move.equals("reckless")) { path.setCareful(false); }
            if (move.equals("roof")) { path.addStep(MoveStepType.CLIMB_MODE_ON); }
            var direction = backwards ? MoveStepType.BACKWARDS : MoveStepType.FORWARDS;
            path.addStep(direction);
            path.addStep(direction);
            if (skid) {
                path.addStep(MoveStepType.TURN_RIGHT);
                path.addStep(MoveStepType.FORWARDS);
            }
            assertTrue(path.isMoveLegal());
            var two = roll(2);
            var six = roll(6);
            var twelve = roll(12);
            try (var dice = mockStatic(Compute.class, CALLS_REAL_METHODS)) {
                dice.when(Compute::d6).thenReturn(3);
                dice.when(() -> Compute.d6(2)).thenReturn(7);
                dice.when(() -> Compute.rollD6(1)).thenReturn(six);
                if (move.equals("leap")) {
                    dice.when(() -> Compute.rollD6(2)).thenReturn(twelve, two, six);
                } else {
                    dice.when(() -> Compute.rollD6(2)).thenReturn(two, six);
                }
                new MovePathHandler(manager, unit, path, null).processMovement();
            }
            var steps = updates.getLast().path();
            var end = steps.getLast();
            boolean uphill = move.equals("backwards uphill") || move.equals("uphill cliff");
            boolean falls = expected == ProneCause.FORCED;
            assertEquals(uphill ? from : skid ? to.translated(0) : to, unit.getPosition());
            assertEquals(unit.getPosition(), end.coords());
            assertEquals(unit.getFacing(), end.facing());
            if (move.equals("cliff")) { assertNotEquals(0, end.facing(), "Preserve the direction rolled on the fall"); }
            assertEquals(unit.getElevation(), end.elevation());
            assertEquals(boardId, end.boardId());
            assertEquals(expected, end.proneCause());
            assertEquals(unit.getFallSide(), end.fallSide());
            assertEquals(move.equals("bog"), unit.isStuck());
            assertEquals(skid ? 2 : falls ? 1 : 0,
                  steps.stream().filter(p -> p.proneCause() == ProneCause.FORCED).count());
            if (skid || jump || move.equals("roof")) {
                var impact = steps.get(steps.size() - 2);
                assertEquals(to, impact.coords());
                assertEquals(skid ? ProneCause.FORCED : ProneCause.NONE, impact.proneCause());
                if (move.equals("roof")) { assertEquals(1, impact.elevation()); }
            }
            if (boardId != 0) {
                assertEquals(-1, end.elevation());
                assertFalse(board.getHex(to).containsTerrain(Terrains.ICE));
                assertTrue(game.getBoard().getHex(to).containsTerrain(Terrains.ICE));
            }
        } finally {
            Game.rulesManager = previousRules;
        }
    }

    @Test
    void highGChecksUseTheMovementRollsAndLeaveLossOfControlForTheEndPhase() throws Exception {
        var previousRules = Game.rulesManager;
        try {
            var manager = spy(new TWGameManager());
            var game = manager.getGame();
            game.initializeRulesManager(OptionsConstants.RULES_TW);
            game.addPlayer(0, new Player(0, "Blue"));
            game.setBoard(new Board(16, 16, Stream.generate(Hex::new).limit(256).toArray(Hex[]::new)));
            game.getBoard().setBoardType(BoardType.FAR_SPACE);
            game.setPhase(GamePhase.MOVEMENT);
            var unit = new MekFileParser(new File("testresources/data/mekfiles/Shilone SL-17.blk")).getEntity();
            unit.setId(1);
            unit.setOwner(game.getPlayer(0));
            unit.setPosition(new Coords(4, 14));
            unit.setFacing(0);
            unit.setDeployed(true);
            unit.getCrew().setPiloting(6, 0);
            unit.getCrew().setHits(4, 0);
            var aero = (IAero) unit;
            aero.setSI(2);
            aero.setCurrentVelocity(5);
            aero.setNextVelocity(5);
            game.addEntity(unit);
            List<Packet> packets = new ArrayList<>();
            doAnswer(call -> packets.add(call.getArgument(0, Packet.class))).when(manager).send(any(Packet.class));
            var path = new MovePath(game, unit);
            for (int i = 0; i < 9; i++) {
                path.addStep(MoveStepType.ACC);
            }
            for (int i = 0; i < 14; i++) {
                path.addStep(MoveStepType.FORWARDS);
            }
            new MovePathHandler(manager, unit, path, null).processMovement();
            assertEquals(1, aero.getSI());
            assertEquals(5, unit.getCrew().getHits());
            var lines = packets.stream().filter(p -> p.command() == PacketCommand.SENDING_REPORTS_SPECIAL)
                  .findFirst().orElseThrow().getReportList(0);
            assertEquals(List.of(9320, 9325, 9330, 9335), lines.stream().map(r -> r.messageId).toList());
            assertEquals(2, lines.stream().map(r -> r.checkId).distinct().count());
            assertTrue(lines.get(1).checkResult && lines.get(3).checkResult);
            assertTrue(lines.get(3).isValueObscured(0));
            assertTrue(lines.get(3).data(0).contains(">15<"));
            assertEquals(lines, manager.getMainPhaseReport().stream().filter(r -> r.checkId != 0).toList());
            assertTrue(game.getControlRolls().hasMoreElements());
            game.setPhase(GamePhase.END);
            assertTrue(manager.resolveControlRolls().stream().anyMatch(r -> r.messageId == 9315));
        } finally {
            Game.rulesManager = previousRules;
        }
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
