/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanWindow;

/** Replay EDT publications into the viewer, including a deployment and losing the board during a walk. */
final class VulkanUpdateCheck implements BoardSource {
    private final ArrayDeque<Frame> queued = new ArrayDeque<>();
    private final VulkanUnitFixture fixture;
    private final UiPreferences preferences = UiPreferences.capture();
    private Frame taken;
    private Frame waiting;
    private boolean closed;
    private int presentations;
    private boolean walking, concealed, replaced, hoverCleared;

    private VulkanUpdateCheck(VulkanUnitFixture fixture) {
        this.fixture = fixture;
        var start = fixture.start();
        var empty = start.withScene(fixture.initial().withUnits(List.of())).withTimeline(List.of());
        var dusk = weather(empty, new BoardAtmosphere.Settings(18, .6f, 0, 2, 0, -.5f,
              new BoardAtmosphere.Effects(.8f, 0, 0, 0, 0, .7f, 90)));
        var vacuum = weather(empty, VulkanAirlessCheck.VACUUM);
        var zero = weather(empty, VulkanAirlessCheck.ZERO);
        var missing = empty.withScene(null);
        var next = new Frame(fixture.initial(), List.of(), null, List.of(), "", start.centerRequest(),
              start.boardGeneration() + 1, "", start.scenarioAtmosphere());
        // Hold stable frames across preparation and first present. Never enqueue the same movement twice.
        queued.addAll(List.of(empty, empty, empty, dusk, vacuum, vacuum, vacuum, zero, zero, zero, empty, empty, empty,
              start, start.withTimeline(List.of()), start.withTimeline(List.of()),
              fixture.tracked(), fixture.concealed(), fixture.blip(), fixture.detected(), fixture.walked(),
              missing, missing, next, next));
    }

    static Frame weather(Frame frame, BoardAtmosphere.Settings sky) {
        return new Frame(frame.scene(), frame.timeline(), frame.context(), frame.globalCommands(), frame.tooltip(),
              frame.hexDetails(), frame.centerRequest(), frame.boardGeneration(), frame.actorName(), sky,
              frame.reports(), frame.status(), frame.panels(), frame.boardState());
    }

    static void verify(VulkanUnitFixture fixture, String filter, VulkanWindow window, boolean offsets) throws Exception {
        var capture = new FutureTask<>(() -> new VulkanUpdateCheck(fixture));
        SwingUtilities.invokeLater(capture);
        var source = capture.get();
        var loop = new VulkanBoardLoop(window, -1, System.nanoTime());
        loop.onPresented((view, frame) -> {
            if (view.board() == null) { return; }
            if (++source.presentations > 10000) { throw new AssertionError("Terrain publication stalled"); }
            var sky = frame.scenarioAtmosphere();
            if (!sky.equals(view.board().atmosphere())) {
                throw new AssertionError("Lighting did not follow the current publication");
            }
            if (source.waiting != null && source.waiting.scenarioAtmosphere().equals(sky)) { source.waiting = null; }
            if (source.queued.size() == 1 && source.replaced) { source.closed = true; }
            var tile = view.board().picking().scene().tiles().getFirst();
            if (tile != frame.scene().tiles().getFirst()
                  || tile.environment() != BoardScene.Environment.of(sky.pressure().isVacuum(), sky.gravity() == 0)) {
                throw new AssertionError("HUD and picking did not follow the landscape");
            }
        });
        int revisions = loop.run(filter, offsets, capture, UnitDisplayMode.DEFAULT);
        if (source.taken != null || source.queued.size() != 1 || !source.walking || !source.concealed || !source.replaced
              || !source.hoverCleared || revisions != 5) {
            throw new AssertionError("Live updates lost a publication or rebuilt unexpected terrain: " + revisions);
        }
        System.out.println("Verified live lighting, vacuum, zero gravity, deployment, playback feedback and board restoration");
    }

    @Override
    public Frame takeFrame() {
        if (taken != null) { throw new AssertionError("Skipped playback feedback"); }
        // Keep each weather setting until its first presentation even on a slow, asynchronous build.
        taken = waiting != null ? waiting : queued.size() > 1 ? queued.remove() : queued.getFirst();
        if (taken.scene() != null && taken.scene().units().isEmpty()) { waiting = taken; }
        return taken;
    }

    @Override
    public void playbackState(Frame frame, boolean busy) {
        if (frame != taken) { throw new AssertionError("Feedback for a different publication"); }
        taken = null;
        if (frame == fixture.tracked()) { walking = busy; }
        if (frame == fixture.concealed()) { concealed = walking && !busy; }
        if (frame == fixture.walked() && !busy) { throw new AssertionError("Lost local walk"); }
        if (frame.scene() == null && busy) { throw new AssertionError("Motion outlived its board"); }
        if (frame.boardGeneration() != fixture.start().boardGeneration()) { replaced = !busy; }
    }

    @Override public boolean isGameplay() { return true; }
    @Override public boolean isClosed() { return closed; }
    @Override public void close() { }
    @Override public void refresh() { throw new AssertionError(); }
    @Override public UiPreferences uiPreferences() { return preferences; }
    @Override public GpuAtmosphereControls atmosphere() { throw new AssertionError(); }
    @Override
    public void setHover(Coords coords) {
        hoverCleared |= coords == null;
        if (coords != null && fixture.initial().tile(coords) == null) { throw new AssertionError("Invalid hover"); }
    }

    @Override public void inspect(Coords coords) { throw new AssertionError(); }
}
