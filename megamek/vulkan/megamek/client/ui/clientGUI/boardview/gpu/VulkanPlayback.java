/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.board.Coords;
import megamek.common.weapons.handlers.AreaEffectHelper;

/** Consumes ordered board publications and presentation history on the render thread. */
final class VulkanPlayback {
    final UnitPlayback playback = new UnitPlayback();
    final GpuPlaybackHistory history = new GpuPlaybackHistory(playback);
    private final BoardCameraFocus focus;
    private GpuHud hud;
    private GpuBoardTuning tuning;
    private VulkanUnits units;
    private BoardWaterWake wake;
    private BoardSource.Frame frame, shown;
    private BoardScene.Landscape landscape;
    /** The terrain presented, before its dressing is cleared ({@link #landscape}). */
    private BoardScene terrain;
    private GpuGroundDamage damage;
    /** Whether the installed board takes ground marks, and with them the clearing of blast areas. */
    private boolean marking;
    private GpuGroundDamage.Dressing dressing = new GpuGroundDamage.Dressing(), forecast;
    private final VulkanElevators.Terrain elevators = new VulkanElevators.Terrain();
    private final VulkanFallClock falls = new VulkanFallClock();
    private final List<BoardScene.Detonation> detonations = new ArrayList<>();
    private VulkanFalls installedFalls;
    private Map<Coords, BoardBridge.Shape> spans;
    private boolean replaced, dirty, playing;
    /** A minefield the move just laid is landing. The HUD and the camera hold as they do for a playback. */
    private boolean landing;
    private boolean pendingContacts, resetEffects, resetGround, skipped;
    private double effectSeconds;

    /** Offscreen comparisons use a fixed pose independent of client requests. */
    VulkanPlayback() { focus = null; }

    VulkanPlayback(BoardCamera camera) {
        focus = new BoardCameraFocus(camera, playback, history);
    }

    void installed(VulkanBoardSession view) {
        units = view.units();
        wake = view.assets().wake;
        installedFalls = view.board().falls();
        spans = view.board().picking().bridges();
        playback.movementSurfaces.installed(view.board().picking().surfaces()::get);
    }

    boolean collapsing() {
        var change = playback.transition();
        return change != null && !change.collapses().isEmpty();
    }

    VulkanFalls.Source fallSource() {
        return installedFalls == null || skipped || history.speed() == UnitMotion.Speed.INSTANT
              ? null : installedFalls.source(spans);
    }

    void hud(VulkanBattleHud battle) {
        hud = battle.hud;
        tuning = battle.tuning;
    }

    BoardScene scene() { return shown == null ? null : shown.scene(); }
    BoardScene.Landscape landscape() { return landscape; }

    /**
     * The terrain to prepare ahead: the one the volley under way changes, without the dressing that the area rounds
     * landing with that change clear. Rounds that land sooner, and those of a volley that changes nothing else, clear
     * the terrain shown now.
     */
    BoardScene preparingTerrain() {
        var next = playback.preparingTerrain();
        Set<Coords> incoming = damage == null ? Set.of() : damage.incoming();
        if (!incoming.isEmpty() && (next == null || !damage.incomingLast())) { next = terrain; }
        if (next == null || incoming.isEmpty() && dressing.captured(next)) {
            forecast = null;
            return null;
        }
        if (forecast == null) { forecast = dressing.forecast(); }
        return forecast.apply(next, damage, incoming);
    }

    BoardSource.Frame frame() { return frame; }
    BoardSource.Frame presented() { return shown; }
    boolean replaced() { return replaced; }
    boolean running() { return history.running(); }
    boolean busy() { return running() || playback.reviewing() || history.replaying(); }
    boolean hudBusy() { return busy() || landing; }
    BoardAtmosphere.Settings atmosphere() {
        return tuning == null ? frame.scenarioAtmosphere() : tuning.atmosphere();
    }

    void take(BoardSource source, double elapsed) {
        var next = source.takeFrame();
        accept(next, elapsed, source.isEditor(), source.userCenterSequence(), source.expectedMinefield(),
              source instanceof GpuBoardSource game ? game.dialog() : null);
        // Only the live queue owns client completion. The battle HUD consumes report popups in GpuBoardLabels.
        source.playbackState(next, running());
        if (!source.isGameplay()) { history.takeShown(); }
    }

    void accept(BoardSource.Frame next, double elapsed, boolean editor) {
        accept(next, elapsed, editor, -1, null, null);
    }

    private void accept(BoardSource.Frame next, double elapsed, boolean editor, long userCenterSequence,
          Coords expectedMinefield, GpuBoardWindow.DialogRequest dialog) {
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
            landscape = null;
            terrain = null;
            damage = null;
            dressing.clear();
            forecast = null;
            if (wake != null) { wake.clearOnNextUpdate(); }
            resetGround |= frame != null;
            playback.clear();
            history.clear();
            falls.clear();
            detonations.clear();
            installedFalls = null;
            spans = null;
            pendingContacts = false;
            resetEffects = true;
            effectSeconds = 0;
            if (focus != null) { focus.boardChanged(); }
            dirty = true;
            playing = false;
        }
        var last = frame;
        frame = next;
        if (scene == null) {
            shown = null;
            return;
        }
        if (tuning != null) {
            tuning.useScenario(next.scenarioAtmosphere(), replaced);
            playback.gravityOverride = tuning.gravityOverride();
        }
        landing = playback.minefields.landing(history.live(scene), expectedMinefield);
        // Report controls can start or cancel a review between two otherwise identical publications.
        boolean active = playing || busy();
        BoardScene.Animation instant = null;
        var speed = history.speed();
        boolean dramatic = tuning == null ? UnitSlowMotion.DRAMATIC_DEATH : tuning.dramaticDeath();
        if (replaced || active || !next.timeline().isEmpty() || next.reports() != last.reports()
              || scene.units() != previous.units() || scene.tiles() != previous.tiles()) {
            history.accept(next.timeline(), scene, next.reports(), unit -> units != null && units.hasTransports(unit));
            if (editor && !replaced && scene.tiles() != previous.tiles() && next.timeline().isEmpty()) {
                history.skip();
                falls.clear();
            }
            var live = history.live(scene);
            if (hud != null) { hud.updateState(next, hudBusy(), dialog); }
            if (focus != null && !focus.fitted()) {
                focus.update(live, next.centerRequest(), null, next.status(), userCenterSequence, landing, hud);
            }
            // A one-shot Skip returns to the selected speed inside advance().
            speed = history.speed();
            instant = speed == UnitMotion.Speed.INSTANT ? playback.lastAction() : null;
            history.advance(replaced ? 0 : elapsed * history.timeScale(dramatic),
                  state -> focus == null || focus.prepare(state, live, hud));
            scene = playback.present(live);
            pendingContacts = true;
        } else if (playback.clockRunning()) {
            // An unchanged board skips history and pose publication. Let the last fall's splash finish anyway.
            playback.advanceArrivals(elapsed, speed);
        }
        double step = 0;
        if (speed == UnitMotion.Speed.INSTANT) {
            // Completed contacts still mark the ground when their transient animation is skipped.
            skipped = true;
            falls.clear();
            resetEffects = true;
            effectSeconds = 0;
        } else if (!replaced && playback.clockRunning()) {
            // Smoke can outlive the action queue. Reviews and single steps run even while live play is paused.
            step = Math.max(0, elapsed) * speed.rate * history.timeScale(dramatic);
            effectSeconds += step * GpuArtilleryBlast.SECONDS_PER_PLAYBACK;
        }
        if (!skipped) { falls.advance(step, playback.transition(), playback.transitionProgress()); }
        if (pendingContacts) {
            var strikes = playback.takeDetonations();
            var broken = playback.takeBrokenTrees();
            if (!strikes.isEmpty()) { detonations.addAll(strikes); }
            if (!skipped && !playback.reviewing() && !history.replaying()) {
                strikes.forEach(falls::strike);
                broken.forEach(falls::broken);
            }
        }
        playing = busy();
        // The next unit's sensor ranges, plan and firing lines wait as well, like the movement a playback hides.
        if (landing) { scene = scene.duringPlayback(scene, true); }
        var presented = next.withScene(scene);
        if (hud != null) {
            hud.updateState(next, hudBusy(), dialog);
            presented = hud.state.presented(presented);
        }
        // Conditions can change without a new capture, including while playback is paused.
        terrain = falls.present(elevators.present(presented.scene(), playback.transition(), landscape));
        if (damage != null) {
            // The volley's area rounds clear their blast areas as they land, whenever their marks arrive.
            var changing = playback.preparingTerrain();
            damage.await(changing == null ? terrain : changing, marking ? playback.incomingShots() : List.of(),
                  AreaEffectHelper.fuelAirStrength(atmosphere().pressure(), false));
        }
        if (forecast != null && forecast.captured(terrain) && forecast.released(damage)) {
            dressing = forecast;
            forecast = null;
        }
        landscape = BoardScene.Landscape.of(dressing.apply(terrain, damage), atmosphere(), landscape);
        presented = presented.withScene(landscape.shown());
        // Locating a unit or hex can change only the focus request, with no new geometry or motion.
        if (focus != null) {
            focus.update(presented.scene(), next.centerRequest(), instant, presented.status(), userCenterSequence, landing,
                  hud);
        }
        dirty |= active || playing || !next.timeline().isEmpty() || shown == null
              || shown.scene().units() != presented.scene().units()
              || !shown.scene().markers().equals(presented.scene().markers())
              || !shown.scene().starShells().equals(presented.scene().starShells())
              || !shown.scene().designations().equals(presented.scene().designations())
              || shown.scene().selectedId() != presented.scene().selectedId();
        shown = presented;
    }

    /** Bind the current poses once per change, including the final tick of a motion and every fresh installation. */
    boolean apply(VulkanBoardRenderer board, boolean installed) {
        if ((dirty || installed) && !board.units(shown.scene(), playback)) { return false; }
        // A deployment can become solid while retaining the same pose and unit list.
        board.status(shown.status());
        board.units().advance((float) (effectSeconds / GpuArtilleryBlast.SECONDS_PER_PLAYBACK),
              skipped || history.speed() == UnitMotion.Speed.INSTANT, tuning);
        // A minimized or resizing window can still miss the next acquisition. Completed shots stay
        // on UnitPlayback until the renderer records the frame against installed terrain.
        var ground = board.damage();
        var combat = board.combat();
        if (resetGround) {
            board.resetDamage();
            if (combat != null) { combat.clearBoardEffects(); }
        }
        resetGround = false;
        damage = ground.ground;
        marking = ground.acceptsImpacts();
        if (effectSeconds > 0) { ground.advance((float) effectSeconds); }
        if (combat == null && pendingContacts) { playback.takeCompletedAttacks(); }
        board.falls().track(falls, atmosphere().gravity());
        if (combat != null) {
            combat.strikes = skipped || playback.reviewing() || history.replaying() ? null : falls;
            combat.impactShake = tuning != null && tuning.impactShake() && playback.clockRunning()
                  && !skipped && history.speed() != UnitMotion.Speed.INSTANT;
            if (pendingContacts || resetEffects || effectSeconds > 0) {
                combat.advance((float) effectSeconds, resetEffects, detonations, skipped, ground);
            }
        }
        detonations.clear();
        pendingContacts = false;
        resetEffects = combat == null;
        skipped = false;
        effectSeconds = 0;
        dirty = false;
        return true;
    }
}
