/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.List;
import java.util.Set;

import megamek.common.Configuration;
import megamek.common.ResolvedAttack;
import megamek.common.equipment.EquipmentType;
import megamek.common.equipment.GunEmplacement;
import megamek.common.game.Game;
import megamek.common.loaders.MekFileParser;
import megamek.common.rules.totalwarfare.TWRulesManager;
import megamek.common.units.BipedMek;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.EntityMovementType;
import megamek.common.units.FallSide;
import megamek.common.units.Mek;
import megamek.common.units.ProneCause;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

class GpuUnitModelsCpuTest {
    private static final String MAD_3R = "3039u/Marauder MAD-3R.mtf";
    private static final String MAD_3H = "Gothic/Marauder MAD-3H.mtf";
    private static final String BOUNTY_HUNTER = "Rec Guides ilClan/Vol 6/Marauder Bounty Hunter 3015.mtf";

    @Test
    void uprootedTreeKeepsItsBoardMaterialsAndSitsInEitherPalmWithoutGl() throws Exception {
        var models = new GpuUnitModels();
        try {
            String asset = "units/modular/equipment/uprooted-tree.json";
            for (String chassis : List.of("atlas", "marauder")) {
                var body = models.modular("units/modular/bodies/" + chassis + ".json");
                for (int location : List.of(Mek.LOC_LEFT_ARM, Mek.LOC_RIGHT_ARM)) {
                    var mek = new BipedMek();
                    mek.addEquipment(EquipmentType.get("Tree Club"), location);
                    var selection = new BoardScene.UnitModel("units/modular/meks/" + chassis + ".json", null, chassis,
                          1, 0, BoardScene.LocationDamage.NONE, UnitModelState.capture(mek));
                    var visual = models.get(selection, location);
                    assertNotNull(visual);
                    var binding = visual.equipment().getFirst();
                    assertFalse(binding.embedded());
                    var prop = visual.restPose().joint(binding.node());
                    String arm = location == Mek.LOC_LEFT_ARM ? "LA" : "RA";
                    assertSame(visual.restPose().joint(arm + "@hand"), prop.parent);
                    var palm = body.model().joint(arm + "@hand").bounds().getCenter(new Vector3());
                    assertTrue(palm.epsilonEquals(prop.globalTransform.getTranslation(new Vector3()), .01f));
                    var elbow = body.model().joint(arm + "-forearm").globalTransform.getTranslation(new Vector3());
                    var trunk = new Vector3(Vector3.Y).rot(prop.globalTransform).nor();
                    assertTrue(Math.abs(trunk.dot(palm.sub(elbow).nor())) < .05f, chassis + " " + arm);
                    assertEquals(asset, binding.asset());
                }
            }
            var tree = models.modular(asset);
            assertTrue(tree.triangles(0) > tree.triangles(1) && tree.triangles(1) > tree.triangles(2));
            for (var level : tree.levels()) {
                assertEquals("vegetation/forest-bark", finish(level, "bark").board());
                assertEquals("scenery/timber-endgrain", finish(level, "authored/timber-endgrain").board());
            }
        } finally {
            models.dispose();
        }
    }

    @Test
    void paintedMaraudersKeepTheirArmAnatomyAcrossLevelsWithoutGl() throws Exception {
        var models = new GpuUnitModels();
        try {
            var body = models.modular("units/modular/bodies/marauder.json");
            assertNotNull(body);
            assertTrue(body.triangles(0) > body.triangles(1) && body.triangles(1) > body.triangles(2));
            for (var level : body.levels()) {
                var finish = finish(level, "paint");
                assertEquals("units/armour-primer", finish.board());
                assertEquals(1f, finish.roughness());
                assertEquals(1f, finish.metal());
            }
            checkMarauder(models, MAD_3R, "wrist", "wrist");
            checkMarauder(models, MAD_3H, "hand", "wrist");
            checkMarauder(models, BOUNTY_HUNTER, "elbow", "elbow");
        } finally {
            models.dispose();
        }
    }

    private static UnitGeometry.Finish finish(UnitPose level, String material) {
        return level.joints().stream().flatMap(node -> node.parts.stream())
              .filter(part -> material.equals(part.material())).findFirst().orElseThrow().finish();
    }

    private static BoardScene.UnitModel marauder(String file) throws Exception {
        var archive = new File(Configuration.dataDir(), "mekfiles/unit_files.zip");
        var mek = new MekFileParser(archive, "meks/" + file).getEntity();
        return new BoardScene.UnitModel("units/modular/meks/marauder.json", null, file, 1, 0,
              BoardScene.LocationDamage.NONE, UnitModelState.capture(mek));
    }

    private static void checkMarauder(GpuUnitModels models, String file, String left, String right) throws Exception {
        var model = models.get(marauder(file), 1);
        assertNotNull(model, file);
        assertFalse(model.equipment().isEmpty(), file);
        var instance = new GpuUnitInstance(model);
        for (var arm : List.of("LA", "RA")) {
            String form = arm.equals("LA") ? left : right;
            for (String part : List.of("hand", "wrist", "elbow", "forearm")) {
                boolean active = part.equals(form) || part.equals("forearm") && !form.equals("elbow");
                assertEquals(active, instance.joint(arm + "@" + part) != null, file + " " + arm + " " + part);
            }
        }
        var pose = instance;
        var arm = pose.joint("RA");
        assertTrue(arm.visible());
        assertTrue(UnitDamageDisplay.show(pose, new BoardScene.LocationDamage(Set.of("RA"), Set.of())).isEmpty());
        instance.bodyDetail(.01f, false);
        assertEquals(2, instance.detailLevel());
        assertFalse(arm.visible(), "A removed arm cannot return on the distant mesh");
        assertTrue(instance.local().isValid());
        instance.bodyDetail(.01f, true);
        assertEquals(0, instance.detailLevel());
        assertFalse(arm.visible(), "Focusing cannot restore the removed near mesh");
        assertTrue(pose.joint("LA").visible());
    }

    @Test
    void marauderFoldsOntoLimbsAndKeepsContactOnEverySide() throws Exception {
        var models = new GpuUnitModels();
        var rules = Game.rulesManager;
        try {
            Game.rulesManager = new TWRulesManager();
            for (String file : List.of(MAD_3R, MAD_3H, BOUNTY_HUNTER)) {
                checkFall(models, file);
            }
        } finally {
            Game.rulesManager = rules;
            models.dispose();
        }
    }

    private static void checkFall(GpuUnitModels models, String file) throws Exception {
        var selection = marauder(file);
        var model = models.get(selection, 1);
        var instance = new GpuUnitInstance(model);
        var animator = new UnitAnimator();
        var from = UnitPlaybackFixture.unit(1, 0).location().withProneCause(ProneCause.NONE);
        var standing = instance.meshBounds();
        float floor = standing.min.z;
        float height = standing.getDepth();
        for (var side : FallSide.values()) {
            String label = file + " " + side;
            var to = from.withProneCause(ProneCause.FORCED).withFallSide(side);
            var unit = new BoardScene.Unit(1, -1, file, to, null, false, null, 2, false, selection, 0);
            var motion = new UnitMotion(from);
            motion.append(List.of(from, to), EntityMovementType.MOVE_NONE, 0);
            for (int i = 0; i < 12; i++) {
                motion.advance(UnitMotion.POSTURE_SECONDS / 12, 1);
                animator.apply(model, instance, unit, motion.sample(), 0, 0, false, 0);
                assertEquals(floor, instance.meshBounds().min.z, .01f, label + " frame " + i);
            }
            motion.advance(1, 1);
            animator.apply(model, instance, unit, motion.sample(), 0, 0, false, 0);
            assertTrue(instance.meshBounds().getDepth() < .65f * height, label + " must lie low");
            float foot = Math.min(instance.joint("LL-foot").meshBounds().min.z, instance.joint("RL-foot").meshBounds().min.z);
            float arm = Math.min(instance.joint("LA").meshBounds().min.z, instance.joint("RA").meshBounds().min.z);
            assertEquals(floor, foot, .03f * height, label + " foot");
            assertEquals(floor, arm, .03f * height, label + " arm");
            instance.bodyDetail(.01f, false);
            animator.apply(model, instance, unit, UnitMotion.Sample.STILL, 0, 0, true, 0);
            assertEquals(floor, instance.meshBounds().min.z, .01f, label + " distant model");
            instance.bodyDetail(.01f, true);
            motion.append(List.of(to, from), EntityMovementType.MOVE_NONE, 0);
            for (int i = 0; i < 11; i++) {
                motion.advance(UnitMotion.POSTURE_SECONDS / 12, 1);
                animator.apply(model, instance, unit, motion.sample(), 0, 0, false, 0);
                assertEquals(floor, instance.meshBounds().min.z, .01f, label + " rising " + i);
            }
        }
    }

    @Test
    void alternatingMountsPublishTheirOwnPoseAndReturnToRest() throws Exception {
        var turret = new GunEmplacement();
        turret.addEquipment(EquipmentType.get("ISRotaryAC5"), GunEmplacement.LOC_GUNS);
        turret.addEquipment(EquipmentType.get("ISRotaryAC5"), GunEmplacement.LOC_GUNS);
        var selection = new BoardScene.UnitModel(BuildingTurretVisual.ROOT + "turret.json", null, "", 1, 0,
              BoardScene.LocationDamage.NONE, UnitModelState.capture(turret));
        var source = UnitPlaybackFixture.unit(1, 0);
        var unit = new BoardScene.Unit(1, -1, "Twin", source.location(), null, false, null, 2, false, selection, 0);
        var event = UnitPlaybackFixture.attack(unit, UnitPlaybackFixture.unit(2, 1), ResolvedAttack.Kind.SHOT, true);
        var result = event.result();
        var models = new GpuUnitModels();
        try {
            var model = models.get(selection, unit.id());
            assertNotNull(model);
            assertEquals(2, model.equipment().size());
            var drawn = new GpuUnitInstance(model);
            var animator = new UnitAnimator();
            for (var firing : model.equipment()) {
                var shot = ResolvedAttack.Shot.capture(turret.getEquipment(firing.index()));
                var resolved = new ResolvedAttack(result.id(), result.kind(), result.attacker(), result.target(),
                      result.targetType(), firing.index(), "Twin", result.limb(), true,
                      List.of(new ResolvedAttack.Mount(unit.id(), firing.index(), shot)), shot);
                var attack = new UnitAttack(new BoardScene.Combat(resolved, unit, event.target(), event.destination()));
                attack.seconds = UnitAttack.ANTICIPATION_SECONDS + UnitAttack.RECOIL_KICK_SECONDS;
                animator.apply(model, drawn, unit, UnitMotion.Sample.STILL, 0, 0, false, 0);
                animator.attack(model, unit, attack);
                for (var mount : model.equipment()) {
                    var barrel = drawn.joint(mount.recoilNode());
                    var spin = drawn.joint(mount.spinNode());
                    boolean resting = mount != firing;
                    assertEquals(resting, barrel.translation.equals(model.restPose().joint(mount.recoilNode()).translation));
                    assertEquals(resting, spin.rotation.equals(model.restPose().joint(mount.spinNode()).rotation));
                }
                var tip = drawn.joint(firing.spinNode());
                float[] published = tip.globalTransform.val.clone();
                drawn.calculateTransforms();
                assertArrayEquals(published, tip.globalTransform.val);
            }
        } finally {
            models.dispose();
        }
    }

    @Test
    void repeatedJointsInAFormationStayWithTheirTrooper() {
        var structure = new UnitModelState.Structure(EntityMovementMode.INF_LEG, List.of(), List.of(), 3, false,
              null, null, UnitFamilyScale.INFANTRY);
        var state = new UnitModelState(structure, new UnitModelState.Appearance(Set.of(), false, null),
              new UnitModelState.Pose(ProneCause.NONE, 0, 0));
        var selection = new BoardScene.UnitModel("units/modular/infantry.json", null, "platoon", 3, 0,
              BoardScene.LocationDamage.NONE, state);
        var models = new GpuUnitModels();
        try {
            var model = models.get(selection, 1);
            assertNotNull(model);
            var drawn = new GpuUnitInstance(model);
            var pose = drawn;
            var first = model.rigs().getFirst();
            var second = model.rigs().get(1);
            String shin = first.joints().get("leftShin");
            String foot = first.joints().get("leftFoot");
            var moving = pose.joint(first, foot);
            var still = pose.joint(second, foot);
            var rest = model.restPose().joint(first, foot);
            float[] original = moving.globalTransform.val.clone();
            float[] other = still.globalTransform.val.clone();
            pose.joint(first, shin).rotation.set(Vector3.X, 25);
            pose.calculateTransforms();
            float[] bent = moving.globalTransform.val.clone();
            assertFalse(java.util.Arrays.equals(original, bent));
            assertArrayEquals(other, still.globalTransform.val);
            assertArrayEquals(original, rest.globalTransform.val);
            drawn.calculateTransforms();
            assertArrayEquals(bent, moving.globalTransform.val);

            // Halfway onto a carrier, each rider blends from its own arm position.
            var unit = new BoardScene.Unit(1, -1, "Platoon", UnitPlaybackFixture.unit(1, 0).location(),
                  null, false, null, 1, false, selection, 0);
            var carrier = UnitPlaybackFixture.unit(2, 1);
            var boarding = new UnitAttachmentMotion(new BoardScene.AttachmentChange(0, unit,
                  unit.withAttachment(new BoardScene.Attachment(carrier.id(), false)), carrier,
                  BoardScene.Release.BOARD));
            boarding.seconds = boarding.duration() * .5f;
            var animator = new UnitAnimator();
            animator.apply(model, pose, unit, UnitMotion.Sample.STILL, 0, 0, true, 0);
            String arm = first.joints().get("leftForearm");
            var raised = pose.joint(first, arm);
            var lowered = pose.joint(second, arm);
            var neutral = model.restPose().joint(first, arm);
            raised.rotation.set(neutral.rotation).mul(new Quaternion(Vector3.X, 35));
            raised.translation.set(neutral.translation).add(0, 0, 2);
            lowered.rotation.set(neutral.rotation).mul(new Quaternion(Vector3.X, -35));
            lowered.translation.set(neutral.translation).add(0, 0, -2);
            animator.attachmentPose(false, 0, boarding);
            assertEquals(1, Math.abs(raised.rotation.dot(neutral.rotation)), .0001f);
            assertTrue(Math.abs(lowered.rotation.dot(neutral.rotation)) < .99f);
            assertEquals(neutral.translation.z + 1, raised.translation.z, .0001f);
            assertEquals(neutral.translation.z - 1, lowered.translation.z, .0001f);

            assertTrue(moving.visible());
            pose.joint(first, shin).forParts(part -> part.enabled(false));
            assertFalse(moving.visible());
            assertTrue(still.visible());
            assertTrue(rest.visible());
        } finally {
            models.dispose();
        }
    }

    @Test
    void twoAtlasesShareGeometryAndPoseIndependentlyWithoutGl() throws Exception {
        var atlas = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
        var selection = new BoardScene.UnitModel("units/modular/meks/atlas.json", null, "Atlas AS7-D", 1, 0,
              BoardScene.LocationDamage.NONE, UnitModelState.capture(atlas));
        var models = new GpuUnitModels();
        try {
            var first = models.get(selection, 1);
            assertNotNull(first);
            assertSame(first, models.get(selection, 1));
            assertFalse(first.rigs().isEmpty());
            assertFalse(first.equipment().isEmpty());
            var a = new GpuUnitInstance(first);
            var b = new GpuUnitInstance(models.get(selection, 2));
            var torso = a.joint("CT");
            var other = b.joint("CT");
            assertNotSame(torso, other);
            var part = torso.parts.getFirst();
            assertNotSame(part, other.parts.getFirst());
            assertSame(part.range, other.parts.getFirst().range);
            assertSame(part.geometry(), other.parts.getFirst().geometry());
            assertEquals(RigidGlb.STRIDE, part.geometry().stride());
            assertTrue(part.count() > 0 && part.first() + part.count() <= part.geometry().indices().length);
            assertTrue(part.range.halfExtents.len2() > 0);
            float x = other.globalTransform.val[Matrix4.M03];
            torso.translation.x += 1;
            torso.rotation.set(Vector3.Z, 32);
            torso.scale.scl(.7f, 1.25f, .8f);
            a.calculateTransforms();
            assertNotEquals(x, torso.globalTransform.val[Matrix4.M03]);
            // Fit the resting torso and attachments in the moving torso's frame without moving the second Atlas.
            var projected = b.joint("CT").bounds(torso.globalTransform);
            var posed = torso.bounds();
            assertEquals(posed.min, projected.min);
            assertEquals(posed.max, projected.max);
            assertEquals(x, other.globalTransform.val[Matrix4.M03]);
            models.retainAssemblies(Set.of(2));
            assertTrue(b.local().isValid());

            // Damage to one torso section follows its fitted parts, without hiding the adjacent arm.
            var mount = first.equipment().stream().filter(item -> "RT".equals(item.location())).findFirst().orElseThrow();
            var right = b.joint(mount.node());
            assertTrue(right.visible());
            var removed = new BoardScene.LocationDamage(Set.of("RT"), Set.of());
            assertTrue(UnitDamageDisplay.show(b, removed).isEmpty());
            assertFalse(right.visible());
            assertTrue(b.joint("RA").visible());
            var frame = new UnitBounds.Frame();
            var shown = frame.get(b);
            var posedBounds = b.world();
            assertEquals(shown.min, posedBounds.min);
            assertEquals(shown.max, posedBounds.max);
            assertTrue(a.joint(mount.node()).visible());
        } finally {
            models.dispose();
        }
    }
}
