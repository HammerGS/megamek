/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.GLFW_ICONIFIED;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_E;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_F;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_F10;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_T;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_TAB;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_W;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT;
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
import static org.lwjgl.glfw.GLFW.glfwSetKeyCallback;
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
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import megamek.client.Client;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.GifRecordingMode;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.MegaMekGUI;
import megamek.client.ui.clientGUI.VulkanTestClientGUI;
import megamek.client.ui.panels.phaseDisplay.PhysicalDisplay;
import megamek.client.ui.util.MegaMekController;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.InputProcessor;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Slider;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.event.player.GamePlayerChatEvent;
import megamek.common.game.GameTurn;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.packets.Packet;
import megamek.common.units.Entity;
import org.lwjgl.glfw.Callbacks;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanWindow;

/** A local client with its real board listeners and phase actions, with no server or visible Swing UI. */
final class VulkanClientCheck {
    private static final List<GamePhase> REPORTS = List.of(GamePhase.INITIATIVE_REPORT, GamePhase.MOVEMENT_REPORT,
          GamePhase.FIRING_REPORT, GamePhase.PHYSICAL_REPORT, GamePhase.END_REPORT);
    private VulkanTestClientGUI gui;
    private MegaMekController keys;
    private PhysicalDisplay display;
    private final VulkanMovementCheck movement = new VulkanMovementCheck();
    private final VulkanDeploymentCheck deployment = new VulkanDeploymentCheck();
    private final VulkanFiringCheck firing = new VulkanFiringCheck();
    private VulkanUnitFixture.Setup actors;
    private int first, second, frames, step, control, controlFrames, report;
    private long modelDeadline;
    private FutureTask<Object> choice;
    private Vector2 next, wheel;
    private Vector3 anchor;
    private Pose pose;
    private float turnRate, scrolled;
    private boolean wireframe;
    private boolean victoryReady;
    private Path gif, mul;
    private final boolean show = Boolean.getBoolean("showWindow");

    /** The board camera's view, compared between presented frames. */
    private record Pose(Vector3 focus, float azimuth, float zoom) {
        static Pose of(BoardCamera camera) { return new Pose(camera.focus.cpy(), camera.azimuth(), camera.camera.zoom); }
    }

    static void verify(File input, String device, boolean offsets) throws IOException {
        GpuHost.keepSavedBounds();
        if (Boolean.getBoolean("checkStartupFailure")) {
            startupFailure();
            return;
        }
        if (ServiceLoader.load(GpuHost.DesktopRenderer.class).stream().noneMatch(p -> p.type() == VulkanClient.class)) {
            throw new AssertionError("Missing Vulkan desktop provider");
        }
        var check = new VulkanClientCheck();
        var complete = new CompletableFuture<Integer>();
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
            int installed = complete.join();
            if (installed != 1 || check.step != 21) { throw new AssertionError("Client stopped at " + check.step); }
            System.out.println("Verified Vulkan host, viewport, EID to tactical, unit display, selection, stale and modal guards, "
                  + "Next, phase keys, shared HUD prompt, window gestures, movement, deployment, firing and battle exports");
        } finally {
            SystemFileDialog.fake(null);
            VulkanUiCheck.onSwing(check::close);
        }
    }

    /** Open the real provider with an impossible device filter. The owner must see the native error exactly once. */
    private static void startupFailure() {
        var complete = new CompletableFuture<Throwable>();
        String missing = "absent-device-for-startup-check";
        String previous = System.setProperty(GpuGraphicsCard.VULKAN_DEVICE, missing);
        try {
            GpuHost.Scene scene = new GpuHost.Scene() {
                @Override public String title() { return "Startup failure check"; }
                @Override public void closeRequested() { GpuHost.end(this); }
                @Override public void ended(Throwable failure) { complete.complete(failure); }
            };
            GpuHost.show(scene);
            Throwable failure = complete.orTimeout(1, TimeUnit.MINUTES).join();
            if (!(failure instanceof IllegalStateException) || !failure.getMessage().contains(missing)) {
                throw new AssertionError("Missing Vulkan device error", failure);
            }
            if (GpuHost.isOpen() || GpuHost.isShowing(scene) || GpuHost.hosted()
                  || GpuHost.desktop != null || GpuHost.desktopRenderer != null) {
                throw new AssertionError("Failed startup left the GPU host active");
            }
            System.out.println("Verified Vulkan startup failure reaches the scene owner and releases the window");
        } finally {
            if (previous == null) { System.clearProperty(GpuGraphicsCard.VULKAN_DEVICE); }
            else { System.setProperty(GpuGraphicsCard.VULKAN_DEVICE, previous); }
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
            services.input(new InputProcessor() {
                @Override
                public boolean mouseMoved(int x, int y) {
                    if (Thread.currentThread() != owner) { throw new AssertionError("Off-thread HUD input"); }
                    moves.add(x);
                    return true;
                }

                @Override
                public boolean touchDragged(int x, int y, int pointer) {
                    if (x >= -1 || !services.touched()) { throw new AssertionError("Lost off-window drag"); }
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
                if (!moves.isEmpty() || services.pointerX() != 0) { throw new AssertionError("Input changed mid-frame"); }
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
                if (!events.isEmpty() || !services.touched()) { throw new AssertionError("Input changed mid-drag"); }
                services.begin(0);
                if (!"DS\uD83C\uDF0D".contentEquals(events) || services.touched()
                      || !moves.equals(List.of(size.pixelX(11), size.pixelX(42), size.pixelX(19)))) {
                    throw new AssertionError("Lost drag, scroll, Unicode or focus reset " + events + " " + moves);
                }
            } finally {
                Callbacks.glfwFreeCallbacks(handle);
            }
        }
    }

    /** Invoke the board's actual callbacks on a worker. The next event poll must switch to Tactical View. */
    private static void boardInput(VulkanBoardSession session) {
        long handle = session.window().handle();
        var battle = session.input().battle();
        int before = battle.services.pointerX();
        var move = glfwSetCursorPosCallback(handle, null);
        var key = glfwSetKeyCallback(handle, null);
        try {
            CompletableFuture.runAsync(() -> {
                move.invoke(handle, before < 0 ? 12 : -12, 20);
                key.invoke(handle, GLFW_KEY_T, 0, GLFW_PRESS, 0);
                key.invoke(handle, GLFW_KEY_T, 0, GLFW_RELEASE, 0);
            }).join();
            if (before != battle.services.pointerX() || battle.camera.tactical()) {
                throw new AssertionError("Off-thread input changed the HUD or camera mid-frame");
            }
        } finally {
            glfwSetCursorPosCallback(handle, move);
            glfwSetKeyCallback(handle, key);
        }
    }

    private void open(File input) throws Exception {
        var client = new Client("Local", "localhost", 0) {
            @Override
            protected void send(Packet packet) {
                if (packet.command() == PacketCommand.PLAYER_READY && getGame().getPhase().isVictory()) {
                    victoryReady = true;
                }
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
        GUIPreferences.getInstance().setGifGameSummaryRecording(GifRecordingMode.ASK);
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
                boardInput(session);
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
            if (frames == 4) {
                key(session, GLFW_KEY_F10);
                return;
            } else if (frames == 5) {
                capture(session, "battle-menu");
                next = buttonPoint(session, "resume");
                button(session, "GpuBoard.hud.menu.game");
                return;
            } else if (frames == 6) {
                buttonPoint(session, ClientGUI.VIEW_GAME_OPTIONS);
                if (!ClientGUI.VIEW_GAME_OPTIONS.equals(battle.stage().getKeyboardFocus().getName())) {
                    throw new AssertionError("Game Options did not receive keyboard focus");
                }
                capture(session, "battle-game");
                button(session, "GpuBoard.hud.menu.display");
                return;
            } else if (frames == 7) {
                buttonPoint(session, ClientGUI.VIEW_TURN_DETAILS_OVERLAY);
                if (!next.equals(buttonPoint(session, "resume"))) {
                    throw new AssertionError("Changing the menu page moved Resume");
                }
                capture(session, "battle-display");
                key(session, GLFW_KEY_ESCAPE);
                return;
            } else if (frames == 8) {
                if (visibleButton(session, GpuGameMenu.BACK) != null
                      || !"GpuBoard.hud.menu.display".equals(battle.stage().getKeyboardFocus().getName())) {
                    throw new AssertionError("Escape did not return to Display in the main menu");
                }
                key(session, GLFW_KEY_ESCAPE);
                return;
            }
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
                // A camera key held while the prompt opens turns the camera until the prompt takes the window.
                wheel = boardPixel(session);
                pose = Pose.of(battle.camera);
                hold(session, GLFW_KEY_E, true);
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
                if (battle.camera.azimuth() == pose.azimuth()) { throw new AssertionError("A held camera key did not turn"); }
                pose = Pose.of(battle.camera);
                scroll(session, wheel, 1);
                // The dialog's backdrop must intercept a click where Next was drawn.
                click(session, (int) next.x, (int) next.y);
                step++;
            } else if (step == 6) {
                if (!pose.equals(Pose.of(battle.camera))) {
                    throw new AssertionError("The held key or the wheel moved the camera behind a pending dialog");
                }
                hold(session, GLFW_KEY_E, false);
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
                step++;
            } else if (step == 9 && controls(session)) {
                VulkanUiCheck.onSwing(() -> movement.begin(gui, first));
                step++;
            } else if (step == 10 && movement.presented(session, frame)) {
                VulkanUiCheck.onSwing(() -> deployment.begin(gui, first, GpuBoardWindow.sourceFor(gui)));
                step++;
            } else if (step == 11 && deployment.presented(session, frame)) {
                VulkanUiCheck.onSwing(() -> firing.begin(gui, actors));
                step++;
            } else if (step == 12 && firing.presented(session, frame)) {
                step++;
            } else if (step == 13) {
                // Let the firing tutorial finish before capturing the final report.
                Group toasts = battle.stage().getRoot().findActor("toast-stack");
                if (report == REPORTS.size() && !toasts.getChildren().isEmpty()) { return; }
                // The report phases draw on the board as well. One per frame, no Swing window of the client shows.
                int phase = report++;
                VulkanUiCheck.onSwing(() -> {
                    verifyHidden();
                    if (phase < REPORTS.size()) {
                        gui.getClient().changePhase(REPORTS.get(phase));
                    } else {
                        var client = gui.getClient();
                        client.getGame().end(client.getLocalPlayer().getId(), Player.TEAM_NONE);
                        client.changePhase(GamePhase.VICTORY);
                    }
                });
                if (phase == REPORTS.size()) { step++; }
            } else if (step == 14) {
                if (visibleButton(session, "results-gif") == null) { return; }
                if (battle.hud.isModal()) { throw new AssertionError("Victory blocked the board"); }
                capture(session, "battle-results");
                gif = Files.createTempFile("battle-results", ".gif");
                mul = Files.createTempFile("battle-results", ".mul");
                gif.toFile().deleteOnExit();
                mul.toFile().deleteOnExit();
                SystemFileDialog.fake((request, answer) ->
                      answer.accept(request.filter().accept(gif.toFile()) ? gif.toFile() : mul.toFile()));
                button(session, "log-close");
                step++;
            } else if (step == 15) {
                button(session, "results-gif");
                step++;
            } else if (step == 16) {
                button(session, "utility-log");
                step++;
            } else if (step == 17) {
                button(session, "results-units");
                step++;
            } else if (step == 18 && visibleButton(session, "dock-main") != null) {
                VulkanUiCheck.onSwing(VulkanClientCheck::verifyHidden);
                if (!Files.readString(mul).contains("<survivors>") || ImageIO.read(gif.toFile()) == null) {
                    throw new AssertionError("The results did not export the player's units and animated map");
                }
                VulkanUiCheck.onSwing(() -> {
                    if (victoryReady || !gui.getClient().getGame().getPhase().isVictory()) {
                        throw new AssertionError("Review or export acknowledged Victory");
                    }
                });
                capture(session, "battle-results-saved");
                step++;
            } else if (step == 19) {
                Actor announcement = battle.stage().getRoot().findActor("results-announcement");
                if (announcement.getColor().a > 0) { return; }
                capture(session, "battle-results-review");
                button(session, "dock-main");
                step++;
            } else if (step == 20) {
                VulkanUiCheck.onSwing(() -> {
                    if (!victoryReady) { throw new AssertionError("Return to Lobby did not acknowledge Victory"); }
                });
                VulkanUiCheck.onSwing(() -> GpuBoardWindow.closeFor(gui));
                step++;
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * The window's own gestures on the live board, one presented frame apart: held camera keys, the wheel over a list
     * and over the board, drags and the context menu. The pointer gestures run in the Tactical View, whose exit
     * restores the 3D camera for the turns that follow. True once all are verified.
     */
    private boolean controls(VulkanBoardSession session) throws IOException {
        var battle = session.input().battle();
        var camera = battle.camera;
        var now = Pose.of(camera);
        if (++controlFrames > 90) { throw new AssertionError("Controls stalled at " + control); }
        switch (control) {
            case 0 -> {
                // Start with the camera at rest.
                if (!now.equals(pose)) {
                    pose = now;
                    return false;
                }
                hold(session, GLFW_KEY_W, true);
            }
            case 1 -> {
                if (now.focus().epsilonEquals(pose.focus(), 1e-4f) || now.azimuth() != pose.azimuth()) {
                    throw new AssertionError("Held W did not pan");
                }
                hold(session, GLFW_KEY_W, false);
                hold(session, GLFW_KEY_E, true);
            }
            case 2 -> {
                turnRate = turned(pose, now) / battle.services.delta();
                if (!(turnRate > 0)) { throw new AssertionError("Held E did not turn"); }
                hold(session, GLFW_KEY_E, false);
                key(session, GLFW_KEY_T);
            }
            case 3 -> {
                if (!camera.tactical()) { throw new AssertionError("T did not enter the Tactical View"); }
                hold(session, GLFW_KEY_E, true);
            }
            case 4 -> {
                float rate = turned(pose, now) / battle.services.delta();
                if (Math.abs(rate - turnRate) > turnRate * .01f) {
                    throw new AssertionError("Tactical turn rate " + rate + " differs from " + turnRate);
                }
                // E stays held while the chat opens with enough lines to scroll.
                VulkanUiCheck.onSwing(this::chatLines);
                button(session, "chat-button");
            }
            case 5 -> {
                var list = chatList(battle);
                if (!battle.ui.isTextEditing() || list == null || !list.isScrollY() || list.getScrollY() == 0) {
                    return false;
                }
            }
            case 6 -> {
                if (!now.equals(pose)) { throw new AssertionError("A held key moved the camera while the chat had the keys"); }
                hold(session, GLFW_KEY_E, false);
                var list = chatList(battle);
                scrolled = list.getScrollY();
                scroll(session, Objects.requireNonNull(actorPoint(session, list), "Covered chat list"), 1);
            }
            case 7 -> {
                var list = chatList(battle);
                if (!(list.getScrollY() < scrolled) || !now.equals(pose)) {
                    throw new AssertionError("The wheel over a list must scroll only the list");
                }
                // A press on a row gives the list the wheel. Over the board the wheel still zooms, at the pointer.
                var row = Objects.requireNonNull(actorPoint(session, list), "Covered chat list");
                click(session, (int) row.x, (int) row.y);
                scrolled = list.getScrollY();
                wheel = boardPixel(session);
                var size = session.window().metrics();
                anchor = session.board().boardPoint((int) wheel.x, (int) wheel.y, size.pixelWidth(), size.pixelHeight());
                scroll(session, wheel, 1);
            }
            case 8 -> {
                var size = session.window().metrics();
                var at = anchor.cpy().prj(new Matrix4(session.board().projection()));
                float x = (1 + at.x) * size.pixelWidth() / 2, y = (1 - at.y) * size.pixelHeight() / 2;
                if (now.zoom() == pose.zoom() || chatList(battle).getScrollY() != scrolled
                      || Math.abs(x - wheel.x - .5f) > 3 || Math.abs(y - wheel.y - .5f) > 3) {
                    throw new AssertionError("The wheel over the board after a list press must zoom at the pointer, "
                          + "anchor at " + x + "," + y + " for " + wheel);
                }
                button(session, "chat-button");
            }
            case 9 -> {
                if (battle.ui.isTextEditing()) { return false; }
                // A left drag from a friendly unit past the threshold selects nothing and leaves the camera.
                var unit = unitPoint(session, second);
                drag(session, unit, Buttons.LEFT, 0);
            }
            case 10 -> {
                verifyActor(first);
                if (!now.equals(pose)) { throw new AssertionError("A left drag moved the camera"); }
                wheel = boardPixel(session);
                drag(session, wheel, Buttons.RIGHT, 0);
            }
            case 11 -> {
                if (now.focus().epsilonEquals(pose.focus(), 1e-4f) || now.azimuth() != pose.azimuth() || menuShown(battle)) {
                    throw new AssertionError("A right drag must pan and open no menu");
                }
                drag(session, wheel, Buttons.RIGHT, GLFW_MOD_SHIFT);
            }
            case 12 -> {
                if (now.azimuth() == pose.azimuth() || menuShown(battle)) {
                    throw new AssertionError("A Shift+right drag must orbit and open no menu");
                }
                var unit = unitPoint(session, second);
                mouse(session, (int) unit.x, (int) unit.y, Buttons.RIGHT, GLFW_PRESS, 0);
                mouse(session, (int) unit.x, (int) unit.y, Buttons.RIGHT, GLFW_RELEASE, 0);
            }
            case 13 -> {
                if (!menuShown(battle)) { throw new AssertionError("A right click on a unit opened no context menu"); }
                verifyActor(first);
                key(session, GLFW_KEY_ESCAPE);
            }
            case 14 -> {
                if (menuShown(battle)) { throw new AssertionError("Esc left the context menu open"); }
                key(session, GLFW_KEY_T);
            }
            default -> {
                if (camera.tactical()) { throw new AssertionError("T did not leave the Tactical View"); }
                System.out.println("Verified held camera keys at one turn rate in 3D and the Tactical View, stopped by "
                      + "a text field and a dialog; the wheel scrolls a list, zooms at the pointer after a press on it and "
                      + "not behind a dialog; left drags click nothing, right drags pan, Shift+right drags orbit, a right "
                      + "click opens the menu");
                return true;
            }
        }
        pose = now;
        control++;
        return false;
    }

    /** Signed degrees the camera turned between two poses. */
    private static float turned(Pose from, Pose to) {
        return ((to.azimuth() - from.azimuth()) % 360 + 540) % 360 - 180;
    }

    /** Enough chat lines for the chat panel's list to scroll. */
    private void chatLines() {
        var client = gui.getClient();
        for (int line = 1; line <= 24; line++) {
            client.getGame().fireGameEvent(new GamePlayerChatEvent(client, null, "Line " + line));
        }
        GpuBoardWindow.sourceFor(gui).refresh();
    }

    private static ScrollPane chatList(VulkanBattleHud battle) {
        Group panel = battle.stage().getRoot().findActor("chat-panel");
        return panel == null ? null : (ScrollPane) panel.getChildren().stream().filter(ScrollPane.class::isInstance)
              .findFirst().orElse(null);
    }

    private static boolean menuShown(VulkanBattleHud battle) {
        Actor menu = battle.stage().getRoot().findActor("context-menu-popover");
        return menu != null && menu.isVisible();
    }

    /** A pixel of open board well away from the window's centre, where a centred zoom would move the pointed ground. */
    private static Vector2 boardPixel(VulkanBoardSession session) {
        var size = session.window().metrics();
        int w = size.pixelWidth(), h = size.pixelHeight();
        for (float fy : new float[] { .35f, .65f }) {
            for (float fx : new float[] { .3f, .7f }) {
                int x = (int) (w * fx), y = (int) (h * fy);
                if (!session.input().battle().hit(x, y) && session.board().boardPoint(x, y, w, h) != null) {
                    return new Vector2(x, y);
                }
            }
        }
        throw new AssertionError("No open board away from the window's centre");
    }

    /** Press, move past the drag threshold and release, as the window's callbacks deliver one gesture. */
    private static void drag(VulkanBoardSession session, Vector2 from, int button, int mods) {
        var size = session.window().metrics();
        double x = (from.x + .5) / size.ratioX(), y = (from.y + .5) / size.ratioY();
        var input = session.input();
        input.button(x, y, button, GLFW_PRESS, mods);
        input.move(x + 40, y);
        input.button(x + 40, y, button, GLFW_RELEASE, mods);
    }

    private static void scroll(VulkanBoardSession session, Vector2 at, double vertical) {
        var size = session.window().metrics();
        session.input().scroll((at.x + .5) / size.ratioX(), (at.y + .5) / size.ratioY(), 0, vertical);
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
        var button = session.input().battle().stage().getRoot().findActor(name);
        if (button == null || button instanceof Button control && control.isDisabled()) { return null; }
        return actorPoint(session, button);
    }

    /** The screen point at the middle of an actor, or null where the stage's own hit lands elsewhere. */
    private static Vector2 actorPoint(VulkanBoardSession session, Actor actor) {
        var stage = session.input().battle().stage();
        var point = actor.localToStageCoordinates(new Vector2(actor.getWidth() / 2, actor.getHeight() / 2));
        if (point.x < 0 || point.y < 0 || point.x >= stage.getWidth() || point.y >= stage.getHeight()) { return null; }
        var hit = stage.hit(point.x, point.y, true);
        return hit != null && hit.isDescendantOf(actor) ? stage.stageToScreenCoordinates(point) : null;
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
        hold(session, key, true);
        hold(session, key, false);
    }

    private static void hold(VulkanBoardSession session, int key, boolean down) {
        session.input().key(session.window(), key, down ? GLFW_PRESS : GLFW_RELEASE, 0);
    }

    private static void pointer(VulkanBoardSession session, int x, int y, int action) {
        mouse(session, x, y, Buttons.LEFT, action, 0);
    }

    private static void mouse(VulkanBoardSession session, int x, int y, int button, int action, int mods) {
        var metrics = session.window().metrics();
        session.input().button((x + .5) / metrics.ratioX(), (y + .5) / metrics.ratioY(), button, action, mods);
    }

    /** Use the just-presented camera to find an interior hit and queue it in logical coordinates. */
    static void pick(VulkanBoardSession session, int id) {
        var point = unitPoint(session, id);
        click(session, (int) point.x, (int) point.y);
    }

    private static Vector2 unitPoint(VulkanBoardSession session, int id) {
        var board = session.board();
        var unit = board.scene().units().stream().filter(u -> u.id() == id).findFirst().orElseThrow();
        var battle = session.input().battle();
        var stage = battle.stage();
        // The model grows as the board zooms out. Aim between its displayed feet and head, then test the mesh.
        var rect = session.units().hudView(battle.camera, stage.getWidth(), battle.camera.displayScale(), false,
              GpuBoardClicks.Pick.NONE, Entity.NONE, GpuFireOrders.Snapshot.EMPTY).unitRects().get(id);
        if (rect != null) {
            for (float height : new float[] { .5f, .25f, .75f }) {
                var point = new Vector2(rect.x + rect.width / 2, rect.y + rect.height * height);
                stage.stageToScreenCoordinates(point);
                int x = (int) point.x, y = (int) point.y;
                if (!battle.hud.hit(x, y)
                      && unit.equals(board.pickUnit(x, y, stage.screenWidth(), stage.screenHeight()))) {
                    return new Vector2(x, y);
                }
            }
        }
        throw new AssertionError("No exposed unit pick for " + id);
    }
}
