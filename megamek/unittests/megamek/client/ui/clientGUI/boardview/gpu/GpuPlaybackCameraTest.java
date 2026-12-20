/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.client.ui.clientGUI.boardview.BoardFocus;
import megamek.common.NuclearDetonation;
import megamek.common.ResolvedAttack;
import megamek.common.board.Coords;
import megamek.common.units.EntityMovementType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class GpuPlaybackCameraTest {
    private static final BoardFocus INITIAL_CENTER = new BoardFocus(1, new Coords(0, 0));

    @BeforeAll
    static void loadMathNatives() {
        GdxNativesLoader.load();
    }

    @Test
    void internalBlastsKickAtContactEvenAfterALightHit() {
        var shooter = UnitPlaybackFixture.unit(1, 1);
        var target = UnitPlaybackFixture.unit(2, 2);
        var board = new BoardCamera();
        board.resize(1920, 1080);
        board.center(BoardGeometry.center(target.location().coords(), 0));
        board.update();
        var effects = new GpuAttackEffects();
        var hit = impact(target, true, 5).event;
        var death = UnitPlaybackFixture.attack(target, target, ResolvedAttack.Kind.DEATH, true);
        for (var event : List.of(hit, death)) {
            boolean cored = event == death;
            var blast = cored ? ResolvedAttack.InternalBlast.CORE : new ResolvedAttack.InternalBlast(false, 60);
            var marked = new BoardScene.Combat(event.result().withInternalBlast(blast), event.attacker(), target, target.location());
            var playback = new UnitPlayback();
            playback.accept(cored ? List.of(hit, marked) : List.of(marked), UnitPlaybackFixture.scene(shooter, target), ignored -> false);
            playback.advance(0, UnitMotion.Speed.NORMAL);
            double contact = playback.attack().contactSeconds / UnitMotion.Speed.NORMAL.rate;
            playback.advance(contact - .01, UnitMotion.Speed.NORMAL);
            effects.update(playback.attacks(), null, Map.of());
            assertFalse(effects.shake(board.camera));
            playback.advance(.011, UnitMotion.Speed.NORMAL);
            assertTrue(effects.shake(board.camera));
            board.camera.update();
            playback.advance(.33, UnitMotion.Speed.NORMAL);
            assertFalse(effects.shake(board.camera));
        }
        for (var event : List.of(death.result(), death.result().withCrewLoss(true))) {
            effects.update(new UnitAttack(new BoardScene.Combat(event, target, target, target.location())), null, Map.of());
            assertFalse(effects.shake(board.camera));
        }
    }

    @Test
    void onlyHeavyVisibleContactsShiftTheSceneAndNeverAccumulate() {
        var board = new BoardCamera();
        board.resize(1920, 1080);
        var target = UnitPlaybackFixture.unit(2, 2);
        var center = BoardGeometry.center(target.location().coords(), 0);
        var effects = new GpuAttackEffects();
        var camera = board.camera;
        for (boolean perspective : List.of(false, true)) {
            board.setIsometric(perspective);
            board.setPerspective(perspective);
            board.center(center);
            board.update();
            float[] original = camera.combined.val.clone();
            float[] inverse = camera.invProjectionView.val.clone();
            var eye = camera.position.cpy();
            var contact = impact(target, true, 30);
            for (var ignored : List.of(impact(target, false, 40), impact(target, true, 9),
                  impact(UnitPlaybackFixture.unit(3, 300), true, 40))) {
                effects.update(ignored, null, Map.of());
                assertFalse(effects.shake(camera));
            }
            effects.update(contact, null, Map.of());
            contact.seconds -= .001f;
            assertFalse(effects.shake(camera));
            contact.seconds = contact.contactSeconds;
            var at = camera.project(center.cpy(), 0, 0, 1920, 1080);
            assertTrue(effects.shake(camera));
            float pixels = at.dst(camera.project(center.cpy(), 0, 0, 1920, 1080));
            assertTrue(pixels > 1 && pixels <= 9);
            var shifted = camera.combined.val.clone();
            camera.update();
            effects.update(List.of(contact, impact(target, true, 20)), null, Map.of());
            assertTrue(effects.shake(camera));
            assertArrayEquals(shifted, camera.combined.val);
            camera.update();
            assertArrayEquals(original, camera.combined.val);
            assertArrayEquals(inverse, camera.invProjectionView.val);
            assertEquals(eye, camera.position);
            effects.update(contact, null, Map.of());
            contact.seconds += ImpactShake.MAX_SECONDS;
            assertFalse(effects.shake(camera));
        }
    }

    @Test
    void kickScalesThroughArtilleryAndScheduledBlastsAndWaitsForIgnition() {
        var board = new BoardCamera();
        board.resize(1920, 1080);
        var camera = board.camera;
        var target = UnitPlaybackFixture.unit(2, 2);
        var center = BoardGeometry.center(target.location().coords(), 0);
        board.center(center);
        board.update();
        var effects = new GpuAttackEffects();
        float last = 0;
        var at = camera.project(center.cpy(), 0, 0, 1920, 1080);
        for (int damage : new int[] { 10, 20, 25, 100, 100000 }) {
            if (damage <= 20) {
                effects.update(impact(target, true, damage), null, Map.of());
            } else {
                effects.update(List.of(), null, Map.of());
                effects.detonate(new NuclearDetonation(new UUID(7, damage), 0,
                      target.location().coords(), 0, damage, 10, 0, 0));
            }
            assertTrue(effects.shake(camera));
            float pixels = at.dst(camera.project(center.cpy(), 0, 0, 1920, 1080));
            assertTrue(pixels > last && pixels <= 9);
            camera.update();
            last = pixels;
            effects.advance(1);
            effects.clearArtilleryBlasts();
        }
        var blasts = new GpuArtilleryBlast();
        var shell = new ResolvedAttack.Shot("", Set.of(), true, false, 1, 0, true).withDamagePerHit(25);
        blasts.detonate(center, shell.withDamagePerHit(0), null, 1);
        assertEquals(ImpactShake.NONE, blasts.shake(camera));
        blasts.detonate(center, shell, null, 2);
        assertTrue(blasts.shake(camera).strength() > 0);
        blasts.advance(1);
        assertEquals(ImpactShake.NONE, blasts.shake(camera));
        var fuel = new ResolvedAttack.Shot("", Set.of("M_FAE"), true, false, 1, 0, true).withDamagePerHit(25);
        blasts.detonate(center, fuel, null, 3);
        assertEquals(ImpactShake.NONE, blasts.shake(camera));
        blasts.advance(GpuArtilleryBlast.FUEL_AIR_IGNITION_SECONDS);
        assertTrue(blasts.shake(camera).strength() > 0);
    }

    private static UnitAttack impact(BoardScene.Unit target, boolean hit, int damage) {
        var source = UnitPlaybackFixture.unit(1, 1);
        var combat = UnitPlaybackFixture.attack(source, target, ResolvedAttack.Kind.SHOT, hit);
        var result = combat.result().withImpacts(List.of(new ResolvedAttack.Impact("*", false, damage)));
        var attack = new UnitAttack(new BoardScene.Combat(result, source, target, target.location()));
        attack.seconds = attack.contactSeconds;
        return attack;
    }

    @Test
    void returnsToTheOriginalViewAfterTheEntireMoveAndFiringQueueIncludingAPausedHold() throws Exception {
        var selected = UnitPlaybackFixture.unit(1, 0);
        var move = movement(2, 7, 9);
        var target = UnitPlaybackFixture.unit(3, 11);
        var shot = UnitPlaybackFixture.attack(move.unit(), target, ResolvedAttack.Kind.SHOT, true);
        for (boolean isometric : List.of(false, true)) {
            var view = view(isometric);
            try {
                assertTrue(view.boardCamera.returnAfterPlayback(), "Camera return starts enabled");
                view.updateCameraFocus(scene(selected.id(), selected, UnitPlaybackFixture.unit(2, 7), target), INITIAL_CENTER);
                view.boardCamera.camera.zoom = .25f;
                view.boardCamera.center(BoardGeometry.center(selected.location().coords(), 0));
                var origin = view.boardCamera.focus.cpy();
                var eye = view.boardCamera.camera.position.cpy();
                var direction = view.boardCamera.camera.direction.cpy();
                float zoom = view.boardCamera.camera.zoom;
                var latest = scene(target.id(), selected, move.unit(), target);
                var playback = playback(view);
                playback.accept(List.of(move, shot), latest, ignored -> false);
                playback.advance(0, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                var routeView = view.boardCamera.focus.cpy();
                assertFalse(origin.epsilonEquals(routeView, .001f));
                var motion = playback.motions.get(move.entityId());
                playback.advance(motion.remainingSeconds() / UnitMotion.Speed.NORMAL.rate, UnitMotion.Speed.NORMAL);
                focus(view, playback, latest);
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                assertEquals(routeView, view.boardCamera.focus, "No return during the first action's hold");
                playback.advance(UnitPlayback.COMPLETION_HOLD_SECONDS, UnitMotion.Speed.NORMAL,
                      state -> view.preparePlaybackCamera(state, latest));
                focus(view, playback, latest);
                assertEquals(shot, playback.attack().event);
                assertEquals(routeView, view.boardCamera.focus, "The next action starts from the preceding action's view");
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                var firingView = view.boardCamera.focus.cpy();
                playback.advance(playback.attack().duration / UnitMotion.Speed.NORMAL.rate, UnitMotion.Speed.NORMAL);
                focus(view, playback, latest);
                playback.togglePaused();
                playback.advance(10, UnitMotion.Speed.NORMAL);
                focus(view, playback, latest);
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                assertEquals(firingView, view.boardCamera.focus, "Pausing the final hold must not return early");
                playback.togglePaused();
                playback.advance(UnitPlayback.COMPLETION_HOLD_SECONDS, UnitMotion.Speed.NORMAL);
                assertFalse(playback.busy());
                focus(view, playback, latest);
                assertTrue(view.boardCamera.isFraming(), "The return is eased, not a snap");
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS / 2);
                assertFalse(origin.epsilonEquals(view.boardCamera.focus, .001f));
                focus(view, playback, latest);
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS / 2);
                assertTrue(origin.epsilonEquals(view.boardCamera.focus, .001f));
                assertTrue(eye.epsilonEquals(view.boardCamera.camera.position, .001f));
                assertTrue(direction.epsilonEquals(view.boardCamera.camera.direction, .001f));
                assertEquals(zoom, view.boardCamera.camera.zoom, .0001f);
                focus(view, playback, latest);
                assertFalse(view.boardCamera.isFraming(), "The changed live selection cannot undo the return next frame");
            } finally {
                view.dispose();
            }
        }
    }

    @Test
    void instantPlaybackKeepsTheOriginalViewAndSkippingAnActiveMoveReturnsToIt() throws Exception {
        var move = movement(2, 7, 9);
        for (boolean startMovement : List.of(false, true)) {
            var view = view(true);
            try {
                var latest = scene(move.entityId(), move.unit());
                view.updateCameraFocus(latest, INITIAL_CENTER);
                view.boardCamera.camera.zoom = .25f;
                view.boardCamera.center(BoardGeometry.center(new Coords(0, 0), 0));
                var origin = view.boardCamera.focus.cpy();
                float zoom = view.boardCamera.camera.zoom;
                var playback = playback(view);
                playback.accept(List.of(move), latest, ignored -> false);
                if (startMovement) {
                    playback.advance(0, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
                    view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS / 2);
                    assertFalse(origin.epsilonEquals(view.boardCamera.focus, .001f));
                }
                instant(view);
                var last = playback.lastAction();
                playback.advance(0, UnitMotion.Speed.INSTANT);
                view.updateCameraFocus(latest, INITIAL_CENTER, last);
                assertFalse(view.boardCamera.isFraming());
                assertTrue(origin.epsilonEquals(view.boardCamera.focus, .001f));
                assertEquals(zoom, view.boardCamera.camera.zoom);
            } finally {
                view.dispose();
            }
        }
    }

    @Test
    void disablingCameraReturnDuringPlaybackDiscardsTheSavedView() throws Exception {
        var move = movement(2, 7, 9);
        var view = view(true);
        try {
            var latest = scene(move.entityId(), move.unit());
            view.updateCameraFocus(latest, INITIAL_CENTER);
            view.boardCamera.camera.zoom = .25f;
            view.boardCamera.center(BoardGeometry.center(new Coords(0, 0), 0));
            var playback = playback(view);
            playback.accept(List.of(move), latest, ignored -> false);
            playback.advance(0, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
            focus(view, playback, latest);
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            var framed = view.boardCamera.focus.cpy();
            view.boardCamera.setReturnAfterPlayback(false);
            playback.finish();
            focus(view, playback, latest);
            assertFalse(view.boardCamera.isFraming());
            assertEquals(framed, view.boardCamera.focus);
            view.boardCamera.setReturnAfterPlayback(true);
            focus(view, playback, latest);
            assertEquals(framed, view.boardCamera.focus, "Re-enabling must not restore an obsolete view");
        } finally {
            view.dispose();
        }
    }

    @Test
    void initialFitIgnoresOldLegacy2DCenterRequestsButNewRequestsStillWork() {
        var unit = UnitPlaybackFixture.unit(1, 0);
        var view = view(true);
        try {
            BoardScene scene = scene(unit.id(), unit);
            view.updateCameraFocus(scene, INITIAL_CENTER);
            for (var tile : scene.tiles()) {
                for (int corner = 0; corner < 6; corner++) {
                    var point = view.boardCamera.camera.project(BoardGeometry.corner(tile.coords(), tile.elevation(), corner),
                          0, 0, 800, 600);
                    assertTrue(point.x > 0 && point.x < 800 && point.y > 0 && point.y < 600,
                          "The initial view must fit the map even if the Legacy 2D board had centered a unit");
                }
            }
            view.updateCameraFocus(scene, new BoardFocus(2, unit.location().coords()));
            assertTrue(view.boardCamera.isFraming());
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            assertFocus(view, 0);
        } finally {
            view.dispose();
        }
    }

    @Test
    void unitNavigationUsesTheSameTransitionBeforeAndDuringAnActingTurnWithoutRepeatClickSnaps() {
        var first = UnitPlaybackFixture.unit(1, 0);
        var next = UnitPlaybackFixture.unit(3, 11);
        for (boolean actingTurn : List.of(false, true)) {
            var view = view(true);
            try {
                view.updateCameraFocus(scene(actingTurn ? first.id() : -1, first, next), INITIAL_CENTER);
                view.boardCamera.center(BoardGeometry.center(first.location().coords(), 0));
                var before = view.boardCamera.focus.cpy();
                var latest = scene(actingTurn ? next.id() : -1, first, next);
                view.updateCameraFocus(latest, new BoardFocus(2, next.location().coords(), next.id()));
                assertEquals(before, view.boardCamera.focus, "Sidebar navigation must never teleport, even without an acting unit");
                assertTrue(view.boardCamera.isFraming());
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS / 4);
                var halfway = view.boardCamera.focus.cpy();
                view.updateCameraFocus(latest, new BoardFocus(3, next.location().coords(), next.id()));
                assertEquals(halfway, view.boardCamera.focus, "A repeated click must not snap an unfinished transition");
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS * .75f);
                assertFalse(view.boardCamera.isFraming(), "Repeated clicks must not restart the animation deadline");
                var settled = view.boardCamera.focus.cpy();
                view.updateCameraFocus(latest, new BoardFocus(4, next.location().coords(), next.id()));
                assertFalse(view.boardCamera.isFraming());
                assertTrue(settled.epsilonEquals(view.boardCamera.focus, .001f));
                BoardCameraFramingTest.assertVisible(view.boardCamera, 800, next);

                view.boardCamera.pan(300, 300);
                var panned = view.boardCamera.focus.cpy();
                view.updateCameraFocus(latest, new BoardFocus(5, next.location().coords(), next.id()));
                assertEquals(panned, view.boardCamera.focus);
                assertTrue(view.boardCamera.isFraming(), "Clicking after manual panning must still navigate to the unit");
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                assertTrue(settled.epsilonEquals(view.boardCamera.focus, .001f));
            } finally {
                view.dispose();
            }
        }
    }

    @Test
    void unitIdentityDeterminesFramingInAStackedHexAndMissingUnitsAreNotInferredFromCoordinates() {
        var ground = UnitPlaybackFixture.unit(1, 2);
        var raised = new BoardScene.Unit(2, -1, "Raised unit", new BoardScene.Waypoint(ground.location().coords(), 8, 0),
              null, false, null, 5, true);
        var view = view(true);
        try {
            var scene = scene(-1, ground, raised);
            view.updateCameraFocus(scene, INITIAL_CENTER);
            view.updateCameraFocus(scene, new BoardFocus(2, raised.location().coords(), raised.id()));
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            assertEquals(8 * BoardGeometry.LEVEL, view.boardCamera.focus.z, .001f);
            BoardCameraFramingTest.assertVisible(view.boardCamera, 800, raised);
            var settled = view.boardCamera.focus.cpy();
            view.updateCameraFocus(scene, new BoardFocus(3, ground.location().coords(), 999));
            assertEquals(settled, view.boardCamera.focus);
            assertFalse(view.boardCamera.isFraming());
            view.updateCameraFocus(scene(999, ground, raised),
                  new BoardFocus(4, ground.location().coords(), ground.id()));
            assertTrue(view.boardCamera.isFraming(), "An actor absent from this board must not swallow valid navigation");
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            assertEquals(0, view.boardCamera.focus.z, .001f);
        } finally {
            view.dispose();
        }
    }

    @Test
    void unitNavigationDuringMovementWaitsForPlaybackEvenAtTheMovesStartingHex() throws Exception {
        var move = movement(1, 0, 2);
        var other = new BoardScene.Unit(2, -1, "Other unit", new BoardScene.Waypoint(new Coords(0, 0), 3, 0),
              null, false, null, 2, true);
        var view = view(true);
        try {
            var playback = playback(view);
            view.updateCameraFocus(scene(-1, UnitPlaybackFixture.unit(1, 0), other), INITIAL_CENTER);
            var latest = scene(-1, move.unit(), other);
            playback.accept(List.of(move), latest, ignored -> false);
            playback.advance(0, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            var duringMove = view.boardCamera.focus.cpy();
            var request = new BoardFocus(2, other.location().coords(), other.id());
            view.updateCameraFocus(playback.present(latest), request);
            assertEquals(duringMove, view.boardCamera.focus, "Navigation cannot interrupt movement playback");
            playback.finish();
            view.updateCameraFocus(latest, request);
            assertTrue(view.boardCamera.isFraming(), "An explicit unit request is not a legacy move-start auto-center");
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            assertEquals(3 * BoardGeometry.LEVEL, view.boardCamera.focus.z, .001f);
        } finally {
            view.dispose();
        }
    }

    @Test
    void instantSelectionSnapsAndSwitchingSpeedFinishesAnExistingTransition() throws Exception {
        var first = UnitPlaybackFixture.unit(1, 0);
        var next = UnitPlaybackFixture.unit(3, 11);
        for (boolean alreadyAnimating : List.of(false, true)) {
            var view = view(false);
            try {
                view.updateCameraFocus(scene(first.id(), first, next), INITIAL_CENTER);
                view.boardCamera.center(BoardGeometry.center(first.location().coords(), 0));
                var latest = scene(next.id(), first, next);
                if (alreadyAnimating) {
                    view.updateCameraFocus(latest, INITIAL_CENTER);
                    view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS / 4);
                    assertTrue(view.boardCamera.isFraming());
                }
                instant(view);
                view.updateCameraFocus(latest, INITIAL_CENTER);
                assertFalse(view.boardCamera.isFraming());
                BoardCameraFramingTest.assertVisible(view.boardCamera, 800, next);
                var settled = view.boardCamera.focus.cpy();
                view.updateCameraFocus(latest, INITIAL_CENTER);
                assertEquals(settled, view.boardCamera.focus);
            } finally {
                view.dispose();
            }
        }
    }

    @Test
    void instantQueueUsesOnlyTheFinalActionOrNewSelection() throws Exception {
        var selected = UnitPlaybackFixture.unit(1, 0);
        var move = movement(2, 4, 7);
        var target = UnitPlaybackFixture.unit(3, 11);
        var shot = UnitPlaybackFixture.attack(move.unit(), target, ResolvedAttack.Kind.SHOT, true);
        for (boolean selectTarget : List.of(false, true)) {
            var view = view(true);
            view.boardCamera.setReturnAfterPlayback(false);
            var expected = new BoardCamera();
            try {
                var initial = scene(selected.id(), selected, move.unit(), target);
                view.updateCameraFocus(initial, INITIAL_CENTER);
                var before = view.boardCamera.focus.cpy();
                expected.resize(800, 600);
                expected.setIsometric(true);
                expected.camera.zoom = view.boardCamera.camera.zoom;
                expected.center(before);
                var latest = scene(selectTarget ? target.id() : selected.id(), selected, move.unit(), target);
                var playback = playback(view);
                playback.accept(List.of(move, shot, new BoardScene.SceneUpdate(latest)), latest, ignored -> false);
                instant(view);
                var last = playback.lastAction();
                assertEquals(shot, last);
                playback.advance(0, UnitMotion.Speed.INSTANT, state -> {
                    throw new AssertionError("Instant playback must not frame each queued action");
                });
                assertEquals(before, view.boardCamera.focus);
                view.updateCameraFocus(playback.present(latest), INITIAL_CENTER, last);
                if (selectTarget) {
                    expected.frameSelection(target, 800);
                } else {
                    expected.frameAttacks(List.of(new UnitAttack(shot)), 800);
                }
                expected.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                assertFalse(playback.busy());
                assertFalse(view.boardCamera.isFraming());
                assertTrue(expected.focus.epsilonEquals(view.boardCamera.focus, .001f));
                assertEquals(expected.camera.zoom, view.boardCamera.camera.zoom, .001f);
                assertEquals(expected.azimuth(), view.boardCamera.azimuth(), .001f);
                var settled = view.boardCamera.focus.cpy();
                view.updateCameraFocus(latest, INITIAL_CENTER);
                assertEquals(settled, view.boardCamera.focus, "Idle frames must not return to the old selection afterward");
            } finally {
                view.dispose();
            }
        }
    }

    @Test
    void switchingToInstantDuringMoveFramingSettlesAtTheFinalQueuedArrival() throws Exception {
        var first = movement(1, 0, 5);
        var last = movement(2, 7, 11);
        var view = view(false);
        view.boardCamera.setReturnAfterPlayback(false);
        try {
            var initial = scene(1, UnitPlaybackFixture.unit(1, 0), UnitPlaybackFixture.unit(2, 7));
            view.updateCameraFocus(initial, INITIAL_CENTER);
            var latest = scene(1, first.unit(), last.unit());
            var playback = playback(view);
            playback.accept(List.of(first, last), latest, ignored -> false);
            playback.advance(0, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
            view.updateCameraFocus(playback.present(latest), INITIAL_CENTER);
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS / 4);
            instant(view);
            var finalAction = playback.lastAction();
            playback.advance(0, UnitMotion.Speed.INSTANT);
            var request = new BoardFocus(2, last.path().getFirst().coords());
            view.updateCameraFocus(playback.present(latest), request, finalAction);
            assertFalse(view.boardCamera.isFraming());
            BoardCameraFramingTest.assertVisible(view.boardCamera, 800, last.unit());
            var settled = view.boardCamera.focus.cpy();
            view.updateCameraFocus(latest, request);
            assertEquals(settled, view.boardCamera.focus, "A legacy move-start request must not undo the final arrival view");
        } finally {
            view.dispose();
        }
    }

    /** Skip to results (J5): the playback history runs at Instant until the playback has drained. */
    private static void instant(GpuBattleView view) throws ReflectiveOperationException {
        var field = GpuBattleView.class.getDeclaredField("history");
        field.setAccessible(true);
        ((GpuPlaybackHistory) field.get(view)).skip();
    }

    @Test
    void legacy2DMovementAutoCenterIsConsumedWithoutReframingAVisibleRouteOnArrival() throws Exception {
        var move = movement(1, 0, 2);
        var view = view(false);
        try {
            var playback = playback(view);
            view.updateCameraFocus(scene(1, UnitPlaybackFixture.unit(1, 0)), INITIAL_CENTER);
            view.boardCamera.pan(-30, 10);
            var before = view.boardCamera.focus.cpy();
            var latest = scene(1, move.unit());
            var autoCenter = new BoardFocus(2, move.path().getFirst().coords());
            playback.accept(List.of(move), latest, ignored -> false);
            playback.advance(0, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
            view.updateCameraFocus(playback.present(latest), autoCenter);
            assertFalse(view.boardCamera.isFraming());
            assertEquals(before, view.boardCamera.focus);
            playback.advance(playback.motions.get(1).remainingSeconds() / UnitMotion.Speed.NORMAL.rate
                  + UnitPlayback.COMPLETION_HOLD_SECONDS, UnitMotion.Speed.NORMAL);
            view.updateCameraFocus(playback.present(latest), autoCenter);
            assertFalse(playback.busy());
            assertFalse(view.boardCamera.isFraming());
            assertEquals(before, view.boardCamera.focus, "The legacy start request must not cause an arrival snap");
        } finally {
            view.dispose();
        }
    }

    @Test
    void framesEachQueuedRouteBeforeTravelAndKeepsTheCameraStillDuringTravelAndHolds() throws Exception {
        var first = movement(1, 0, 2);
        var enemy = movement(2, 7, 9);
        var next = UnitPlaybackFixture.unit(3, 11);
        for (boolean isometric : List.of(false, true)) {
            for (var speed : List.of(UnitMotion.Speed.HALF, UnitMotion.Speed.NORMAL, UnitMotion.Speed.DOUBLE,
                  UnitMotion.Speed.QUADRUPLE)) {
                var view = view(isometric);
                view.boardCamera.setReturnAfterPlayback(false);
                try {
                    var playback = playback(view);
                    var initial = scene(1, UnitPlaybackFixture.unit(1, 0), UnitPlaybackFixture.unit(2, 7), next);
                    view.updateCameraFocus(initial, INITIAL_CENTER);
                    view.boardCamera.center(BoardGeometry.center(first.path().getFirst().coords(), 0));
                    var latest = scene(next.id(), first.unit(), enemy.unit(), next);
                    playback.accept(List.of(first, enemy), latest, ignored -> false);
                    playback.advance(0, speed, state -> view.preparePlaybackCamera(state, latest));
                    focus(view, playback, latest);
                    view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                    var firstFrame = view.boardCamera.focus.cpy();

                    var motion = playback.motions.get(1);
                    playback.advance(motion.remainingSeconds() / (2 * speed.rate), speed);
                    focus(view, playback, latest);
                    assertEquals(firstFrame, view.boardCamera.focus, "A framed route must not chase the moving unit");
                    playback.advance(motion.remainingSeconds() / speed.rate, speed);
                    focus(view, playback, latest);
                    assertEquals(firstFrame, view.boardCamera.focus);
                    playback.advance(UnitPlayback.COMPLETION_HOLD_SECONDS - .001, speed);
                    focus(view, playback, latest);
                    assertEquals(firstFrame, view.boardCamera.focus);

                    playback.advance(.001, speed, state -> view.preparePlaybackCamera(state, latest));
                    focus(view, playback, latest);
                    assertEquals(enemy.entityId(), playback.activeEntityId(), "The enemy action takes focus before the live selection");
                    motion = playback.motions.get(enemy.entityId());
                    assertEquals(BoardGeometry.center(enemy.path().getFirst().coords(), 0), motion.position());
                    assertTrue(view.boardCamera.isFraming());
                    playback.advance(10, speed, state -> view.preparePlaybackCamera(state, latest));
                    assertEquals(BoardGeometry.center(enemy.path().getFirst().coords(), 0), motion.position(),
                          "Even a large fast frame must wait for the route to be visible");
                    view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                    var enemyFrame = view.boardCamera.focus.cpy();
                    playback.advance(motion.remainingSeconds() / speed.rate, speed);
                    focus(view, playback, latest);
                    assertEquals(enemyFrame, view.boardCamera.focus);
                    playback.advance(UnitPlayback.COMPLETION_HOLD_SECONDS - .001, speed);
                    focus(view, playback, latest);
                    assertEquals(enemyFrame, view.boardCamera.focus);
                    playback.advance(.001, speed);
                    focus(view, playback, latest);
                    assertFalse(playback.busy());
                    view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                    BoardCameraFramingTest.assertVisible(view.boardCamera, 800, next);

                    view.boardCamera.pan(40, 20);
                    var panned = view.boardCamera.focus.cpy();
                    focus(view, playback, latest);
                    assertEquals(panned, view.boardCamera.focus, "Finishing playback must not lock the idle camera to selection");
                } finally {
                    view.dispose();
                }
            }
        }
    }

    @Test
    void aUnitGettingIntoItsCarrierAfterTheCarriersMoveKeepsThatMovesFrame() throws Exception {
        var drive = movement(1, 0, 2);
        var rider = UnitPlaybackFixture.unit(2, 2);
        var embark = new BoardScene.AttachmentChange(0, rider, null, drive.unit(), BoardScene.Release.EMBARK,
              rider.location());
        var view = view(false);
        view.boardCamera.setReturnAfterPlayback(false);
        try {
            var playback = playback(view);
            var latest = scene(1, drive.unit());
            view.updateCameraFocus(scene(1, UnitPlaybackFixture.unit(1, 0), rider), INITIAL_CENTER);
            playback.accept(List.of(drive, embark), latest, ignored -> false);
            playback.advance(0, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
            focus(view, playback, latest);
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            var moveFrame = view.boardCamera.focus.cpy();

            for (int frame = 0; frame < 600 && playback.attachment() == null; frame++) {
                playback.advance(1 / 60d, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
                focus(view, playback, latest);
                view.boardCamera.advance(1 / 60f);
            }
            assertNotNull(playback.attachment(), "The rider gets in right after the carrier's move");
            focus(view, playback, latest);
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            assertEquals(moveFrame, view.boardCamera.focus, "Getting in must not move the camera again");
        } finally {
            view.dispose();
        }
    }

    @Test
    void firingKeepsBothParticipantsInFrameThroughAPausedHoldThenUsesTheLatestSelection() throws Exception {
        var attacker = UnitPlaybackFixture.unit(2, 7);
        var target = UnitPlaybackFixture.unit(1, 0);
        var next = UnitPlaybackFixture.unit(3, 11);
        var shot = UnitPlaybackFixture.attack(attacker, target, ResolvedAttack.Kind.SHOT, true);
        for (boolean isometric : List.of(false, true)) {
            var view = view(isometric);
            view.boardCamera.setReturnAfterPlayback(false);
            try {
                var playback = playback(view);
                var initial = scene(target.id(), target, attacker, next);
                view.updateCameraFocus(initial, INITIAL_CENTER);
                playback.accept(List.of(shot), initial, ignored -> false);
                playback.advance(0, UnitMotion.Speed.NORMAL);
                focus(view, playback, initial);
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                BoardCameraFramingTest.assertVisible(view.boardCamera, 800, attacker);
                BoardCameraFramingTest.assertVisible(view.boardCamera, 800, target);
                var framed = view.boardCamera.focus.cpy();
                playback.advance(playback.attack().duration / UnitMotion.Speed.NORMAL.rate, UnitMotion.Speed.NORMAL);
                var latest = scene(next.id(), target, attacker, next);
                focus(view, playback, latest);
                assertEquals(framed, view.boardCamera.focus);
                playback.togglePaused();
                playback.advance(10, UnitMotion.Speed.NORMAL);
                focus(view, playback, latest);
                assertEquals(UnitPlayback.COMPLETION_HOLD_SECONDS, playback.holdSeconds(), 1e-6);
                assertEquals(framed, view.boardCamera.focus);
                playback.togglePaused();
                playback.advance(UnitPlayback.COMPLETION_HOLD_SECONDS / 2, UnitMotion.Speed.NORMAL);
                focus(view, playback, latest);
                assertEquals(framed, view.boardCamera.focus);
                // Another selection during the hold supersedes the earlier one, even with a stale center request.
                latest = scene(target.id(), target, attacker, next);
                playback.advance(UnitPlayback.COMPLETION_HOLD_SECONDS / 2, UnitMotion.Speed.NORMAL);
                view.updateCameraFocus(playback.present(latest), new BoardFocus(2, next.location().coords()));
                assertFalse(playback.busy());
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                BoardCameraFramingTest.assertVisible(view.boardCamera, 800, target);
            } finally {
                view.dispose();
            }
        }
    }

    @Test
    void historicalAttackReviewKeepsItsFrameAfterCompletionUntilALaterLocateRequest() throws Exception {
        var attacker = UnitPlaybackFixture.unit(2, 2);
        var target = UnitPlaybackFixture.unit(1, 0);
        var next = UnitPlaybackFixture.unit(3, 11);
        var shot = UnitPlaybackFixture.attack(attacker, target, ResolvedAttack.Kind.SHOT, true);
        for (boolean isometric : List.of(false, true)) {
            var view = view(isometric);
            try {
                var playback = playback(view);
                var initial = scene(target.id(), target, attacker, next);
                view.updateCameraFocus(initial, INITIAL_CENTER);
                view.boardCamera.camera.zoom = .5f;
                view.boardCamera.center(BoardGeometry.center(target.location().coords(), 0));
                playback.review(shot);
                playback.advance(0, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, initial));
                focus(view, playback, initial);
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                assertTrue(playback.reviewing());
                BoardCameraFramingTest.assertVisible(view.boardCamera, 800, attacker);
                BoardCameraFramingTest.assertVisible(view.boardCamera, 800, target);
                var framed = view.boardCamera.focus.cpy();
                var eye = view.boardCamera.camera.position.cpy();
                var direction = view.boardCamera.camera.direction.cpy();
                float zoom = view.boardCamera.camera.zoom;
                var nextScreen = view.boardCamera.camera.project(BoardGeometry.center(next.location().coords(), 0),
                      0, 0, 800, 600);
                assertTrue(nextScreen.x < 0 || nextScreen.x > 800 || nextScreen.y < 0 || nextScreen.y > 600,
                      "The next live selection must require a different frame, so keeping the review is observable");

                var latest = scene(next.id(), target, attacker, next);
                focus(view, playback, latest);
                playback.advance(playback.attack().duration / UnitMotion.Speed.NORMAL.rate, UnitMotion.Speed.NORMAL,
                      state -> view.preparePlaybackCamera(state, latest));
                assertFalse(playback.reviewing());
                assertFalse(playback.busy());
                for (int idleFrame = 0; idleFrame < 3; idleFrame++) {
                    focus(view, playback, latest);
                    assertFalse(view.boardCamera.isFraming(), "A completed historical review must not locate the live selection");
                    view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                    assertEquals(framed, view.boardCamera.focus);
                    assertEquals(eye, view.boardCamera.camera.position);
                    assertEquals(direction, view.boardCamera.camera.direction);
                    assertEquals(zoom, view.boardCamera.camera.zoom);
                }

                view.updateCameraFocus(latest, new BoardFocus(2, next.location().coords(), next.id()));
                assertTrue(view.boardCamera.isFraming(), "A later explicit locate request still takes camera control");
                assertEquals(framed, view.boardCamera.focus, "Explicit navigation retains its normal transition");
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                assertFalse(view.boardCamera.isFraming());
                assertFalse(framed.epsilonEquals(view.boardCamera.focus, .001f));
                BoardCameraFramingTest.assertVisible(view.boardCamera, 800, next);
            } finally {
                view.dispose();
            }
        }
    }

    @Test
    void skippingMovementDoesNotStartAnotherCameraMoveWhenSelectionHasNotChanged() throws Exception {
        var selected = UnitPlaybackFixture.unit(1, 0);
        var enemy = movement(2, 7, 9);
        for (Consumer<UnitPlayback> skip : List.<Consumer<UnitPlayback>>of(
              playback -> playback.advance(0, UnitMotion.Speed.INSTANT), UnitPlayback::finish)) {
            var view = view(true);
            view.boardCamera.setReturnAfterPlayback(false);
            try {
                var playback = playback(view);
                var latest = scene(selected.id(), selected, enemy.unit());
                view.updateCameraFocus(latest, INITIAL_CENTER);
                playback.accept(List.of(enemy), latest, ignored -> false);
                playback.advance(.1, UnitMotion.Speed.NORMAL);
                focus(view, playback, latest);
                view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
                var framed = view.boardCamera.focus.cpy();
                skip.accept(playback);
                focus(view, playback, latest);
                assertFalse(view.boardCamera.isFraming());
                assertEquals(framed, view.boardCamera.focus);
            } finally {
                view.dispose();
            }
        }
    }

    @Test
    void explicitLocateCentersAnAlreadyVisibleUnitWithoutFollowingTheActingUnit() {
        var source = mock(GpuBoardSource.class);
        var view = new GpuBattleView(source);
        var acting = UnitPlaybackFixture.unit(1, 5);
        var target = UnitPlaybackFixture.unit(2, 7);
        view.boardCamera.resize(800, 600);
        view.boardCamera.setIsometric(false);
        try {
            var scene = scene(acting.id(), acting, target);
            view.updateCameraFocus(scene, INITIAL_CENTER);
            view.boardCamera.center(BoardGeometry.center(acting.location().coords(), 0));
            BoardCameraFramingTest.assertVisible(view.boardCamera, 800, target);
            var request = new BoardFocus(2, target.location().coords(), target.id());
            when(source.userCenterSequence()).thenReturn(request.sequence());
            view.updateCameraFocus(scene, request);
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            view.updateCameraFocus(scene, request);
            assertFocus(view, 7);
        } finally {
            view.dispose();
        }
    }

    @Test
    void idleSelectionChangesAnimateOnceAndExplicitCenterRequestsStillTakeControl() {
        var first = UnitPlaybackFixture.unit(1, 0);
        var next = UnitPlaybackFixture.unit(3, 11);
        var view = view(false);
        try {
            view.updateCameraFocus(scene(first.id(), first, next), INITIAL_CENTER);
            view.boardCamera.center(BoardGeometry.center(first.location().coords(), 0));
            var before = view.boardCamera.focus.cpy();
            var latest = scene(next.id(), first, next);
            view.updateCameraFocus(latest, INITIAL_CENTER);
            assertEquals(before, view.boardCamera.focus, "Selection must not snap");
            assertTrue(view.boardCamera.isFraming());
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS / 2);
            view.updateCameraFocus(latest, INITIAL_CENTER);
            assertTrue(view.boardCamera.isFraming(), "Unchanged snapshots must not cancel the selection transition");
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS / 2);
            assertFalse(view.boardCamera.isFraming());
            BoardCameraFramingTest.assertVisible(view.boardCamera, 800, next);
            var request = new BoardFocus(2, new Coords(0, 5));
            view.updateCameraFocus(latest, request);
            var navigating = view.boardCamera.focus.cpy();
            assertTrue(view.boardCamera.isFraming());
            view.updateCameraFocus(latest, new BoardFocus(3, request.coords()));
            assertEquals(navigating, view.boardCamera.focus);
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            assertFocus(view, 5);
            view.updateCameraFocus(scene(-1, first, next), new BoardFocus(3, request.coords()));
            assertFocus(view, 5);
            view.updateCameraFocus(scene(99, first, next), new BoardFocus(3, request.coords()));
            assertFocus(view, 5);
        } finally {
            view.dispose();
        }
    }

    /**
     * Confirming a move that lays a mine selects and centres the next unit before the server's reveal arrives: the
     * camera waits for the minefield, then frames that unit.
     */
    @Test
    void theNextUnitsFramingWaitsForAMineTheMoveJustLaid() {
        var layer = UnitPlaybackFixture.unit(1, 0);
        var next = UnitPlaybackFixture.unit(3, 11);
        var source = mock(GpuBoardSource.class);
        var view = new GpuBattleView(source);
        view.boardCamera.resize(800, 600);
        try {
            view.updateCameraFocus(scene(layer.id(), layer, next), INITIAL_CENTER);
            view.boardCamera.center(BoardGeometry.center(layer.location().coords(), 0));
            var before = view.boardCamera.focus.cpy();
            when(source.expectedMinefield()).thenReturn(layer.location().coords());
            var request = new BoardFocus(2, next.location().coords(), next.id());
            view.updateCameraFocus(scene(next.id(), layer, next), request);
            assertFalse(view.boardCamera.isFraming(), "The next unit waits while the mine is on its way");
            assertEquals(before, view.boardCamera.focus);
            when(source.expectedMinefield()).thenReturn(null);
            view.updateCameraFocus(scene(next.id(), layer, next), request);
            assertTrue(view.boardCamera.isFraming(), "The next unit is framed once the wait ends");
        } finally {
            view.dispose();
        }
    }

    /** Off-board artillery taking its turn in the Targeting phase: the camera stays on the map the player aims at. */
    @Test
    void selectingAUnitOffTheMapLeavesTheCameraOnTheBoard() {
        var first = UnitPlaybackFixture.unit(1, 0);
        var onMap = UnitPlaybackFixture.unit(3, 11);
        var offBoard = UnitPlaybackFixture.unit(4, -18);
        var view = view(false);
        try {
            view.updateCameraFocus(scene(first.id(), first, onMap, offBoard), INITIAL_CENTER);
            view.boardCamera.center(BoardGeometry.center(first.location().coords(), 0));
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            var before = view.boardCamera.focus.cpy();
            view.updateCameraFocus(scene(offBoard.id(), first, onMap, offBoard), INITIAL_CENTER);
            assertFalse(view.boardCamera.isFraming(), "A unit off the map must not start a camera move");
            view.boardCamera.advance(BoardCamera.CAMERA_FRAMING_SECONDS);
            assertEquals(before, view.boardCamera.focus, "The camera stays where it was");
            view.updateCameraFocus(scene(onMap.id(), first, onMap, offBoard), INITIAL_CENTER);
            assertTrue(view.boardCamera.isFraming(), "Selecting a unit on the map still frames it");
        } finally {
            view.dispose();
        }
    }

    private static GpuBattleView view(boolean isometric) {
        var view = new GpuBattleView(mock(GpuBoardSource.class));
        view.boardCamera.resize(800, 600);
        view.boardCamera.setIsometric(isometric);
        return view;
    }

    @Test
    void freeFlightIgnoresSelectionAndPlaybackFramingWithoutDelayingTheAnimation() throws Exception {
        var first = UnitPlaybackFixture.unit(1, 0);
        var move = movement(2, 7, 9);
        var view = view(true);
        try {
            var initial = scene(first.id(), first, move.unit());
            view.updateCameraFocus(initial, INITIAL_CENTER);
            var tactical = view.boardCamera.camera.position.cpy();
            view.boardCamera.setFirstPerson(true);
            view.boardCamera.look(35, 50);
            view.boardCamera.fly(1, 1, 0, 200);
            var eye = view.boardCamera.camera.position.cpy();
            var playback = playback(view);
            var latest = scene(move.entityId(), first, move.unit());
            var request = new BoardFocus(2, move.unit().location().coords(), move.entityId());
            playback.accept(List.of(move), latest, ignored -> false);
            playback.advance(.1, UnitMotion.Speed.NORMAL, state -> view.preparePlaybackCamera(state, latest));
            assertTrue(playback.motions.get(move.entityId()).sample().progress() > 0, "Free flight must not hold up playback");
            view.updateCameraFocus(latest, request);
            view.boardCamera.frameSelection(move.unit(), 800);
            view.boardCamera.frameAttacks(List.of(new UnitAttack(
                  UnitPlaybackFixture.attack(first, move.unit(), ResolvedAttack.Kind.SHOT, true))), 800);
            view.boardCamera.advance(2);
            assertEquals(eye, view.boardCamera.camera.position);
            assertFalse(view.boardCamera.isFraming());
            playback.finish();
            view.updateCameraFocus(latest, request);
            view.boardCamera.setFirstPerson(false);
            view.updateCameraFocus(latest, request);
            assertEquals(tactical, view.boardCamera.camera.position);
            assertFalse(view.boardCamera.isFraming(), "Requests consumed during flight must not replay on exit");
        } finally {
            view.dispose();
        }
    }

    private static UnitPlayback playback(GpuBattleView view) throws ReflectiveOperationException {
        var field = GpuBattleView.class.getDeclaredField("playback");
        field.setAccessible(true);
        return (UnitPlayback) field.get(view);
    }

    private static void focus(GpuBattleView view, UnitPlayback playback, BoardScene scene) {
        view.updateCameraFocus(playback.present(scene), INITIAL_CENTER);
    }

    private static void assertFocus(GpuBattleView view, int row) {
        assertEquals(BoardGeometry.center(new Coords(0, row), 0), view.boardCamera.focus);
    }

    private static BoardScene.Movement movement(int id, int from, int to) {
        var start = UnitPlaybackFixture.unit(id, from);
        var end = UnitPlaybackFixture.unit(id, to);
        return new BoardScene.Movement(id, 0, List.of(start.location(), end.location()), EntityMovementType.MOVE_WALK, 0, 2, end);
    }

    private static BoardScene scene(int selectedId, BoardScene.Unit... units) {
        var tiles = IntStream.range(0, 12).mapToObj(row -> BoardScenes.newTile(new Coords(0, row), 0, -1, false, 0,
              BoardScene.Surface.GRASS, List.of(), List.of())).toList();
        return new BoardScene(0, 1, 12, tiles, List.of(units), List.of(), selectedId, "Movement", List.of());
    }
}
