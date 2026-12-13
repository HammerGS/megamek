/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;

import megamek.client.event.BoardViewEvent;
import megamek.client.event.BoardViewListenerAdapter;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.Game;
import megamek.common.game.GameTurn;

/** Feed the actual rendered pick back through Swing. The fixture game is only accessed on the EDT. */
final class VulkanClickCheck {
    private final Game game;
    private final Player local;
    private final int actor;
    private final List<Integer> selected = new ArrayList<>();
    private BoardClientState view;
    private GpuBoardSource source;
    private BoardSource.Frame idle, turn;
    private Deployment deployment;

    record Deployment(GpuBattleStatus.Snapshot preview, GpuBattleStatus.Snapshot placed) { }

    VulkanClickCheck(Game game, Player local, int actor) {
        this.game = game;
        this.local = local;
        this.actor = actor;
    }

    Game game() {
        GpuBoardSource.requireSwingThread();
        return game;
    }

    private void open() {
        game.setPhase(GamePhase.PHYSICAL);
        try {
            view = new BoardClientState(game, null, null, 0, null);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        view.setLocalPlayer(local);
        view.addBoardViewListener(new BoardViewListenerAdapter() {
            @Override
            public void unitSelected(BoardViewEvent event) { selected.add(event.getEntityId()); }
        });
        var panel = new JPanel();
        source = new GpuBoardSource(view, () -> panel);
        idle = source.takeFrame();
        // A stand-alone fixture has no ClientGUI phase display. Supply a local turn to the real status capture.
        var status = new GpuBattleStatus().capture(game, local, new GameTurn(local.getId()), actor,
              source::visible, source::identified, unit -> GpuHudState.unit(idle.status(), unit.getId()).icon());
        turn = new BoardSource.Frame(idle.scene(), idle.timeline(), idle.context(), idle.globalCommands(),
              idle.tooltip(), idle.centerRequest(), idle.boardGeneration(), idle.actorName(), idle.scenarioAtmosphere(),
              idle.reports(), status, idle.panels());
    }

    Deployment verify(VulkanUiCheck frames, BoardCamera camera, VulkanPlayback timeline, int sample, int id,
          Path prompt) throws IOException {
        var session = frames.view();
        int w = session.target().width(), h = session.target().height();
        var unit = session.board().pickUnit(sample % w, sample / w, w, h);
        if (unit == null || unit.id() != id) { throw new AssertionError("Lost the settled unit pick"); }
        var ray = VulkanCamera.ray(camera, sample % w, sample / w, w, h);
        var hover = session.board().selection(sample % w, sample / w, w, h);
        if (hover.entityId() != id || !unit.location().coords().equals(hover.coords())
              || !Float.isNaN(hover.pointedZ())) {
            throw new AssertionError("Unit hover inherited the floor underneath " + hover);
        }
        try {
            VulkanUiCheck.onSwing(this::open);
            var state = new GpuHudState(timeline.history);
            var clicks = new GpuBoardClicks(source, state);
            clicks.update(idle, false);
            int focus = state.focus();
            new VulkanPromptCheck(frames, source).verify(prompt, () -> {
                if (!VulkanInput.route(source, clicks, idle, session.board(), unit, 0, ray) || state.focus() != focus) {
                    throw new AssertionError("Prompt leaked a unit pick");
                }
            });
            VulkanInput.route(source, clicks, idle, session.board(), unit, 0, ray);
            if (state.focus() != id || idle.status().myTurn()) { throw new AssertionError("Missing local focus"); }
            clicks.update(turn, false);
            frames.glow(turn, state, true, prompt.resolveSibling(prompt.getFileName().toString()
                  .replace("-prompt.png", "-actor.png")));
            clicks.update(turn, true);
            VulkanInput.route(source, clicks, turn, session.board(), unit, 0, ray);
            clicks.update(turn, false);
            VulkanUiCheck.onSwing(() -> {
                if (!selected.isEmpty()) { throw new AssertionError("Sent a selection before the click " + selected); }
            });
            VulkanInput.route(source, clicks, turn, session.board(), unit, 0, ray);
            VulkanUiCheck.onSwing(() -> {
                if (!selected.equals(List.of(id))) {
                    throw new AssertionError("Expected one board selection " + selected);
                }
            });
            deploymentFocus();
            VulkanUiCheck.onSwing(() -> capturePlacement(id));
            System.out.printf("Verified unit %d focus, playback lock and Swing selection from a Vulkan pick%n", id);
            return deployment;
        } finally {
            VulkanUiCheck.onSwing(() -> {
                if (source != null) { source.close(); }
                if (view != null) { view.close(); }
            });
        }
    }

    /** Capture the same unit's deployment status before and after it acquires a hex. */
    private void capturePlacement(int id) {
        var unit = game.getEntity(id);
        var position = unit.getPosition();
        boolean deployed = unit.isDeployed();
        GpuBattleStatus.Snapshot preview;
        try {
            unit.setDeployed(false);
            unit.setPosition(null);
            source.refresh();
            preview = source.takeFrame().status();
        } finally {
            unit.setPosition(position);
            unit.setDeployed(deployed);
            source.refresh();
        }
        deployment = new Deployment(preview, source.takeFrame().status());
    }

    private void deploymentFocus() throws IOException {
        VulkanUiCheck.onSwing(() -> {
            game.setPhase(GamePhase.DEPLOYMENT);
            source.refresh();
        });
        var camera = VulkanMapPreview.camera(idle.scene(), null, 1);
        var timeline = new VulkanPlayback(camera);
        timeline.take(source, 0);
        camera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
        var initial = camera.focus.cpy();
        var scene = timeline.scene();
        var automatic = new Coords(scene.width() / 4, scene.height() / 2);
        var requested = new Coords(3 * scene.width() / 4, scene.height() / 2);

        VulkanUiCheck.onSwing(() -> {
            view.centerOnHex(automatic);
            source.refresh();
        });
        timeline.take(source, 0);
        camera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
        if (!timeline.frame().status().phase().isDeployment()
              || !automatic.equals(timeline.frame().centerRequest().coords())) {
            throw new AssertionError("Missing automatic deployment request");
        }
        if (!camera.focus.epsilonEquals(initial, .001f)) {
            throw new AssertionError("Automatic deployment centering moved the camera");
        }

        source.centerOnHex(requested);
        VulkanUiCheck.onSwing(() -> { });
        timeline.take(source, 0);
        camera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
        var target = BoardGeometry.center(requested, scene.tile(requested).elevation());
        if (!camera.focus.epsilonEquals(target, .001f)) {
            throw new AssertionError("Player's deployment request did not center " + requested);
        }

        camera.pan(24, 0);
        var panned = camera.focus.cpy();
        timeline.take(source, 0);
        camera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
        if (panned.epsilonEquals(target, .001f) || !camera.focus.epsilonEquals(panned, .001f)) {
            throw new AssertionError("An old deployment request overrode a manual pan");
        }
    }
}
