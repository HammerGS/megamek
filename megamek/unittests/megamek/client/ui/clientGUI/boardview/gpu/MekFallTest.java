/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import megamek.common.Configuration;
import megamek.common.game.Game;
import megamek.common.loaders.MekFileParser;
import megamek.common.rules.totalwarfare.TWRulesManager;
import megamek.common.units.BipedMek;
import megamek.common.units.EntityMovementType;
import megamek.common.units.FallSide;
import megamek.common.units.ProneCause;
import megamek.common.units.QuadMek;
import megamek.common.units.TripodMek;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

class MekFallTest {
    private static final String MEKS = "units/modular/meks/";

    @Test
    void everyRigSettlesOnTheMeshAndGetsBackUpOnEverySide() throws Exception {
        var models = new GpuUnitModels();
        var rules = Game.rulesManager;
        try (var files = Files.list(new File(Configuration.dataDir(), "models/" + MEKS).toPath())) {
            Game.rulesManager = new TWRulesManager();
            var recipes = files.filter(file -> file.toString().endsWith(".json")).sorted().toList();
            assertFalse(recipes.isEmpty());
            for (var recipe : recipes) {
                String asset = MEKS + recipe.getFileName();
                var mek = switch (models.descriptor(asset).path("configuration").asText()) {
                    case "quad" -> new QuadMek();
                    case "tripod" -> new TripodMek();
                    default -> new BipedMek();
                };
                var selection = new BoardScene.UnitModel(asset, null, asset, 1, 0,
                      BoardScene.LocationDamage.NONE, UnitModelState.capture(mek));
                var model = models.get(selection, 1);
                assertNotNull(model, asset);
                for (var side : FallSide.values()) { checkSide(model, selection, side); }
            }
        } finally {
            Game.rulesManager = rules;
            models.dispose();
        }
    }

    private static void checkSide(GpuUnitModel model, BoardScene.UnitModel selection, FallSide side) {
        String label = selection.variant() + " " + side;
        var actor = new GpuUnitInstance(model);
        var animator = new UnitAnimator();
        var rig = model.rigs().getFirst();
        var standing = actor.meshBounds();
        float floor = standing.min.z, height = standing.getDepth();
        var from = UnitPlaybackFixture.unit(1, 0).location().withProneCause(ProneCause.NONE);
        int turn = switch (side) {
            case FRONT -> 0;
            case RIGHT -> 1;
            case REAR -> 3;
            case LEFT -> 5;
        };
        var to = new BoardScene.Waypoint(from.coords(), 0, (from.facing() + turn) % 6, ProneCause.FORCED)
              .withFallSide(side);
        var up = to.withProneCause(ProneCause.NONE).withFallSide(null);
        var unit = new BoardScene.Unit(1, -1, label, to, null, false, null, 2, false, selection, 0);
        var motion = new UnitMotion(from);
        motion.append(List.of(from, to), EntityMovementType.MOVE_NONE, 0);
        for (int i = 0; i < 12; i++) {
            motion.advance(UnitMotion.POSTURE_SECONDS / 12, 1);
            animator.apply(model, actor, unit, motion.sample(), 0, 0, false, 0);
            assertEquals(floor, actor.meshBounds().min.z, .01f, label + " falling " + i);
        }
        motion.advance(1, 1);
        animator.apply(model, actor, unit, motion.sample(), 0, 0, false, 0);
        assertEquals(floor, actor.meshBounds().min.z, .01f, label);
        assertTrue(actor.meshBounds().getDepth() < .9f * height, label + " balanced on a protrusion");
        float leg = Float.POSITIVE_INFINITY;
        for (var roles : UnitRig.LEGS) {
            var hip = rig.joints().get(roles[0]);
            if (hip != null) { leg = Math.min(leg, actor.joint(rig, hip).meshBounds().min.z); }
        }
        assertEquals(floor, leg, .04f * height, label + " legs");
        var reloaded = new GpuUnitInstance(model);
        new UnitAnimator().apply(model, reloaded, unit, UnitMotion.Sample.STILL, 0, 0, true, 0);
        for (String name : rig.joints().values()) {
            assertArrayEquals(actor.joint(rig, name).globalTransform.val, reloaded.joint(rig, name).globalTransform.val,
                  .01f, label + " reload " + name);
        }
        motion.append(List.of(to, up), EntityMovementType.MOVE_NONE, 0);
        var standingUnit = new BoardScene.Unit(1, -1, label, up, null, false, null, 2, false, selection, 0);
        var hips = actor.joint(rig, rig.joints().get("hips"));
        var previous = hips.globalTransform.getTranslation(new Vector3());
        var current = new Vector3();
        for (int i = 0; i < 24; i++) {
            motion.advance(UnitMotion.POSTURE_SECONDS / 24, 1);
            animator.apply(model, actor, standingUnit, motion.sample(), 0, 0, false, 0);
            assertEquals(floor, actor.meshBounds().min.z, .01f, label + " rising " + i);
            hips.globalTransform.getTranslation(current);
            assertTrue(previous.dst(current) < .22f * height, label + " hip jump " + i);
            previous.set(current);
        }
        // Start from the actual settled pose, even when the unit snapshot already describes the destination.
        var walk = new BoardScene.Waypoint(up.coords().translated((int) up.facing()), 0, up.facing(), ProneCause.NONE);
        var pivot = new BoardScene.Waypoint(up.coords(), 0, (up.facing() + 1) % 6, ProneCause.NONE);
        for (var destination : List.of(walk, pivot)) {
            var moving = unit.at(destination);
            motion = new UnitMotion(to);
            motion.append(List.of(to, up, destination), EntityMovementType.MOVE_WALK, 0, false, 4);
            animator.apply(model, actor, moving, motion.sample(), 0, 0, false, 0);
            for (String name : rig.joints().values()) {
                assertArrayEquals(reloaded.joint(rig, name).globalTransform.val, actor.joint(rig, name).globalTransform.val,
                      .001f, label + " recovery starts at rest " + name);
            }
            motion.advance(UnitMotion.POSTURE_SECONDS - .0005, 1);
            animator.apply(model, actor, moving, motion.sample(), 0, 0, false, 0);
            assertEquals(floor, actor.meshBounds().min.z, .01f, label + " last rising frame");
            var positions = new HashMap<String, Vector3>();
            for (String name : rig.joints().values()) {
                positions.put(name, actor.joint(rig, name).globalTransform.getTranslation(new Vector3()));
            }
            motion.advance(.001, 1);
            animator.apply(model, actor, moving, motion.sample(), 0, 0, false, 0);
            assertEquals(floor, actor.meshBounds().min.z, .01f, label + " first upright frame");
            for (String name : rig.joints().values()) {
                actor.joint(rig, name).globalTransform.getTranslation(current);
                assertTrue(positions.get(name).dst(current) < .01f * height, label + " snapped " + name);
            }
        }
    }

    @Test
    void longWeaponsAndLostArmsAffectContactEvenOnDistantMeshes() throws Exception {
        var archive = new File(Configuration.dataDir(), "mekfiles/unit_files.zip");
        String file = "meks/3039u/King Crab KGC-010.mtf";
        var mek = new MekFileParser(archive, file).getEntity();
        var selection = new BoardScene.UnitModel(MEKS + "king-crab.json", null, file, 1, 0,
              BoardScene.LocationDamage.NONE, UnitModelState.capture(mek));
        var models = new GpuUnitModels();
        try {
            var model = models.get(selection, 1);
            assertFalse(model.equipment().isEmpty());
            checkSide(model, selection, FallSide.RIGHT);
            var at = UnitPlaybackFixture.unit(1, 0).location().withProneCause(ProneCause.FORCED).withFallSide(FallSide.RIGHT);
            var unit = new BoardScene.Unit(1, -1, file, at, null, false, null, 2, false, selection, 0);
            var animator = new UnitAnimator();
            var actor = new GpuUnitInstance(model);
            float floor = actor.meshBounds().min.z;
            animator.apply(model, actor, unit, UnitMotion.Sample.STILL, 0, 0, true, 0);
            var damaged = new GpuUnitInstance(model);
            UnitDamageDisplay.show(damaged, new BoardScene.LocationDamage(Set.of("RA"), Set.of()));
            for (boolean focused : List.of(false, true)) {
                damaged.bodyDetail(.01f, focused);
                animator.apply(model, damaged, unit, UnitMotion.Sample.STILL, 0, 0, true, 0);
                assertEquals(floor, damaged.meshBounds().min.z, .01f);
                assertFalse(damaged.joint("RA").visible());
            }
        } finally {
            models.dispose();
        }
    }
}
