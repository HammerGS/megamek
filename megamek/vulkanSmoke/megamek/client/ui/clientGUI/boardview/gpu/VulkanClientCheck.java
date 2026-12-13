/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER;

import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.math.Matrix4;
import megamek.client.Client;
import megamek.client.ui.clientGUI.MegaMekGUI;
import megamek.client.ui.clientGUI.VulkanTestClientGUI;
import megamek.client.ui.panels.phaseDisplay.PhysicalDisplay;
import megamek.client.ui.util.MegaMekController;
import megamek.common.Player;
import megamek.common.enums.GamePhase;
import megamek.common.game.GameTurn;
import org.megamek.render.vulkan.VulkanWindow;

/** A local client with its real board listeners and phase actions, with no server, GL window or visible Swing UI. */
final class VulkanClientCheck {
    private VulkanTestClientGUI gui;
    private MegaMekController keys;
    private GpuBoardSource source;
    private PhysicalDisplay display;
    private int first, second, frames, step;
    private FutureTask<Object> choice;

    static void verify(File input, String device, boolean offsets) throws IOException {
        var check = new VulkanClientCheck();
        try (var window = VulkanWindow.standalone("MegaMek", VulkanMapPreview.WIDTH, VulkanMapPreview.HEIGHT, false)) {
            var loop = new VulkanBoardLoop(window, -1, System.nanoTime());
            loop.onPresented(check::presented);
            var opening = new FutureTask<>(() -> check.open(input));
            SwingUtilities.invokeLater(opening);
            int installed = loop.run(device, offsets, opening, UnitDisplayMode.MODELS);
            if (installed != 1 || check.step != 5) { throw new AssertionError("Client stopped at " + check.step); }
            System.out.println("Verified Vulkan client selection, phase command and native prompt with no Swing window");
        } finally {
            VulkanUiCheck.onSwing(check::close);
        }
    }

    private GpuBoardSource open(File input) throws Exception {
        var client = new Client("Local", "localhost", 0);
        var game = client.getGame();
        var fixture = VulkanUnitFixture.capture(input, game);
        var local = game.getEntity(fixture.id()).getOwner();
        client.setLocalPlayerNumber(local.getId());
        first = fixture.id();
        second = fixture.initial().units().stream().mapToInt(BoardScene.Unit::id)
              .filter(id -> id != first && game.getEntity(id).getOwnerId() == local.getId()).findFirst().orElseThrow();
        new MegaMekGUI().createController();
        keys = MegaMekGUI.getKeyDispatcher();
        gui = new VulkanTestClientGUI(client, keys);
        keys.clientGUI = gui;
        gui.initialize();
        game.receiveBoard(0, game.getBoard());
        client.changePhase(GamePhase.PHYSICAL);
        game.setTurnVector(List.of(new GameTurn(local.getId())));
        game.setTurnIndex(0, Player.PLAYER_NONE);
        display = (PhysicalDisplay) gui.getCurrentPanel();
        display.selectEntity(first);
        source = new GpuBoardSource(gui.getCurrentBoardState().orElseThrow(), gui::getCurrentPanel);
        return source;
    }

    private void close() {
        if (source != null) { source.close(); }
        if (gui != null) { gui.die(); }
        if (keys != null) {
            keys.stopAllRepeating();
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keys);
        }
    }

    private void presented(VulkanBoardSession session, BoardSource.Frame frame) {
        try {
            if (++frames > 120) { throw new AssertionError("Client stalled at " + step + ", actor " + frame.status().actorId()); }
            if (!frame.status().myTurn() || session.units().modelsDrawn() != 2) {
                throw new AssertionError("Expected a local turn with two identified units");
            }
            int actor = frame.status().actorId();
            if (step == 0 && frames > 2 && actor == first) {
                verifyActor(first);
                pick(session);
                step++;
            } else if (step == 1 && actor == second) {
                verifyActor(second);
                String next = PhysicalDisplay.PhysicalCommand.PHYSICAL_NEXT.getCmd();
                var action = frame.scene().commands().stream()
                      .filter(c -> c.enabled() && next.equals(c.id())).findFirst().orElseThrow();
                action.action().run();
                step++;
            } else if (step == 2 && actor == first) {
                verifyActor(first);
                choice = new FutureTask<>(() -> gui.input("Select a level", "Deployment", JOptionPane.QUESTION_MESSAGE,
                      new String[] { "Ground", "Roof" }, "Ground"));
                SwingUtilities.invokeLater(choice);
                step++;
            } else if (step == 3 && source.dialog() != null) {
                var prompt = session.ui().prompt(source, 1);
                prompt.key(GLFW_KEY_DOWN);
                prompt.key(GLFW_KEY_ENTER);
                step++;
            } else if (step == 4 && choice.isDone()) {
                if (!"Roof".equals(choice.resultNow())) {
                    throw new AssertionError("The client did not receive its answer");
                }
                verifyActor(first);
                VulkanUiCheck.onSwing(source::close);
                step++;
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void verifyActor(int id) throws IOException {
        VulkanUiCheck.onSwing(() -> {
            if (display.getCurrentEntity() != id) { throw new AssertionError("Wrong phase actor"); }
            for (var window : Window.getWindows()) {
                if (window.isShowing()) { throw new AssertionError("Unexpected window " + window.getName()); }
            }
        });
    }

    /** Use the just-presented camera to find an interior hit and queue it in logical coordinates. */
    private void pick(VulkanBoardSession session) {
        var board = session.board();
        var unit = board.scene().units().stream().filter(u -> u.id() == second).findFirst().orElseThrow();
        var at = unit.location();
        var p = BoardGeometry.center(at.coords(), at.elevation() + 1).prj(new Matrix4(board.projection()));
        var metrics = session.window().metrics();
        int w = metrics.pixelWidth(), h = metrics.pixelHeight();
        int x = (int) ((1 + p.x) * w / 2), y = (int) ((1 - p.y) * h / 2);
        if (!unit.equals(board.pickUnit(x, y, w, h))) { throw new AssertionError("Actor pick missed at " + x + "," + y); }
        session.input().click((x + .5) / metrics.ratioX(), (y + .5) / metrics.ratioY(), 0);
    }
}
