/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;

import megamek.common.ResolvedAttack;
import megamek.common.board.Coords;
import megamek.common.game.Game;
import megamek.common.rules.core.CoreRulesManager;
import megamek.common.rules.totalwarfare.TWRulesManager;
import megamek.common.units.BipedMek;
import megamek.common.units.EntityMovementType;
import megamek.common.units.FallSide;
import megamek.common.units.ProneCause;
import megamek.common.units.Tank;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Vector3;

/** A token's posture as both board views draw it: the shared placement of meeples. */
class MeepleAnimatorTest {
    private static final Coords HEX = new Coords(4, 4);
    private static final Vector3 UP = new Vector3(Vector3.Y);

    private final GpuUnitModel token = GpuUnitModel.meeple(new BoardScene.Pixels(
          new BufferedImage(32, 48, BufferedImage.TYPE_INT_RGB)));
    private final GpuUnitInstance instance = new GpuUnitInstance(token);
    private final BoardScene.Unit atlas = atlas(1, new BoardScene.Waypoint(HEX, 0, 0));

    /**
     * Total Warfare turns a fallen unit's facing to where it fell, so the token's top points along it; Core keeps the
     * facing and the top comes down on the side the unit fell on. Overhead, either stands readable along its facing.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void aFallenTokenTipsOntoTheSideItFellOnWithoutSquashing(boolean totalWarfare) {
        var rules = Game.rulesManager;
        try {
            Game.rulesManager = totalWarfare ? new TWRulesManager() : new CoreRulesManager();
            var ground = BoardGeometry.center(HEX, 0);
            place(atlas, ground, 0, false);
            float standing = instance.world().getDepth(), volume = instance.transform.det();
            for (var side : FallSide.values()) {
                float fell = totalWarfare ? 0 : switch (side) {
                    case FRONT -> 0;
                    case RIGHT -> 90;
                    case REAR -> 180;
                    case LEFT -> -90;
                };
                for (int facing = 0; facing < 6; facing++) {
                    var down = atlas.at(new BoardScene.Waypoint(HEX, 0, facing, ProneCause.FORCED).withFallSide(side));
                    place(down, ground, facing * 60, false);
                    String fall = side + " at facing " + facing;
                    assertEquals(volume, instance.transform.det(), .001f, "A fall turns the token without squashing it");
                    assertEquals(1, new Vector3(Vector3.Z).rot(instance.transform).nor()
                          .dot(new Vector3(Vector3.Y).rotate(Vector3.Z, -facing * 60 - fell)), .001f, fall);
                    assertEquals(ground.z + .5f, instance.world().min.z, .001f, "It lies on its support");
                    var lying = instance.transform.cpy();
                    place(down, ground, facing * 60, true);
                    assertEquals(1, new Vector3(Vector3.Z).rot(instance.transform).nor().z, .001f, fall);
                    assertEquals(1, new Vector3(Vector3.Y).rot(instance.transform).nor()
                          .dot(new Vector3(Vector3.Y).rotate(Vector3.Z, -facing * 60)), .001f, fall);
                    assertEquals(standing / 2, instance.world().getDepth(), .001f, fall);
                    place(down, ground, facing * 60, false);
                    assertArrayEquals(lying.val, instance.transform.val, .001f, "Leaving the top view restores the fall");
                }
            }
        } finally {
            Game.rulesManager = rules;
        }
    }

    @Test
    void facingPreviewKeepsTheFallenBodyCenteredOnItsBase() {
        var ground = BoardGeometry.center(HEX, 2).add(3, -4, 0);
        var down = atlas.at(atlas.location().withProneCause(ProneCause.FORCED).withFallSide(FallSide.RIGHT));
        for (int side = 0; side < 6; side++) {
            var preview = new GpuFacingRing.Preview(down.id(), HEX, side, false, false);
            var turned = preview.pose(down);
            place(turned, ground, side * 60, false);
            float floor = instance.world().min.z;
            preview.centerFallen(turned, instance, ground);
            var bounds = instance.world();
            assertEquals(ground.x, bounds.getCenterX(), .001f);
            assertEquals(ground.y, bounds.getCenterY(), .001f);
            assertEquals(floor, bounds.min.z, .001f);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void tokensRollOutOfTheirRestingPoseAndStepOrTurnWithoutSnapping(boolean totalWarfare) {
        var rules = Game.rulesManager;
        try {
            Game.rulesManager = totalWarfare ? new TWRulesManager() : new CoreRulesManager();
            var up = new BoardScene.Waypoint(HEX, -1, 0, ProneCause.NONE);
            var walk = new BoardScene.Waypoint(HEX.translated(0), -1, 0, ProneCause.NONE);
            var pivot = new BoardScene.Waypoint(HEX, -1, 5, ProneCause.NONE);
            for (var side : FallSide.values()) {
                var down = up.withProneCause(ProneCause.FORCED).withFallSide(side);
                for (var end : List.of(walk, pivot)) {
                    var motion = new UnitMotion(down);
                    motion.append(List.of(down, up, end), EntityMovementType.MOVE_WALK, 0);
                    place(atlas.at(down), motion.position(), 0, false);
                    var rest = instance.transform.cpy();
                    var unit = atlas.at(end);
                    var forward = new Vector3(Vector3.Y).rot(rest).nor();
                    for (int frame = 0; frame <= 100; frame++) {
                        if (frame > 0) { motion.advance(UnitMotion.POSTURE_SECONDS / 96, 1); }
                        MeepleAnimator.place(token, instance, unit, motion.sample(), UP, motion.position(),
                              motion.facing(), null, false);
                        if (frame == 0) { assertArrayEquals(rest.val, instance.transform.val, .001f); }
                        var next = new Vector3(Vector3.Y).rot(instance.transform).nor();
                        assertTrue(forward.dot(next) > .99f, side + " rotation at " + frame);
                        assertEquals(rest.det(), instance.transform.det(), .001f);
                        float clearance = meshFloor(instance) - motion.position().z - .5f;
                        assertTrue(clearance >= -.001f, "A token never sinks through its support");
                        if (frame == 95) {
                            assertTrue(motion.sample().posture().rising());
                            if (end.equals(walk)) { assertTrue(clearance > 0, "The first hop starts while rising"); }
                            else { assertTrue(next.x < 0, "The turn starts while rising"); }
                        }
                        forward = next;
                    }
                }
            }
        } finally {
            Game.rulesManager = rules;
        }
    }

    @Test
    void anIrregularTokenRestsOnItsOutlineThroughTheRollAndInTacticalView() {
        var image = new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.fillOval(0, 0, 48, 48);
        graphics.dispose();
        var model = GpuUnitModel.meeple(new BoardScene.Pixels(image));
        var actor = new GpuUnitInstance(model);
        var rules = Game.rulesManager;
        try {
            Game.rulesManager = new TWRulesManager();
            var up = atlas.location().withProneCause(ProneCause.NONE);
            var down = up.withProneCause(ProneCause.FORCED).withFallSide(FallSide.REAR);
            var motion = new UnitMotion(down);
            motion.append(List.of(down, up), EntityMovementType.MOVE_WALK, 0);
            for (int frame = 0; frame <= 48; frame++) {
                if (frame > 0) { motion.advance(UnitMotion.POSTURE_SECONDS / 48, 1); }
                MeepleAnimator.place(model, actor, atlas.at(up), motion.sample(), UP, motion.position(), 0);
                assertEquals(motion.position().z + .5f, meshFloor(actor), .001f, "Support at " + frame);
            }
            var root = actor.joint(MeepleVisual.ROOT);
            root.parts.forEach(part -> part.enabled(MeepleVisual.ARTWORK.equals(part.material())));
            MeepleAnimator.place(model, actor, atlas.at(up), motion.sample(), UP, motion.position(), 0, null, true);
            assertEquals(motion.position().z + .5f, meshFloor(actor), .001f, "The icon has no walls or underside");
        } finally {
            Game.rulesManager = rules;
        }
    }

    private static float meshFloor(GpuUnitInstance actor) {
        var bounds = new BoundingBox().inf();
        for (var part : actor.joint(MeepleVisual.ROOT).parts) {
            if (part.enabled()) { UnitBounds.extend(bounds, part.geometry(), part.first(), part.count(), actor.transform); }
        }
        return bounds.min.z;
    }

    /** A voluntarily prone or hull-down token kneels at half height; any token rests on its hex's support plane. */
    @Test
    void proneAndHullDownTokensKneelUprightOnTheirSupport() {
        place(atlas, BoardGeometry.center(HEX, 0), 0, false);
        float standing = instance.world().getDepth();
        for (float elevation : new float[] { 0, 2, 5 }) {
            var plane = BoardGeometry.center(HEX, elevation);
            for (var cause : List.of(ProneCause.NONE, ProneCause.VOLUNTARY, ProneCause.FORCED)) {
                place(atlas.at(new BoardScene.Waypoint(HEX, elevation, 0, cause)), plane, 0, false);
                assertEquals(plane.z + .5f, instance.world().min.z, .001f, cause + " at " + elevation);
                if (cause == ProneCause.FORCED) { continue; }
                assertEquals(1, new Vector3(Vector3.Z).rot(instance.transform).nor().z, .001f);
                assertEquals(cause == ProneCause.NONE ? standing : standing / 2, instance.world().getDepth(),
                      .001f, cause.name());
            }
            place(atlas.at(new BoardScene.Waypoint(HEX, elevation, 0, ProneCause.VOLUNTARY)), plane, 0, false);
            var kneeling = instance.transform.cpy();
            place(atlas.at(new BoardScene.Waypoint(HEX, elevation, 0).withHullDown(true)), plane, 0, false);
            assertArrayEquals(kneeling.val, instance.transform.val, .001f, "Hull-down shares the prone pose");
        }
    }

    @Test
    void aDestroyedTankReturnsFireWithItsArtworkFacingUpInBothViews() {
        var tank = new Tank();
        tank.setDoomed(true);
        tank.setFacing(2);
        var model = new BoardScene.UnitModel("", null, "Bulldog", 1, 0, BoardScene.LocationDamage.NONE,
              UnitModelState.capture(tank));
        var wreck = new BoardScene.Unit(2, -1, "Bulldog", new BoardScene.Waypoint(HEX, 0, 2),
              null, false, null, 1, false, model, 0);
        var ghost = wreck.attackGhost();
        var shot = new UnitAttack(UnitPlaybackFixture.attack(wreck, atlas, ResolvedAttack.Kind.SHOT, false));
        for (boolean overhead : List.of(true, false)) {
            for (float seconds : new float[] { 0, UnitAttack.ANTICIPATION_SECONDS, shot.contactSeconds, shot.duration }) {
                shot.seconds = seconds;
                place(ghost, BoardGeometry.center(HEX, 0), 120, overhead);
                MeepleAnimator.attacks(ghost, instance, List.of(shot), ignored -> null, true);
                assertTrue(new Vector3(Vector3.Z).rot(instance.transform).nor().z > .99f,
                      "Recoil must not turn the tank onto its side");
            }
        }
        assertTrue(wreck.dead() && !ghost.dead(), "Only the visual copy may aim and fire");
        assertEquals(wreck.model().state().appearance(), ghost.model().state().appearance());
    }

    /** A standing token closes in for a punch and comes back; a prone one neither approaches nor swings. */
    @Test
    void onlyAStandingTokenClosesInForAPhysicalAttack() {
        var victim = atlas(2, new BoardScene.Waypoint(HEX.translated(0, 2), 0, 3));
        var target = new GpuUnitInstance(token);
        MeepleAnimator.place(token, target, victim, UnitMotion.Sample.STILL, UP,
              BoardGeometry.center(victim.location().coords(), 0), 180);
        Map<String, UnitPose> instances = Map.of("1:-1", instance, "2:-1", target);
        var ground = BoardGeometry.center(HEX, 0);
        var prone = atlas.at(atlas.location().withProneCause(ProneCause.VOLUNTARY));
        for (var attacker : List.of(atlas, prone)) {
            var punch = new UnitAttack(UnitPlaybackFixture.attack(attacker, victim, ResolvedAttack.Kind.PUNCH, true));
            for (float seconds : new float[] { 0, punch.approachSeconds * .5f, punch.contactSeconds, punch.duration }) {
                punch.seconds = seconds;
                place(attacker, ground, 0, false);
                var rest = instance.transform.cpy();
                MeepleAnimator.attacks(attacker, instance, List.of(punch),
                      unit -> GpuUnitInstance.pose(instances, unit), false);
                float moved = instance.transform.getTranslation(new Vector3()).dst(rest.getTranslation(new Vector3()));
                if (attacker == atlas && seconds > 0 && seconds < punch.duration) {
                    assertTrue(moved > .1f, "A standing token moves in at " + seconds);
                } else {
                    assertArrayEquals(rest.val, instance.transform.val, .002f, "Rest or prone at " + seconds);
                }
            }
        }
    }

    private void place(BoardScene.Unit unit, Vector3 ground, float facing, boolean topView) {
        MeepleAnimator.place(token, instance, unit, UnitMotion.Sample.STILL, UP, ground, facing, null, topView);
    }

    private static BoardScene.Unit atlas(int id, BoardScene.Waypoint at) {
        var mek = new BipedMek();
        mek.setWeight(100);
        var model = new BoardScene.UnitModel("units/modular/meks/atlas.json", null, "atlas", 1, 0,
              BoardScene.LocationDamage.NONE, UnitModelState.capture(mek));
        return new BoardScene.Unit(id, -1, "Atlas", at, null, false, null, 2, false, model, 0);
    }
}
