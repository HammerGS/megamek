/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.glfwSetWindowShouldClose;
import static org.lwjgl.glfw.GLFW.glfwWindowShouldClose;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.FutureTask;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanWindow;

/** Advance the real Swing game only after the window has presented each publication. */
final class VulkanGameCheck {
    private final VulkanUnitFixture fixture;
    private final Coords vacated;
    private Board board;
    private BoardClientState view;
    private GpuBoardSource source;
    private int presented;
    private long generation;

    private VulkanGameCheck(VulkanUnitFixture fixture) {
        this.fixture = fixture;
        vacated = fixture.movement().path().getFirst().coords();
    }

    static void verify(VulkanUnitFixture fixture, String filter, VulkanWindow window, boolean offsets) throws IOException {
        var check = new VulkanGameCheck(fixture);
        var opening = new FutureTask<>(check::open);
        var loop = new VulkanBoardLoop(window, -1, System.nanoTime());
        loop.onPresented(check::presented);
        SwingUtilities.invokeLater(opening);
        try {
            int installed = loop.run(filter, offsets, opening, UnitDisplayMode.MODELS);
            if (check.presented != 4 || installed != 2 || !check.source.isClosed() || !window.pollEvents()) {
                throw new AssertionError("Unexpected game exit after " + check.presented + " frames and "
                      + installed + " installations");
            }
            System.out.println("Verified late board, declined close, model retention on terrain revision and Swing shutdown");
        } finally {
            VulkanUiCheck.onSwing(() -> {
                if (check.source != null) { check.source.close(); }
                if (check.view != null) { check.view.close(); }
            });
        }
    }

    private GpuBoardSource open() throws IOException {
        var game = fixture.input().game();
        board = game.getBoard();
        game.receiveBoards(Map.of());
        view = new BoardClientState(game, null, null, 0, null);
        view.setLocalPlayer(game.getEntity(fixture.id()).getOwner());
        var panel = new JPanel();
        source = new GpuBoardSource(view, () -> panel);
        return source;
    }

    private void presented(VulkanBoardSession session, BoardSource.Frame frame) {
        var window = session.window();
        try {
            if (++presented == 1) {
                if (frame.scene() != null) { throw new AssertionError("Skipped the boardless game"); }
                VulkanUiCheck.onSwing(() -> {
                    view.getGame().setBoard(board);
                    source.refresh();
                });
                return;
            }
            var scene = frame.scene();
            if (scene == null || scene.units().stream().noneMatch(unit -> unit.id() == fixture.id())) {
                throw new AssertionError("Lost the deployed unit");
            }
            if (session.units().modelsDrawn() != 2) {
                throw new AssertionError("Expected two identified Atlas rigs, got " + session.units().modelsDrawn());
            }
            if (presented == 2) {
                generation = frame.boardGeneration();
                // No ClientGUI accepts this request. The game must keep running as after cancelling the exit dialog.
                glfwSetWindowShouldClose(window.handle(), true);
                return;
            }
            if (glfwWindowShouldClose(window.handle()) || source.isClosed() || frame.boardGeneration() != generation) {
                throw new AssertionError("Native close interrupted the game");
            }
            if (presented == 3) {
                VulkanUiCheck.onSwing(() -> {
                    var hex = board.getHex(vacated).duplicate();
                    hex.setLevel(hex.getLevel() + 1);
                    board.setHex(vacated.getX(), vacated.getY(), hex);
                    source.refresh();
                });
            } else {
                if (scene.tile(vacated).elevation() != fixture.after().tile(vacated).elevation() + 1) {
                    throw new AssertionError("Presented stale terrain after the edit");
                }
                VulkanUiCheck.onSwing(source::close);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
