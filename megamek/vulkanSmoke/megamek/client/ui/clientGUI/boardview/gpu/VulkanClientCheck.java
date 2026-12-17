/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.GLFW_ICONIFIED;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_F;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_T;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_TAB;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.glfw.GLFW.GLFW_PLATFORM_WAYLAND;
import static org.lwjgl.glfw.GLFW.GLFW_PRESS;
import static org.lwjgl.glfw.GLFW.GLFW_RELEASE;
import static org.lwjgl.glfw.GLFW.GLFW_TRUE;
import static org.lwjgl.glfw.GLFW.glfwGetPlatform;
import static org.lwjgl.glfw.GLFW.glfwGetWindowAttrib;
import static org.lwjgl.glfw.GLFW.glfwIconifyWindow;
import static org.lwjgl.glfw.GLFW.glfwSetCharCallback;
import static org.lwjgl.glfw.GLFW.glfwSetCursorPosCallback;
import static org.lwjgl.glfw.GLFW.glfwSetMouseButtonCallback;
import static org.lwjgl.glfw.GLFW.glfwSetScrollCallback;
import static org.lwjgl.glfw.GLFW.glfwSetWindowFocusCallback;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.math.Matrix4;
import megamek.client.Client;
import megamek.client.ui.clientGUI.MegaMekGUI;
import megamek.client.ui.clientGUI.VulkanTestClientGUI;
import megamek.client.ui.panels.phaseDisplay.PhysicalDisplay;
import megamek.client.ui.util.MegaMekController;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Slider;
import megamek.client.ui.widgets.Vector2;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.GameTurn;
import megamek.common.net.packets.Packet;
import megamek.common.units.Entity;
import org.lwjgl.glfw.Callbacks;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanWindow;

/** A local client with its real board listeners and phase actions, with no server or visible Swing UI. */
final class VulkanClientCheck {
    private VulkanTestClientGUI gui;
    private MegaMekController keys;
    private PhysicalDisplay display;
    private final VulkanMovementCheck movement = new VulkanMovementCheck();
    private final VulkanDeploymentCheck deployment = new VulkanDeploymentCheck();
    private final VulkanFiringCheck firing = new VulkanFiringCheck();
    private VulkanUnitFixture.Setup actors;
    private int first, second, frames, step;
    private long modelDeadline;
    private FutureTask<Object> choice;
    private Vector2 next;
    private boolean wireframe;
    private final boolean show = Boolean.getBoolean("showWindow");

    static void verify(File input, String device, boolean offsets) throws IOException {
        var check = new VulkanClientCheck();
        var complete = new CompletableFuture<Integer>();
        var previous = GpuHost.desktopRenderer;
        if (!(previous instanceof VulkanClient)) { throw new AssertionError("Missing Vulkan desktop provider"); }
        boolean fallback = Boolean.getBoolean("checkFallback");
        GpuHost.keepSavedBounds();
        if (!fallback) {
            GpuHost.desktopRenderer = new GpuHost.DesktopRenderer() {
                @Override public void render(GpuHost.Root root) { throw new AssertionError("Unexpected desktop"); }
                @Override public void close() { }
                @Override public void play(GpuBoardWindow game) {
                    try {
                        complete.complete(check.play(game, device, offsets));
                    } catch (Throwable failure) {
                        complete.completeExceptionally(failure);
                    }
                }
            };
        }
        try {
            SwingUtilities.invokeLater(() -> {
                try {
                    check.open(input);
                    GpuBoardWindow.open(check.gui, check.gui::getCurrentPanel);
                } catch (Throwable failure) {
                    complete.completeExceptionally(failure);
                }
            });
            // A cold software Vulkan run can spend over two minutes preparing the client and map.
            complete.orTimeout(5, TimeUnit.MINUTES);
            if (fallback) {
                while (!complete.isDone()) {
                    GpuHost.post(() -> {
                        if (GpuHost.sceneListener() instanceof GpuBattleView battle && battle.frames() > 2) {
                            if (GpuHost.desktopRenderer != null || !battle.cards().isOpen()) {
                                complete.completeExceptionally(new AssertionError("Missing fallback notice or retry still armed"));
                            } else {
                                complete.complete(0);
                            }
                        }
                    });
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
                }
                complete.join();
                check.verifyActor(check.first);
                System.out.println("Verified OpenGL recovery on the same client after Vulkan startup failure");
                return;
            }
            int installed = complete.join();
            if (installed != 1 || check.step != 12) { throw new AssertionError("Client stopped at " + check.step); }
            System.out.println("Verified Vulkan host, viewport, EID to tactical, unit display, selection, stale and modal guards, "
                  + "Next, phase keys, shared HUD prompt, movement, deployment and firing");
        } finally {
            GpuHost.desktopRenderer = previous;
            VulkanUiCheck.onSwing(check::close);
        }
    }

    private int play(GpuBoardWindow game, String device, boolean offsets) throws IOException {
        try (var window = VulkanWindow.standalone("MegaMek", VulkanMapPreview.WIDTH, VulkanMapPreview.HEIGHT, false)) {
            desktopInput(window);
            var loop = new VulkanBoardLoop(window, show ? 0 : -1, System.nanoTime());
            loop.lighting(VulkanBoardPreview::lighting);
            loop.onPresented(this::presented);
            if (show) { GpuHost.beginStandaloneWindow(window.handle(), GpuHost.loadBounds()); }
            try {
                try (var gpu = window.openDevice(device);
                      var cache = new org.megamek.render.vulkan.VulkanPipelineCache(gpu, java.nio.file.Path.of("cache"))) {
                    return loop.play(game, gpu, cache, offsets, UnitDisplayMode.MODELS);
                }
            } finally {
                if (show) { GpuHost.endStandaloneWindow(); }
            }
        }
    }

    /** Exercise the lobby's callbacks from another thread, as with glfw_async on macOS. */
    private static void desktopInput(VulkanWindow window) {
        long handle = window.handle();
        Thread owner = Thread.currentThread();
        List<Integer> moves = new ArrayList<>();
        StringBuilder events = new StringBuilder();
        try (var services = new VulkanHudServices(window, null, null)) {
            Gdx.input.setInputProcessor(new InputAdapter() {
                @Override
                public boolean mouseMoved(int x, int y) {
                    if (Thread.currentThread() != owner) { throw new AssertionError("Off-thread HUD input"); }
                    moves.add(x);
                    return true;
                }

                @Override
                public boolean touchDragged(int x, int y, int pointer) {
                    if (x >= -1 || !Gdx.input.isTouched()) { throw new AssertionError("Lost off-window drag"); }
                    events.append('D');
                    return true;
                }

                @Override
                public boolean scrolled(float x, float y) {
                    if (x != .5f || y != -1) { throw new AssertionError("Unexpected wheel direction"); }
                    events.append('S');
                    return true;
                }

                @Override
                public boolean keyTyped(char c) {
                    events.append(c);
                    return true;
                }
            });
            services.desktopInput();
            try (var move = glfwSetCursorPosCallback(handle, null);
                  var button = glfwSetMouseButtonCallback(handle, null);
                  var scroll = glfwSetScrollCallback(handle, null);
                  var typed = glfwSetCharCallback(handle, null);
                  var focus = glfwSetWindowFocusCallback(handle, null)) {
                CompletableFuture.runAsync(() -> {
                    move.invoke(handle, 11, 20);
                    move.invoke(handle, 42, 20);
                }).join();
                if (!moves.isEmpty() || Gdx.input.getX() != 0) { throw new AssertionError("Input changed mid-frame"); }
                services.begin(0);
                var size = services.metrics();
                if (!moves.equals(List.of(size.pixelX(11), size.pixelX(42)))) {
                    throw new AssertionError("Lost or reordered desktop input " + moves);
                }
                button.invoke(handle, GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 0);
                CompletableFuture.runAsync(() -> {
                    move.invoke(handle, -20, 10);
                    scroll.invoke(handle, -.5, 1);
                    typed.invoke(handle, 0x1f30d);
                    focus.invoke(handle, false);
                    move.invoke(handle, 19, 10);
                }).join();
                if (!events.isEmpty() || !Gdx.input.isTouched()) { throw new AssertionError("Input changed mid-drag"); }
                services.begin(0);
                if (!"DS\uD83C\uDF0D".contentEquals(events) || Gdx.input.isTouched()
                      || !moves.equals(List.of(size.pixelX(11), size.pixelX(42), size.pixelX(19)))) {
                    throw new AssertionError("Lost drag, scroll, Unicode or focus reset " + events + " " + moves);
                }
            } finally {
                Callbacks.glfwFreeCallbacks(handle);
            }
        }
    }

    private void open(File input) throws Exception {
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
    }

    private void close() {
        if (gui != null) {
            GpuBoardWindow.closeFor(gui);
            gui.die();
        }
        if (keys != null) {
            keys.stopAllRepeating();
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keys);
        }
    }

    private void presented(VulkanBoardSession session, BoardSource.Frame frame) {
        try {
            if (step < 9 && !frame.status().myTurn()) {
                throw new AssertionError("Expected a local turn at step " + step);
            }
            // The live board can present tokens while the initial Atlas models stream in.
            // Start the display-mode sequence only once both are present, then require them on every return.
            if (frames == 0 && session.units().modelsDrawn() < 2) {
                if (modelDeadline == 0) { modelDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30); }
                if (System.nanoTime() < modelDeadline) { return; }
            }
            if (step < 9 && ++frames > 120) { throw new AssertionError("Client stalled at " + step + ", actor " + frame.status().actorId()); }
            var battle = session.input().battle();
            if (frames == 2) {
                if (session.units().modelsDrawn() != 0) { throw new AssertionError("HUD did not switch to tokens"); }
                if (!session.board().eid()) { throw new AssertionError("HUD did not enter EID"); }
                battle.tuning.setUnitDisplayMode(UnitDisplayMode.MODELS);
                key(session, GLFW_KEY_T);
                return;
            }
            if (frames == 3) {
                if (!battle.camera.tactical() || session.board().eid() || battle.tuning.wireframe()) {
                    throw new AssertionError("Tactical view did not replace EID");
                }
                verifyViewport(battle.camera, frame.scene());
                key(session, GLFW_KEY_T);
                return;
            }
            if (step < 9 && session.units().modelsDrawn() != 2) {
                throw new AssertionError("Expected two identified Atlas models on frame " + frames
                      + " at step " + step + ", got " + session.units().modelsDrawn());
            }
            if (frames == 1) {
                verifyViewport(battle.camera, frame.scene());
                battle.tuning.setUnitDisplayMode(UnitDisplayMode.ALL_MEEPLES);
                battle.tuning.setWireframe(true);
                return;
            }
            int actor = frame.status().actorId();
            if (step == 0 && actor == first) {
                verifyActor(first);
                next = nextButton(session);
                // Change actor while Next is held. Its eventual release must not advance again.
                pointer(session, (int) next.x, (int) next.y, GLFW_PRESS);
                key(session, GLFW_KEY_TAB);
                step++;
            } else if (step == 1 && actor == second) {
                pointer(session, (int) next.x, (int) next.y, GLFW_RELEASE);
                verifyActor(second);
                capture(session, "client-turn");
                next = nextButton(session);
                click(session, (int) next.x, (int) next.y);
                // A pick queued on the previous actor's frame must not undo Next.
                pick(session, second);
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
                if (show && glfwGetPlatform() != GLFW_PLATFORM_WAYLAND) {
                    var bounds = GpuHost.clientBounds();
                    if (bounds == null || bounds.width != session.window().width() || bounds.height != session.window().height()) {
                        throw new AssertionError("Game window bounds do not match the dialog owner's");
                    }
                    long handle = session.window().handle();
                    glfwIconifyWindow(handle);
                    if (glfwGetWindowAttrib(handle, GLFW_ICONIFIED) != GLFW_TRUE) {
                        throw new AssertionError("Game window did not minimize");
                    }
                }
                choice = new FutureTask<>(() -> gui.input("Select a level", "Deployment", JOptionPane.QUESTION_MESSAGE,
                      new String[] { "Ground", "Roof" }, "Ground"));
                SwingUtilities.invokeLater(choice);
                step++;
            } else if (step == 5 && GpuBoardWindow.dialogPendingFor(gui) && battle.hud.isModal()) {
                if (show && glfwGetPlatform() != GLFW_PLATFORM_WAYLAND) {
                    if (glfwGetWindowAttrib(session.window().handle(), GLFW_ICONIFIED) == GLFW_TRUE) {
                        throw new AssertionError("Game prompt did not restore its window");
                    }
                    System.out.println("Verified dialog placement and restoration from minimization");
                }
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
                if (Boolean.getBoolean("checkScale")) {
                    battle.tuning.displayRows().<Slider>findActor("tuning-render-resolution").setValue(50);
                }
                VulkanUiCheck.onSwing(() -> movement.begin(gui, first));
                step++;
            } else if (step == 9 && movement.presented(session, frame)) {
                VulkanUiCheck.onSwing(() -> deployment.begin(gui, first, GpuBoardWindow.sourceFor(gui)));
                step++;
            } else if (step == 10 && deployment.presented(session, frame)) {
                VulkanUiCheck.onSwing(() -> firing.begin(gui, actors));
                step++;
            } else if (step == 11 && firing.presented(session, frame)) {
                VulkanUiCheck.onSwing(() -> GpuBoardWindow.closeFor(gui));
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

    private void verifyViewport(BoardCamera camera, BoardScene scene) throws IOException {
        var area = camera.visibleArea(scene);
        VulkanUiCheck.onSwing(() -> {
            double[] bounds = gui.getCurrentBoardState().orElseThrow().getVisibleArea();
            if (Math.round(bounds[0] * scene.width()) != area.x || Math.round(bounds[1] * scene.height()) != area.y
                  || Math.round(bounds[2] * scene.width()) != area.x + area.width
                  || Math.round(bounds[3] * scene.height()) != area.y + area.height) {
                throw new AssertionError("Client did not follow the camera viewport");
            }
        });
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
        var button = stage.getRoot().findActor(name);
        if (button == null || button instanceof Button control && control.isDisabled()) { return null; }
        var point = button.localToStageCoordinates(new Vector2(button.getWidth() / 2, button.getHeight() / 2));
        if (point.x < 0 || point.y < 0 || point.x >= stage.getWidth() || point.y >= stage.getHeight()) { return null; }
        var hit = stage.hit(point.x, point.y, true);
        return hit != null && hit.isDescendantOf(button) ? stage.stageToScreenCoordinates(point) : null;
    }

    static void pickHex(VulkanBoardSession session, Coords destination) {
        var point = hexPoint(session, destination, true);
        if (point == null) { throw new AssertionError("Could not pick clear destination " + destination); }
        click(session, (int) point.x, (int) point.y);
    }

    /** Press and aim using the same two GLFW callbacks as the live window. The caller can hold across frames. */
    static Vector2 beginDrag(VulkanBoardSession session, Coords from, Coords to) {
        var start = hexPoint(session, from, false);
        var end = hexPoint(session, to, false);
        if (start == null || end == null) { throw new AssertionError("No exposed drag from " + from + " to " + to); }
        pointer(session, (int) start.x, (int) start.y, GLFW_PRESS);
        var metrics = session.window().metrics();
        end.set((end.x + .5f) / metrics.ratioX(), (end.y + .5f) / metrics.ratioY());
        session.input().move(end.x, end.y);
        return end;
    }

    static void endDrag(VulkanBoardSession session, Vector2 end) {
        session.input().button(end.x, end.y, Buttons.LEFT, GLFW_RELEASE, 0);
    }

    static Vector2 hexPoint(VulkanBoardSession session, Coords destination, boolean clear) {
        var board = session.board();
        if (board.scene().tile(destination) == null) { return null; }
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
            var battle = session.input().battle();
            if (x < 0 || x >= w || y < 0 || y >= h || battle != null && battle.ui.hit(x, y)) { continue; }
            var hit = board.selection(x, y, w, h);
            if (destination.equals(hit.coords()) && (!clear || hit.entityId() == Entity.NONE)) {
                return new Vector2(x, y);
            }
        }
        return null;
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
        session.input().button((x + .5) / metrics.ratioX(), (y + .5) / metrics.ratioY(), Buttons.LEFT, action, 0);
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
