/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Render-thread consumer of the same ordered publications and presentation history as GpuBattleView. */
final class VulkanPlayback {
    final UnitPlayback playback = new UnitPlayback();
    final GpuPlaybackHistory history = new GpuPlaybackHistory(playback);
    private final BoardCameraFocus focus;
    private BoardSource.Frame frame;
    private BoardScene shown;
    private boolean replaced, dirty;

    /** Offscreen comparisons use a fixed pose independent of client requests. */
    VulkanPlayback() { focus = null; }

    VulkanPlayback(BoardCamera camera) {
        focus = new BoardCameraFocus(camera, playback, history);
    }

    BoardScene scene() { return shown; }
    BoardSource.Frame frame() { return frame; }
    boolean replaced() { return replaced; }
    boolean running() { return history.running(); }
    BoardAtmosphere.Settings atmosphere() { return frame.scenarioAtmosphere(); }

    void take(BoardSource source, double elapsed) {
        var next = source.takeFrame();
        accept(next, elapsed, source.isEditor(), source.userCenterSequence());
        source.playbackState(next, running());
    }

    void accept(BoardSource.Frame next, double elapsed, boolean editor) {
        accept(next, elapsed, editor, -1);
    }

    private void accept(BoardSource.Frame next, double elapsed, boolean editor, long userCenterSequence) {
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
            if (focus != null) { focus.boardChanged(); }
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
            dirty |= previous.selectedId() != scene.selectedId();
            shown = scene;
            // Locating a unit or hex can change only the focus request, with no new geometry or motion.
            if (focus != null) {
                focus.update(shown, next.centerRequest(), null, next.status(), userCenterSequence, null);
            }
            return;
        }
        boolean moving = running();
        history.accept(next.timeline(), scene, next.reports(), ignored -> false);
        if (editor && !replaced && scene.tiles() != previous.tiles() && next.timeline().isEmpty()) { history.skip(); }
        var live = history.live(scene);
        if (focus != null && !focus.fitted()) {
            focus.update(live, next.centerRequest(), null, next.status(), userCenterSequence, null);
        }
        var instant = history.speed() == UnitMotion.Speed.INSTANT ? playback.lastAction() : null;
        history.advance(replaced ? 0 : elapsed, state -> focus == null || focus.prepare(state, live, null));
        var presented = playback.present(live);
        if (focus != null) {
            focus.update(presented, next.centerRequest(), instant, next.status(), userCenterSequence, null);
        }
        dirty |= moving || running() || !next.timeline().isEmpty() || shown == null
              || shown.units() != presented.units() || shown.selectedId() != presented.selectedId();
        shown = presented;
        // The preview has no battle effects or report popups to consume these one-shot notifications.
        playback.takeCompletedAttacks();
        playback.takeDetonations();
        playback.takeBrokenTrees();
        history.takeShown();
    }

    /** Bind the current poses once per change, including the final tick of a motion and every fresh installation. */
    boolean apply(VulkanBoardRenderer board, boolean installed) {
        if ((dirty || installed) && !board.units(shown, playback)) { return false; }
        // A deployment can become solid while retaining the same pose and unit list.
        board.status(frame.status());
        dirty = false;
        return true;
    }
}
