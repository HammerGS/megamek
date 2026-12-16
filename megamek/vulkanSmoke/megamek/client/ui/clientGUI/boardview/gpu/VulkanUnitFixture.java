/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.List;
import java.util.Vector;
import javax.swing.JPanel;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.event.entity.GameEntityChangeEvent;
import megamek.common.game.Game;
import megamek.common.icons.Camouflage;
import megamek.common.loaders.MekFileParser;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.UnitLocation;

/** Ordered EDT publications from a real map or a game with concealment, sensor updates and a walk. */
record VulkanUnitFixture(BoardSource.Frame start, BoardSource.Frame tracked, BoardSource.Frame concealed,
      BoardSource.Frame blip, BoardSource.Frame detected, BoardSource.Frame walked, int id, VulkanClickCheck input,
      VulkanBayCheck bay) {
    VulkanUnitFixture(BoardSource.Frame map) { this(map, null, null, null, map, null, -1, null, null); }

    BoardScene initial() { return start.scene(); }
    BoardScene before() { return detected.scene(); }
    BoardScene after() { return walked.scene(); }
    BoardScene.Movement movement() { return walked == null ? null : walked.movements().getFirst(); }

    VulkanPlayback timeline() {
        var timeline = new VulkanPlayback();
        for (var frame : List.of(start, tracked, concealed, blip, detected)) {
            timeline.accept(frame, 0, false);
        }
        return timeline;
    }

    UnitMotion startWalk(VulkanPlayback timeline) {
        timeline.accept(walked, 0, false);
        var motion = timeline.playback.motions.get(id);
        if (motion == null || !motion.isMoving()) { throw new AssertionError("No walk queued"); }
        return motion;
    }

    /** The live client needs only the actors and final positions. It creates its own board source. */
    record Setup(Entity mover, Entity friend, Entity enemy, Coords to, Coords contact) {
        void sensors(Game game) {
            game.getOptions().getOption(OptionsConstants.ADVANCED_DOUBLE_BLIND).setValue(true);
            game.getOptions().getOption(OptionsConstants.ADVANCED_TAC_OPS_SENSORS).setValue(true);
            enemy.setHidden(false);
            enemy.addBeenDetectedBy(mover.getOwner());
        }

        void placeClient(Game game) {
            sensors(game);
            walk(game, enemy, contact);
            walk(game, mover, to);
        }
    }

    static Setup setup(File input, Game game) throws Exception {
        var board = GpuBoardWindow.loadPreview(input);
        game.setBoard(board);
        game.setPhase(GamePhase.MOVEMENT);
        game.getOptions().getOption(OptionsConstants.ADVANCED_HIDDEN_UNITS).setValue(true);
        var local = new Player(0, "Local");
        var opponent = new Player(1, "Opponent");
        local.setTeam(1);
        opponent.setTeam(2);
        game.addPlayer(local.getId(), local);
        game.addPlayer(opponent.getId(), opponent);

        var positions = clearing(board);
        var from = positions.get(0);
        var to = positions.get(1);
        int facing = from.direction(to);
        var atlas = new File(System.getProperty("megamek.vulkan.unitFixture"));
        var mover = deploy(game, new MekFileParser(atlas).getEntity(), 1, local, from, facing);
        var friend = deploy(game, new MekFileParser(atlas).getEntity(), 2, local, positions.get(2), facing);
        var contact = positions.get(3);
        var approach = positions.get(4);
        var enemy = deploy(game, new MekFileParser(atlas).getEntity(), 3, opponent, approach,
              approach.direction(contact));
        return new Setup(mover, friend, enemy, to, contact);
    }

    static VulkanUnitFixture capture(File input) throws Exception {
        var game = new Game();
        var actors = setup(input, game);
        var mover = actors.mover();
        var friend = actors.friend();
        var enemy = actors.enemy();
        var from = mover.getPosition();
        var to = actors.to();
        var approach = enemy.getPosition();
        var contact = actors.contact();
        var local = mover.getOwner();
        local.setCamouflage(new Camouflage("Standard Camouflage/Digital/", "Woodland.png"));
        int id = mover.getId();
        try (var view = new BoardClientState(game, null, null, 0, null)) {
            view.setLocalPlayer(local);
            var panel = new JPanel();
            try (var source = new GpuBoardSource(view, () -> panel)) {
                var initialFrame = source.takeFrame();
                var initial = initialFrame.scene();
                if (initial.units().stream().noneMatch(unit -> unit.id() == enemy.getId() && !unit.sensorContact())) {
                    throw new AssertionError("Opponent missing before concealment");
                }
                walk(game, enemy, contact);
                var tracked = source.takeFrame();
                if (tracked.movements().size() != 1 || tracked.movements().getFirst().entityId() != enemy.getId()) {
                    throw new AssertionError("Expected the identified opponent's walk before concealment");
                }
                enemy.setHidden(true);
                source.refresh();
                var hidden = source.takeFrame();
                if (hidden.scene().units().stream().anyMatch(unit -> unit.id() == enemy.getId())) {
                    throw new AssertionError("Hidden opponent is still visible");
                }

                enemy.setPosition(approach);
                actors.sensors(game);
                source.refresh();
                var blip = BoardScene.Pixels.copy(view.getRadarBlipImage());
                var spotted = source.takeFrame();
                verifyContact(spotted.scene(), enemy, blip);
                walk(game, enemy, contact);
                var detected = source.takeFrame();
                if (!detected.movements().isEmpty()) {
                    throw new AssertionError("Anonymous contact exposed its path");
                }
                var before = detected.scene();
                verifyContact(before, enemy, blip);
                var artwork = verify(before, mover, friend);

                walk(game, mover, to);
                var frame = source.takeFrame();
                verifyContact(frame.scene(), enemy, blip);
                if (!artwork.equals(verify(frame.scene(), mover, friend))) {
                    throw new AssertionError("A straight walk changed the captured unit artwork");
                }
                var moves = frame.movements();
                if (moves.size() != 1 || moves.getFirst().entityId() != id
                      || moves.getFirst().type() != EntityMovementType.MOVE_WALK
                      || !moves.getFirst().path().getFirst().coords().equals(from)
                      || !moves.getFirst().path().getLast().coords().equals(to)) {
                    throw new AssertionError("Expected a single visible walk from " + from + " to " + to);
                }
                return new VulkanUnitFixture(initialFrame, tracked, hidden, spotted, detected, frame, id,
                      new VulkanClickCheck(game, local, friend.getId()),
                      VulkanBayCheck.capture(game.getBoard(), from, to));
            }
        }
    }

    private static void walk(Game game, Entity unit, Coords to) {
        int id = unit.getId(), facing = unit.getFacing(), board = unit.getBoardId();
        var path = new Vector<>(List.of(new UnitLocation(id, unit.getPosition(), facing, 0, board),
              new UnitLocation(id, to, facing, 0, board)));
        unit.moved = EntityMovementType.MOVE_WALK;
        unit.setPosition(to);
        game.fireGameEvent(new GameEntityChangeEvent(game, unit, path));
    }

    static Entity deploy(Game game, Entity unit, int id, Player owner, Coords at, int facing) {
        unit.setId(id);
        unit.setOwner(owner);
        unit.setPosition(at);
        unit.setFacing(facing);
        unit.setSecondaryFacing(facing);
        unit.setDeployed(true);
        game.addEntity(unit, false);
        return unit;
    }

    /** Search in increasing radius and fixed hexside order. Give the two units room in both projections. */
    private static List<Coords> clearing(Board board) {
        for (var at : board.getCenter().allAtDistanceOrLess(8)) {
            var floor = board.getHex(at);
            if (floor == null || !floor.isClear() || floor.hasBridge()) { continue; }
            var open = at.allAdjacent().stream().filter(c -> clear(board, c, floor.getLevel())).toList();
            if (open.size() < 4) { continue; }
            var contact = open.getLast();
            var friend = open.get(open.size() / 2);
            for (var approach : contact.allAdjacent()) {
                if (!approach.equals(at) && !approach.equals(friend) && !approach.equals(open.getFirst())
                      && clear(board, approach, floor.getLevel())) {
                    return List.of(at, open.getFirst(), friend, contact, approach);
                }
            }
        }
        throw new IllegalArgumentException("Unit check needs a level clearing near the board center");
    }

    private static boolean clear(Board board, Coords coords, int level) {
        var hex = board.getHex(coords);
        return hex != null && hex.isClear() && !hex.hasBridge() && hex.getLevel() == level;
    }

    private static void verifyContact(BoardScene scene, Entity enemy, BoardScene.Pixels blip) {
        var unit = scene.units().stream().filter(u -> u.id() == enemy.getId()).findFirst().orElseThrow();
        var at = enemy.getPosition();
        if (!unit.sensorContact() || unit.model() != null || unit.heat() != -1 || unit.height() != 1
              || !unit.name().equals(Messages.getString("BoardView1.sensorReturn")) || !blip.equals(unit.image())
              || !unit.location().equals(new BoardScene.Waypoint(at, scene.tile(at).elevation(), 0))
              || !unit.footprint().equals(List.of(at)) || (unit.outlineRgb() & 0xffffff) != GpuMarkers.SENSOR_RGB) {
            throw new AssertionError("Expected an anonymous sensor contact at " + at);
        }
    }

    private static BoardScene.Pixels verify(BoardScene scene, Entity mover, Entity friend) {
        var artwork = image(scene, mover);
        if (scene.units().size() != 3 || !artwork.equals(image(scene, friend))) {
            throw new AssertionError("Expected two friendly units with the same artwork and one sensor contact");
        }
        return artwork;
    }

    private static BoardScene.Pixels image(BoardScene scene, Entity entity) {
        var unit = scene.units().stream().filter(u -> u.id() == entity.getId()).findFirst().orElseThrow();
        var image = unit.image();
        if (unit.sensorContact() || !unit.location().coords().equals(entity.getPosition())
              || image == null || image.width() <= 1 || image.height() <= 1) {
            throw new AssertionError("Invalid unit capture for ID " + entity.getId());
        }
        return image;
    }
}
