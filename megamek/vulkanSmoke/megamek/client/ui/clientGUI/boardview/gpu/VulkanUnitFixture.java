/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.List;
import java.util.Vector;
import javax.swing.JPanel;

import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.event.entity.GameEntityChangeEvent;
import megamek.common.game.Game;
import megamek.common.loaders.MekFileParser;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.UnitLocation;

/** A live board source captures both sides of one movement packet on the EDT. */
record VulkanUnitFixture(BoardScene before, BoardScene after, BoardScene.Movement movement, int id) {
    static VulkanUnitFixture capture(File input) throws Exception {
        var game = new Game();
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
        var mover = deploy(game, atlas, 1, local, from, facing);
        var friend = deploy(game, atlas, 2, local, positions.get(2), facing);
        var enemy = deploy(game, atlas, 3, opponent, positions.get(3), facing);
        int id = mover.getId();
        try (var view = new BoardClientState(game, null, null, 0, null)) {
            view.setLocalPlayer(local);
            var panel = new JPanel();
            try (var source = new GpuBoardSource(view, () -> panel)) {
                var initial = source.takeFrame().scene();
                if (initial.units().stream().noneMatch(unit -> unit.id() == enemy.getId())) {
                    throw new AssertionError("Opponent missing before concealment");
                }
                enemy.setHidden(true);
                source.refresh();
                var before = source.takeFrame().scene();
                var artwork = verify(before, mover, friend);

                mover.moved = EntityMovementType.MOVE_WALK;
                mover.setPosition(to);
                var path = new Vector<>(List.of(new UnitLocation(id, from, facing, 0, before.boardId()),
                      new UnitLocation(id, to, facing, 0, before.boardId())));
                game.fireGameEvent(new GameEntityChangeEvent(game, mover, path));
                var frame = source.takeFrame();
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
                return new VulkanUnitFixture(before, frame.scene(), moves.getFirst(), id);
            }
        }
    }

    private static Entity deploy(Game game, File file, int id, Player owner, Coords at, int facing) throws Exception {
        var unit = new MekFileParser(file).getEntity();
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
            var open = at.allAdjacent().stream().filter(coords -> {
                var hex = board.getHex(coords);
                return hex != null && hex.isClear() && !hex.hasBridge() && hex.getLevel() == floor.getLevel();
            }).toList();
            if (open.size() >= 4) {
                return List.of(at, open.getFirst(), open.get(open.size() / 2), open.getLast());
            }
        }
        throw new IllegalArgumentException("Unit check needs a level clearing near the board center");
    }

    private static BoardScene.Pixels verify(BoardScene scene, Entity mover, Entity friend) {
        var artwork = image(scene, mover);
        if (scene.units().size() != 2 || !artwork.equals(image(scene, friend))) {
            throw new AssertionError("Expected only two friendly units with the same artwork");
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
