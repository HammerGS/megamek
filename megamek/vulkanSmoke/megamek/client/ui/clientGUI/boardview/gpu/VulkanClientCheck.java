/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_F;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_TAB;
import static org.lwjgl.glfw.GLFW.GLFW_PRESS;
import static org.lwjgl.glfw.GLFW.GLFW_RELEASE;
import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.Input;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.ui.Button;
import megamek.client.Client;
import megamek.client.ui.clientGUI.MegaMekGUI;
import megamek.client.ui.clientGUI.VulkanTestClientGUI;
import megamek.client.ui.panels.phaseDisplay.PhysicalDisplay;
import megamek.client.ui.util.MegaMekController;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.GameTurn;
import megamek.common.net.packets.Packet;
import megamek.common.units.Entity;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanWindow;

/** A local client with its real board listeners and phase actions, with no server, GL window or visible Swing UI. */
final class VulkanClientCheck {
    private VulkanTestClientGUI gui;
    private MegaMekController keys;
    private GpuBoardSource source;
    private PhysicalDisplay display;
    private final VulkanMovementCheck movement = new VulkanMovementCheck();
    private final VulkanDeploymentCheck deployment = new VulkanDeploymentCheck();
    private final VulkanFiringCheck firing = new VulkanFiringCheck();
    private VulkanUnitFixture.Setup actors;
    private int first, second, frames, step;
    private FutureTask<Object> choice;
    private Vector2 next;
    private boolean wireframe;

    static void verify(File input, String device, boolean offsets) throws IOException {
        var check = new VulkanClientCheck();
        try (var window = VulkanWindow.standalone("MegaMek", VulkanMapPreview.WIDTH, VulkanMapPreview.HEIGHT, false)) {
            var loop = new VulkanBoardLoop(window, -1, System.nanoTime());
            loop.lighting(VulkanBoardPreview::lighting);
            loop.onPresented(check::presented);
            var opening = new FutureTask<>(() -> check.open(input));
            SwingUtilities.invokeLater(opening);
            int installed = loop.run(device, offsets, opening, UnitDisplayMode.MODELS);
            if (installed != 1 || check.step != 12) { throw new AssertionError("Client stopped at " + check.step); }
            System.out.println("Verified Vulkan selection, stale and modal click guards, Next, phase keys, shared HUD prompt, movement, deployment and firing");
        } finally {
            VulkanUiCheck.onSwing(check::close);
        }
    }

    private GpuBoardSource open(File input) throws Exception {
        var client = new Client("Local", "localhost", 0) {
            @Override
            protected void send(Packet packet) {
                movement.sent(packet);
                deployment.sent(packet);
                firing.sent(packet);
            }
        };
        var game = client.getGame();
        actors = VulkanUnitFixture.setup(input, game);
        movement.destination(actors.mover().getPosition());
        actors.placeClient(game);
        var local = actors.mover().getOwner();
        client.setLocalPlayerNumber(local.getId());
        first = actors.mover().getId();
        second = actors.friend().getId();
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
            if (step < 9 && ++frames > 120) { throw new AssertionError("Client stalled at " + step + ", actor " + frame.status().actorId()); }
            if (step < 9 && (!frame.status().myTurn() || session.units().modelsDrawn() != 2)) {
                throw new AssertionError("Expected a local turn with two identified units");
            }
            int actor = frame.status().actorId();
            var battle = session.input().battle();
            if (step == 0 && frames > 2 && actor == first) {
                verifyActor(first);
                next = nextButton(session);
                // Hold Next on the original actor while an actual board pick changes the selection.
                if (!battle.stage().touchDown((int) next.x, (int) next.y, 0, Input.Buttons.LEFT)) {
                    throw new AssertionError("Next did not accept a press");
                }
                pick(session, second);
                step++;
            } else if (step == 1 && actor == second) {
                if (battle.stage().touchUp((int) next.x, (int) next.y, 0, Input.Buttons.LEFT)) {
                    throw new AssertionError("Next retained touch focus across a change of actor");
                }
                verifyActor(second);
                capture(session, "client-turn");
                next = nextButton(session);
                click(session, (int) next.x, (int) next.y);
                step++;
            } else if (step == 2 && actor == first) {
                verifyActor(first);
                wireframe = battle.tuning.wireframe();
                key(session, GLFW_KEY_F);
                key(session, GLFW_KEY_TAB);
                step++;
            } else if (step == 3 && wireframe != battle.tuning.wireframe()) {
                throw new AssertionError("Viewer shortcut in a battle");
            } else if (step == 3 && actor == second) {
                verifyActor(second);
                key(session, GLFW_KEY_TAB);
                step++;
            } else if (step == 4 && actor == first) {
                verifyActor(first);
                choice = new FutureTask<>(() -> gui.input("Select a level", "Deployment", JOptionPane.QUESTION_MESSAGE,
                      new String[] { "Ground", "Roof" }, "Ground"));
                SwingUtilities.invokeLater(choice);
                step++;
            } else if (step == 5 && source.dialog() != null && battle.hud.isModal()) {
                // The dialog's backdrop must intercept a click where Next was drawn.
                click(session, (int) next.x, (int) next.y);
                step++;
            } else if (step == 6) {
                verifyActor(first);
                capture(session, "client-prompt");
                if (!battle.hud.isModal() || choice.isDone()) { throw new AssertionError("Lost the client prompt"); }
                key(session, GLFW_KEY_DOWN);
                next = buttonPoint(session, "modal-confirm");
                pointer(session, (int) next.x, (int) next.y, GLFW_PRESS);
                step++;
            } else if (step == 7) {
                if (choice.isDone()) { throw new AssertionError("Answered before release"); }
                pointer(session, (int) next.x, (int) next.y, GLFW_RELEASE);
                step++;
            } else if (step == 8 && choice.isDone()) {
                if (!"Roof".equals(choice.resultNow())) {
                    throw new AssertionError("The client did not receive its answer");
                }
                verifyActor(first);
                VulkanUiCheck.onSwing(() -> movement.begin(gui, first));
                step++;
            } else if (step == 9 && movement.presented(session, frame)) {
                VulkanUiCheck.onSwing(() -> deployment.begin(gui, first, source));
                step++;
            } else if (step == 10 && deployment.presented(session, frame)) {
                VulkanUiCheck.onSwing(() -> firing.begin(gui, actors));
                step++;
            } else if (step == 11 && firing.presented(session, frame)) {
                VulkanUiCheck.onSwing(source::close);
                step++;
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Read back the displayed target only in this test, after the presentation blit has finished. */
    static void capture(VulkanBoardSession session, String name) throws IOException {
        session.chain().await();
        var target = session.target();
        try (var pixels = new VulkanBuffer(session.gpu(), target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var commands = session.commands();
            var cmd = commands.begin();
            target.copyTo(cmd, pixels.handle(), 0);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            commands.submit();
            commands.await();
            Path folder = Path.of("captures", session.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
            Files.createDirectories(folder);
            VulkanBoardPreview.save(pixels.mapped(), folder.resolve(name + ".png"), target.width(), target.height());
        }
    }

    private void verifyActor(int id) throws IOException {
        VulkanUiCheck.onSwing(() -> {
            if (display.getCurrentEntity() != id) { throw new AssertionError("Wrong phase actor"); }
            verifyHidden();
        });
    }

    static void verifyHidden() {
        for (Window window : Window.getWindows()) {
            if (window.isShowing()) { throw new AssertionError("Unexpected window " + window.getName()); }
        }
    }

    private static Vector2 nextButton(VulkanBoardSession session) {
        return buttonPoint(session, "forces-next", "forces-strip-next", "forces-rail-next");
    }

    static void button(VulkanBoardSession session, String... names) {
        var point = buttonPoint(session, names);
        click(session, (int) point.x, (int) point.y);
    }

    private static Vector2 buttonPoint(VulkanBoardSession session, String... names) {
        for (String name : names) {
            var point = visibleButton(session, name);
            if (point != null) { return point; }
        }
        throw new AssertionError("No reachable HUD button " + String.join(" or ", names));
    }

    /** A hidden rail and a covered chip can both have live buttons. Check the actual Stage hit before clicking. */
    static Vector2 visibleButton(VulkanBoardSession session, String name) {
        var stage = session.input().battle().stage();
        if (!(stage.getRoot().findActor(name) instanceof Button button) || button.isDisabled()) { return null; }
        var point = button.localToStageCoordinates(new Vector2(button.getWidth() / 2, button.getHeight() / 2));
        if (point.x < 0 || point.y < 0 || point.x >= stage.getWidth() || point.y >= stage.getHeight()) { return null; }
        var hit = stage.hit(point.x, point.y, true);
        return hit != null && hit.isDescendantOf(button) ? stage.stageToScreenCoordinates(point) : null;
    }

    static void pickHex(VulkanBoardSession session, Coords destination) {
        var board = session.board();
        var metrics = session.window().metrics();
        int w = metrics.pixelWidth(), h = metrics.pixelHeight();
        float elevation = board.scene().tile(destination).elevation();
        var center = BoardGeometry.center(destination, elevation);
        var projection = new Matrix4(board.projection());
        // An adjacent unit's silhouette can cover the center in an oblique view. Try interior points only.
        for (int corner = -1; corner < 6; corner++) {
            var point = center.cpy();
            if (corner >= 0) { point.lerp(BoardGeometry.corner(destination, elevation, corner), .55f); }
            point.prj(projection);
            int x = (int) ((1 + point.x) * w / 2), y = (int) ((1 - point.y) * h / 2);
            if (session.input().battle().hud.hit(x, y)) { continue; }
            var hit = board.selection(x, y, w, h);
            if (destination.equals(hit.coords()) && hit.entityId() == Entity.NONE) {
                click(session, x, y);
                return;
            }
        }
        throw new AssertionError("Could not pick clear destination " + destination);
    }

    private static void click(VulkanBoardSession session, int x, int y) {
        pointer(session, x, y, GLFW_PRESS);
        pointer(session, x, y, GLFW_RELEASE);
    }

    static void key(VulkanBoardSession session, int key) {
        session.input().key(session.window(), key, GLFW_PRESS, 0);
        session.input().key(session.window(), key, GLFW_RELEASE, 0);
    }

    private static void pointer(VulkanBoardSession session, int x, int y, int action) {
        var metrics = session.window().metrics();
        session.input().button((x + .5) / metrics.ratioX(), (y + .5) / metrics.ratioY(), Input.Buttons.LEFT, action, 0);
    }

    /** Use the just-presented camera to find an interior hit and queue it in logical coordinates. */
    static void pick(VulkanBoardSession session, int id) {
        var board = session.board();
        var unit = board.scene().units().stream().filter(u -> u.id() == id).findFirst().orElseThrow();
        var at = unit.location();
        var projection = new Matrix4(board.projection());
        var metrics = session.window().metrics();
        int w = metrics.pixelWidth(), h = metrics.pixelHeight();
        for (float height : new float[] { 1, .5f, 1.5f }) {
            var p = BoardGeometry.center(at.coords(), at.elevation() + height).prj(projection);
            int x = (int) ((1 + p.x) * w / 2), y = (int) ((1 - p.y) * h / 2);
            if (!session.input().battle().hud.hit(x, y) && unit.equals(board.pickUnit(x, y, w, h))) {
                click(session, x, y);
                return;
            }
        }
        throw new AssertionError("No exposed unit pick for " + id);
    }
}
