/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Render-thread consumer of the same ordered publications and presentation history as GpuBattleView. */
final class VulkanPlayback {
    final UnitPlayback playback = new UnitPlayback();
    private final GpuPlaybackHistory history = new GpuPlaybackHistory(playback);
    private BoardSource.Frame frame;
    private BoardScene shown;
    private boolean replaced, dirty;

    BoardScene scene() { return shown; }
    String tooltip() { return frame.tooltip(); }
    boolean replaced() { return replaced; }
    boolean running() { return history.running(); }
    BoardAtmosphere.Settings atmosphere() { return frame.scenarioAtmosphere(); }

    void take(BoardSource source, double elapsed) {
        var next = source.takeFrame();
        accept(next, elapsed, source.isEditor());
        source.playbackState(next, running());
    }

    void accept(BoardSource.Frame next, double elapsed, boolean editor) {
        var scene = next.scene();
        var previous = frame == null ? null : frame.scene();
        if (previous == null && scene == null) {
            frame = next;
            replaced = false;
            return;
        }
        replaced = previous == null || scene == null || frame.boardGeneration() != next.boardGeneration()
              || previous.boardId() != scene.boardId() || previous.width() != scene.width()
              || previous.height() != scene.height();
        if (replaced) {
            playback.clear();
            history.clear();
            dirty = true;
        }
        var last = frame;
        frame = next;
        if (scene == null) {
            shown = null;
            return;
        }
        // A map republishes controls at 30 Hz. An idle board needs no new animation or pose work.
        if (!replaced && !running() && next.timeline().isEmpty() && next.reports() == last.reports()
              && scene.units() == previous.units() && scene.tiles() == previous.tiles()) {
            shown = scene;
            return;
        }
        boolean moving = running();
        history.accept(next.timeline(), scene, next.reports(), ignored -> false);
        if (editor && !replaced && scene.tiles() != previous.tiles() && next.timeline().isEmpty()) { history.skip(); }
        var live = history.live(scene);
        history.advance(replaced ? 0 : elapsed, ignored -> true);
        var presented = playback.present(live);
        dirty |= moving || running() || !next.timeline().isEmpty() || shown == null || shown.units() != presented.units();
        shown = presented;
        // The preview has no battle effects or report popups to consume these one-shot notifications.
        playback.takeCompletedAttacks();
        playback.takeDetonations();
        playback.takeBrokenTrees();
        history.takeShown();
    }

    /** Bind the current poses once per change, including the final tick of a motion and every fresh installation. */
    boolean apply(VulkanBoardRenderer board, boolean installed) {
        if (!dirty && !installed) { return true; }
        if (!board.units(shown, playback)) { return false; }
        dirty = false;
        return true;
    }
}
