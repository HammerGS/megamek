/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import megamek.client.ui.clientGUI.boardview.BoardFocus;
import megamek.common.ResolvedAttack;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import megamek.logging.MMLogger;
import org.megamek.render.math.Vector3;

/** Render-thread camera decisions for each ordered board publication and its animation timeline. */
final class BoardCameraFocus {
    private static final MMLogger LOGGER = MMLogger.create(BoardCameraFocus.class);
    private final BoardCamera boardCamera;
    private final UnitPlayback playback;
    private final GpuPlaybackHistory history;
    private boolean fitted;
    private long centerSequence = -1;
    private int cameraSelection = Entity.NONE;
    private boolean cameraFollowingPlayback;
    /** A historical review may finish without handing camera control to the live turn's next unit. */
    private boolean cameraReviewing;

    BoardCameraFocus(BoardCamera boardCamera, UnitPlayback playback, GpuPlaybackHistory history) {
        this.boardCamera = boardCamera;
        this.playback = playback;
        this.history = history;
    }

    boolean fitted() { return fitted; }
    long sequence() { return centerSequence; }

    void boardChanged() {
        fitted = false;
        boardCamera.boardChanged();
    }

    /** Frame an action before its clock advances, even if a large frame reaches several queued actions. */
    boolean prepare(UnitPlayback state, BoardScene scene, GpuBoardHud ui) {
        if (!state.reviewing() && (state.movement() != null || state.attack() != null)) { boardCamera.beginPlayback(); }
        if (state.movement() != null) {
            boardCamera.frameMovement(state.movement(), playback.motions.get(state.activeEntityId()),
                  state.present(scene), playbackCameraWidth(ui));
        } else if (state.attack() != null && state.attack().shot()) {
            boardCamera.frameAttacks(state.attacks(), playbackCameraWidth(ui));
        } else {
            return true;
        }
        return !boardCamera.isFraming();
    }

    private float cameraWidth() { return boardCamera.camera.viewportWidth; }

    /**
     * Whether the unit stands on the map. Off-board artillery is placed past the map's edge, as far out as its
     * off-board distance, and framing it would fly the camera away from the board the player is aiming at.
     */
    private static boolean onMap(BoardScene scene, BoardScene.Unit unit) {
        return scene.tile(unit.location().coords()) != null;
    }

    /** Only replay framing consumes HUD clearance; all ordinary navigation uses the full viewport. */
    private float playbackCameraWidth(GpuBoardHud ui) {
        if (boardCamera.firstPerson()) { return cameraWidth(); }
        float left = ui == null ? 0 : ui.framingLeft();
        float width = ui == null ? cameraWidth() : ui.framingWidth();
        boardCamera.viewableArea(left, width);
        return width;
    }

    /**
     * Frame the presented action; selection changes during playback take effect after its final hold. {@code landing}: a
     * minefield the move just laid is still to settle ({@link BoardMinefields#landing}).
     */
    void update(BoardScene scene, BoardFocus request, BoardScene.Animation instantAction,
          GpuBattleStatus.Snapshot status, long userCenterSequence, boolean landing, GpuBoardHud ui) {
        if (!fitted) {
            boardCamera.viewableArea(0, cameraWidth());
            boardCamera.fit(scene);
            fitted = true;
            cameraSelection = scene.selectedId();
            cameraFollowingPlayback = false;
            // Start with the whole map, ignoring any earlier centering request. Later board switches
            // can follow a unit-list click, whose pending focus request must still be applied.
            centerSequence = centerSequence < 0 ? request.sequence() : 0;
        }
        if (boardCamera.firstPerson()) {
            // Consume automatic requests during free flight so leaving it restores the user's tactical view.
            centerSequence = request.sequence();
            cameraSelection = scene.selectedId();
            cameraFollowingPlayback = false;
            cameraReviewing = false;
            return;
        }
        boolean asked = centerSequence != request.sequence() && request.sequence() == userCenterSequence;
        if (status != null && status.phase().isDeployment()) {
            // Deployment leaves the camera where the player puts it: units appearing, turns passing and selections
            // the phase display makes never move it, only the player's own locate, select and Center Here requests.
            centerSequence = request.sequence();
            cameraSelection = scene.selectedId();
            cameraFollowingPlayback = false;
            cameraReviewing = false;
            boardCamera.clearPlaybackFrame();
            if (asked) {
                var unit = request.entityId() == Entity.NONE ? null : scene.units().stream()
                      .filter(listed -> listed.id() == request.entityId()).findFirst().orElse(null);
                boardCamera.viewableArea(0, cameraWidth());
                if (unit != null && onMap(scene, unit)) {
                    boardCamera.frameSelection(unit, cameraWidth(), true);
                } else if (request.coords() != null && scene.tile(request.coords()) != null) {
                    boardCamera.frameLocation(BoardGeometry.center(request.coords(),
                          scene.tile(request.coords()).elevation()), cameraWidth());
                }
            }
            return;
        }
        boolean instant = instantAction != null || history.speed() == UnitMotion.Speed.INSTANT;
        if (!history.running() && !playback.reviewing()) {
            if (centerSequence != request.sequence() && request.entityId() != Entity.NONE) {
                // A deliberate locate request takes precedence over returning to the earlier view.
                boardCamera.discardPlaybackReturn();
            } else if (boardCamera.endPlayback(!instant)
                  || instantAction != null && boardCamera.returnAfterPlayback()) {
                cameraReviewing = false;
                cameraSelection = scene.selectedId();
                centerSequence = request.sequence();
                cameraFollowingPlayback = false;
                return;
            }
        }
        if (cameraReviewing && !playback.reviewing() && !asked) {
            // Keep the event's framing when a report replay finishes. Later explicit requests still work.
            cameraReviewing = false;
            cameraSelection = scene.selectedId();
            centerSequence = request.sequence();
            cameraFollowingPlayback = false;
            boardCamera.clearPlaybackFrame();
            if (!playback.busy()) { return; }
        }
        cameraReviewing = playback.reviewing();
        boolean firing = playback.attack() != null && playback.attack().shot();
        var boarding = playback.attachment();
        // Getting on or off a carrier plays where its move was just framed: that framing finishes undisturbed.
        if (!instant && !firing && playback.movement() == null && boarding == null) { boardCamera.clearPlaybackFrame(); }
        // Keep the last idle selection until the entire playback, including its completion hold, ends; a reviewed
        // attack is framed as a live one.
        if (playback.busy() || playback.reviewing()) {
            // A structure coming down, an elevator moving, a strike, a bombardment or an explosion leaves the camera
            // where the player has it: no framing, and nothing to fly back to.
            if (playback.transition() != null || playback.detonation() != null) {
                cameraFollowingPlayback = false;
                return;
            }
            if (boarding != null && (boardCamera.isFraming() || boardCamera.shows(BoardGeometry.center(
                  boarding.event.before().location().coords(), boarding.event.before().location().elevation()),
                  playbackCameraWidth(ui)))) {
                cameraFollowingPlayback = false;
                return;
            }
            if (!playback.reviewing()) { boardCamera.beginPlayback(); }
            if (playback.movement() != null) {
                // The complete route is already framed. Do not chase the unit or recenter it on arrival.
                cameraFollowingPlayback = false;
                // The client asks to centre each move's start; do not replay that request after arrival.
                if (request.entityId() == Entity.NONE
                      && playback.movement().path().getFirst().coords().equals(request.coords())) {
                    centerSequence = request.sequence();
                }
                boardCamera.frameMovement(playback.movement(), playback.motions.get(playback.activeEntityId()),
                      scene, playbackCameraWidth(ui));
                return;
            }
            cameraFollowingPlayback = true;
            if (firing) {
                boardCamera.frameAttacks(playback.attacks(), playbackCameraWidth(ui));
                return;
            }
            var active = scene.units().stream().filter(unit -> unit.id() == playback.activeEntityId())
                  .findFirst().orElse(null);
            if (active != null && onMap(scene, active)) {
                playbackCameraWidth(ui);
                var motion = playback.motions.get(active.id());
                Vector3 position = motion != null && motion.isMoving() ? motion.surfacePosition(scene).cpy()
                      : BoardGeometry.center(active.location().coords(), active.location().elevation());
                playback.placeDisplacement(active, position);
                if (!boardCamera.focus.epsilonEquals(position, .001f)) {
                    boardCamera.center(position);
                }
            }
            return;
        }
        if (!instant && landing) {
            // A minefield lands where the move just ended: the next unit's framing waits for it, about a second. So
            // does a unit the player picks meanwhile; the HUD's own move to the next unit counts as one of those.
            return;
        }
        boolean requested = centerSequence != request.sequence();
        boolean changedSelection = cameraSelection != scene.selectedId()
              || cameraFollowingPlayback && instantAction == null;
        var selection = !asked && changedSelection && scene.selectedId() != Entity.NONE
              ? scene.units().stream().filter(unit -> unit.id() == scene.selectedId()).findFirst().orElse(null) : null;
        if (selection == null && requested && request.entityId() != Entity.NONE) {
            selection = scene.units().stream().filter(unit -> unit.id() == request.entityId()).findFirst().orElse(null);
        }
        Coords center = selection == null && requested && request.entityId() == Entity.NONE ? request.coords() : null;
        centerSequence = request.sequence();
        cameraSelection = scene.selectedId();
        cameraFollowingPlayback = false;
        if (selection != null && !onMap(scene, selection)) {
            // Off-board artillery taking its turn: the player aims at the map, so the camera stays on it.
            LOGGER.debug("[SelectionCamera] {} is off the map, the camera stays", selection.name());
        } else if (selection != null) {
            boardCamera.viewableArea(0, cameraWidth());
            boardCamera.frameSelection(selection, cameraWidth(), asked);
        } else if (instantAction instanceof BoardScene.Combat combat && combat.result().kind() == ResolvedAttack.Kind.SHOT) {
            boardCamera.frameAttacks(List.of(new UnitAttack(combat)), playbackCameraWidth(ui));
        } else if (instantAction instanceof BoardScene.Detonation) {
            // As when it plays: the camera stays.
            boardCamera.viewableArea(0, cameraWidth());
        } else if (instantAction != null) {
            scene.units().stream().filter(unit -> unit.id() == instantAction.entityId()).findFirst()
                  .filter(unit -> onMap(scene, unit))
                  .ifPresent(unit -> boardCamera.frameSelection(unit, playbackCameraWidth(ui)));
        } else if (center != null && scene.tile(center) != null) {
            boardCamera.viewableArea(0, cameraWidth());
            boardCamera.frameLocation(BoardGeometry.center(center, scene.tile(center).elevation()), cameraWidth());
        } else {
            // Rebase the orbit pivot without moving the displayed board when replay control ends.
            boardCamera.viewableArea(0, cameraWidth());
        }
        if (instant) {
            // Replace any old transition with the final requested view before snapping it, never visiting each event.
            if (boardCamera.isFraming()) { boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS); }
            boardCamera.clearPlaybackFrame();
        }
    }
}
