/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import megamek.common.board.Coords;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.EntityMovementType;
import megamek.common.units.FallSide;
import megamek.common.units.ProneCause;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** Observable joint/contact behavior on a synthetic articulated body; no renderer or GPU allocation. */
class UnitLegBendTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final float FLOOR = .5f;
    private static final float PATH_TOLERANCE = .025f;
    private static final float CONTACT_TOLERANCE = .001f;

    @ParameterizedTest
    @CsvSource({
          "MOVE_WALK, 1, 0", "MOVE_WALK, -1, 0", "MOVE_WALK, 0, 1", "MOVE_WALK, 0, -1",
          "MOVE_RUN, 1, 0", "MOVE_RUN, -1, 0", "MOVE_RUN, 0, 1", "MOVE_RUN, 0, -1",
          "MOVE_WALK, 1, 1", "MOVE_RUN, -1, -1"
    })
    void bendChoicePreservesTravelAndGroundContact(EntityMovementType mode, float forward, float lateral) throws Exception {
        var travel = new Vector3(lateral, forward, 0).nor();
        var bendPlane = travel.cpy().scl(forward < 0 ? -1 : 1);
        var conventional = new Fixture(false);
        var reverse = new Fixture(true);
        Vector3[] previous = null;
        int[] planted = new int[2];
        for (int frame = 0; frame <= 1024; frame++) {
            // Hold the movement envelope at full weight while sampling four hexes of actual travel.
            float steps = frame / 256f;
            var motion = sample(mode, steps, travel.y, travel.x, ProneCause.NONE);
            var ground = travel.cpy().scl(steps * BoardGeometry.HEIGHT);
            conventional.apply(motion, ground);
            reverse.apply(motion, ground);
            var soles = new Vector3[2];
            for (int leg = 0; leg < 2; leg++) {
                String side = leg == 0 ? "L" : "R";
                Vector3 expected = conventional.sole(side);
                soles[leg] = reverse.sole(side);
                assertTrue(expected.epsilonEquals(soles[leg], PATH_TOLERANCE),
                      mode + " " + travel + " " + side + " frame " + frame + ": changing knee bend must preserve the foot path");
                assertTrue(soles[leg].z >= FLOOR - PATH_TOLERANCE, "The foot cannot penetrate the ground");
                conventional.assertKneeSide(side, bendPlane, 1);
                reverse.assertKneeSide(side, bendPlane, -1);
                if (previous != null) {
                    assertTrue(soles[leg].dst(previous[leg]) < BoardGeometry.HEIGHT / 256f * 8 + PATH_TOLERANCE,
                          "A knee branch change cannot teleport the foot between consecutive samples");
                    // Near-floor swing frames still travel; only a contacting sole must remain planted.
                    if (Math.abs(soles[leg].z - FLOOR) < CONTACT_TOLERANCE
                          && Math.abs(previous[leg].z - FLOOR) < CONTACT_TOLERANCE) {
                        float slip = soles[leg].dst(previous[leg]);
                        assertTrue(slip < .04f, mode + " " + travel + " " + side + " supporting foot drift at frame "
                              + frame + ": from " + previous[leg] + " to " + soles[leg] + ", delta " + slip
                              + ", heights above ground " + (previous[leg].z - FLOOR) + "/" + (soles[leg].z - FLOOR));
                        planted[leg]++;
                    }
                }
            }
            previous = soles;
        }
        assertTrue(planted[0] > 100 && planted[1] > 100, "Both legs must spend meaningful time supporting the body");
        var last = reverse.sole("L");
        reverse.apply(sample(mode, 4, travel.y, travel.x, ProneCause.NONE), travel.cpy().scl(4 * BoardGeometry.HEIGHT));
        assertTrue(last.epsilonEquals(reverse.sole("L"), .0001f), "A paused/repeated pose cannot accumulate joint rotation");
        reverse.apply(UnitMotion.Sample.STILL, Vector3.Zero);
        for (String id : List.of("LL", "LL-shin", "LL-foot", "RL", "RL-shin", "RL-foot")) {
            assertTrue(reverse.instance.joint(id).rotation.isIdentity(.0001f), "Stopping restores the authored reverse rest pose");
            assertTrue(reverse.model.restPose().joint(id).rotation.isIdentity(.0001f), "Posing cannot mutate the shared rest model");
        }
    }

    @ParameterizedTest
    @CsvSource({ "4, false", "4, true", "10, false", "10, true" })
    void feetBlendBetweenTurnsAndStridesInEveryDirection(int mp, boolean reverse) throws Exception {
        var fixture = new Fixture(reverse);
        var origin = new Coords(5, 5);
        var from = new BoardScene.Waypoint(origin, 0, 0);
        var turning = new BoardScene.Waypoint(origin, 0, 1);
        var launch = new BoardScene.Waypoint(origin, 0, 2);
        var pivot = new UnitMotion(from);
        pivot.append(List.of(from, turning, launch), EntityMovementType.MOVE_WALK, 0, false, mp);
        for (int direction = 0; direction < 6; direction++) {
            var stop = new BoardScene.Waypoint(origin.translated(direction), 0, 2);
            var end = new BoardScene.Waypoint(stop.coords(), 0, 3);
            var stride = new UnitMotion(launch);
            stride.append(List.of(launch, stop), EntityMovementType.MOVE_WALK, 0, false, mp);
            for (double time : List.of(pivot.remainingSeconds(), pivot.remainingSeconds() + stride.remainingSeconds())) {
                var motion = new UnitMotion(from);
                motion.append(List.of(from, turning, launch, stop, end), EntityMovementType.MOVE_WALK, 0, false, mp);
                motion.advance(time - .003, 1);
                fixture.apply(motion.sample(), motion.position());
                var left = fixture.sole("L");
                var right = fixture.sole("R");
                motion.advance(.006, 1);
                fixture.apply(motion.sample(), motion.position());
                float slip = Math.max(left.dst(fixture.sole("L")), right.dst(fixture.sole("R")));
                assertTrue(slip < fixture.instance.meshBounds().getDepth() * .025f,
                      "A foot jumped " + slip + " in 6 ms at " + time + " travelling in direction " + direction);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({ "1, 4, false", "-1, 4, true", "2, 4, true", "2, 10, false" })
    void rampSupportsTheStrideUntilTheKneesBuckle(int level, int mp, boolean reverse) throws Exception {
        var fixture = new Fixture(reverse);
        fixture.apply(UnitMotion.Sample.STILL, Vector3.Zero);
        float height = fixture.instance.world().getDepth();
        var scene = BoardScenes.roadScene(false, 0, true, true, level);
        var road = new BoardSurface.Cache();
        var from = new BoardScene.Waypoint(BoardScenes.FIRST, level, 0, ProneCause.NONE);
        var to = new BoardScene.Waypoint(from.coords().translated(0), 0, 0, ProneCause.FORCED).withFallSide(FallSide.FRONT);
        var motion = new UnitMotion(from, road);
        motion.append(List.of(from, to), EntityMovementType.MOVE_WALK, 0, false, mp);
        Vector3 previous = null;
        int planted = 0;
        while (motion.isMoving()) {
            var sample = motion.sample();
            var ground = motion.surfacePosition(scene);
            fixture.apply(sample, ground);
            float left = fixture.sole("L").z - ground.z;
            float right = fixture.sole("R").z - ground.z;
            fixture.animator.groundSupports(scene, fixture.unit, sample);
            var torso = fixture.joint("CT", fixture.instance.transform);
            if (previous != null) {
                assertTrue(torso.dst(previous) < .05f * height, "Torso snapped at " + sample.progress());
            }
            if (sample.posture().fallen() > .05f) { break; }
            if (sample.progress() > .25f && sample.progress() < .75f && sample.posture().fallen() == 0) {
                // The support foot stays on the ramp and the returning foot keeps its swing height.
                for (String side : List.of("L", "R")) {
                    var foot = fixture.sole(side);
                    float surface = UnitLandingSupports.terrain(scene, foot.x, foot.y, road);
                    float lift = side.equals("L") ? left : right;
                    assertEquals(lift, foot.z - surface, .04f * height, side + " foot at " + sample.progress());
                    if (Math.abs(lift - FLOOR) < CONTACT_TOLERANCE) {
                        assertEquals(FLOOR, foot.z - surface, .01f * height);
                        planted++;
                    }
                }
            }
            previous = torso;
            motion.advance(.002, 1);
        }
        assertTrue(planted > 20);
        assertTrue(motion.sample().posture().fallen() > .05f);
    }

    @ParameterizedTest
    @CsvSource({ "MOVE_JUMP, NONE", "MOVE_WALK, VOLUNTARY" })
    void jumpAndCrouchKeepTheAuthoredBendAndLevelFeet(EntityMovementType mode, ProneCause posture) throws Exception {
        for (boolean reverse : List.of(false, true)) {
            var fixture = new Fixture(reverse);
            fixture.apply(sample(mode, 0, 1, 0, posture), Vector3.Zero);
            for (String side : List.of("L", "R")) {
                fixture.assertKneeSide(side, Vector3.Y, reverse ? -1 : 1);
                var up = new Vector3(Vector3.Z).rot(fixture.instance.joint(side + "L-foot").globalTransform).nor();
                assertTrue(up.epsilonEquals(Vector3.Z, .001f), "The foot counter-rotation must follow the selected knee branch");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(FallSide.class)
    void forcedProneRecoveryDoesNotInvertTheKnees(FallSide side) throws Exception {
        for (boolean reverse : List.of(false, true)) {
            var fixture = new Fixture(reverse);
            var standing = fixture.unit.location().withProneCause(ProneCause.NONE);
            var fallen = standing.withProneCause(ProneCause.FORCED).withFallSide(side);
            var walk = new BoardScene.Waypoint(standing.coords().translated(0), 0, 0, ProneCause.NONE);
            var pivot = new BoardScene.Waypoint(standing.coords(), 0, 1, ProneCause.NONE);
            for (var path : List.of(List.of(fallen, standing), List.of(fallen, standing, walk), List.of(fallen, standing, pivot))) {
                var motion = new UnitMotion(fallen);
                motion.append(path, EntityMovementType.MOVE_WALK, 0, false, 10);
                int risingSamples = 0;
                for (int frame = 0; frame <= 128; frame++) {
                    if (frame > 0) { motion.advance(UnitMotion.POSTURE_SECONDS / 128, 1); }
                    var sample = motion.sample();
                    if (sample.posture() != null && sample.posture().rising()) { risingSamples++; }
                    fixture.apply(sample, motion.position());
                    // Ignore the fall/roll orientation and placement; inspect the articulated body's own bend plane.
                    var rootCoordinates = fixture.instance.joint("root").globalTransform.cpy().inv();
                    for (String leg : List.of("L", "R")) {
                        fixture.assertKneeSide(leg, Vector3.Y, reverse ? -1 : 1, rootCoordinates,
                              side + " recovery frame " + frame + " reverse=" + reverse);
                    }
                }
                assertTrue(risingSamples > 100, "The test must exercise the transition through its deep supported bend");
                assertEquals(path.size() > 2, motion.isMoving(), "Only a stand in place ends here");
            }
        }
    }

    @Test
    void metadataDefaultsAndNamespacingKeepSemanticLegRoles() throws Exception {
        var legacy = new UnitRig(descriptor(null));
        assertTrue(legacy.legBends().isEmpty());
        assertEquals(1, legacy.kneeDirection("leftLeg"));
        var rig = new UnitRig(descriptor(Map.of("leftLeg", "reverse", "rightLeg", "forward")));
        var member = rig.inside("trooper-2", "member-2-");
        assertEquals(rig.legBends(), member.legBends());
        assertEquals("member-2-LL", member.joints().get("leftLeg"));
        assertEquals(-1, member.kneeDirection("leftLeg"));
        assertEquals(1, member.kneeDirection("rightLeg"));
        assertThrows(UnsupportedOperationException.class, () -> member.legBends().put("leftLeg", "forward"));
    }

    @ParameterizedTest
    @CsvSource({ "leftLeg, backward", "leftLeg, sideways", "leftShin, reverse", "tail, reverse", "CL, reverse" })
    void malformedBendMetadataIsRejectedAtTheDescriptorBoundary(String role, String direction) {
        assertThrows(JsonMappingException.class, () -> descriptor(Map.of(role, direction)));
    }

    static UnitMotion.Sample sample(EntityMovementType type, float steps, float forward, float lateral, ProneCause prone) {
        return new UnitMotion.Sample(true, type, .5f, steps, 0, forward, 0, 0, prone,
              null, null, null, null, 1, null, null, lateral, forward < 0 ? -steps : steps, 0, 1);
    }

    private static UnitModelDescriptor descriptor(Map<String, String> bends) throws Exception {
        var document = (ObjectNode) JSON.readTree("""
              {"schema":2,"kind":"body","family":"mek-biped","mesh":"synthetic.glb",
               "bounds":{"min":[-20,-15,0],"max":[20,15,48]},"rig":"biped-v1",
               "joints":{"root":"root","hips":"pelvis","torso":"CT",
                 "leftLeg":"LL","leftShin":"LL-shin","leftFoot":"LL-foot",
                 "rightLeg":"RL","rightShin":"RL-shin","rightFoot":"RL-foot"},
               "locations":{},"hardpoints":[],"emitters":[]}
              """);
        if (bends != null) { document.set("legBends", JSON.valueToTree(bends)); }
        return JSON.treeToValue(document, UnitModelDescriptor.class);
    }

    /** A synthetic biped on the leg rig, also UnitScreenScaleTest's walker. */
    static final class Fixture {
        final GpuUnitModel model;
        final GpuUnitInstance instance;
        final UnitAnimator animator = new UnitAnimator();
        final Camera camera = Camera.orthographic();
        final BoardScene.Unit unit;

        Fixture(boolean reverse) throws Exception {
            UnitPose raw = new UnitPose();
            UnitPose.Joint root = node("root", 0, 0, 0);
            UnitPose.Joint hips = node("pelvis", 0, 0, 29);
            root.addChild(hips);
            UnitPose.Joint torso = node("CT", 0, 0, 10);
            bounds(torso, new Vector3(), new Vector3(8, 6, 8));
            hips.addChild(torso);
            for (int side : new int[] { -1, 1 }) {
                String leg = side < 0 ? "LL" : "RL";
                // Unequal segments and a lateral splay, matching the important King Crab joint proportions.
                UnitPose.Joint hip = node(leg, side * 10.5f, 0, 0);
                UnitPose.Joint knee = node(leg + "-shin", side * 3.5f, reverse ? -8 : 8, -10.5f);
                UnitPose.Joint ankle = node(leg + "-foot", side, reverse ? 9 : -9, -13.5f);
                bounds(ankle, new Vector3(0, 0, -2.5f), new Vector3(3, 5, 2.5f));
                knee.addChild(ankle);
                hip.addChild(knee);
                hips.addChild(hip);
            }
            raw.roots.add(root);
            raw.calculateTransforms();
            String bend = reverse ? "reverse" : "forward";
            var rig = new UnitRig(descriptor(Map.of("leftLeg", bend, "rightLeg", bend)));
            model = new GpuUnitModel(raw, "CT", true, List.of(), new Vector3(40, 30, 48), List.of(rig));
            instance = new GpuUnitInstance(model);
            var structure = new UnitModelState.Structure(EntityMovementMode.BIPED, List.of(), List.of(), 0, false,
                  new UnitModelState.MekAnatomy("biped", List.of(), List.of()));
            var state = new UnitModelState(structure, new UnitModelState.Appearance(Set.of(), false, null),
                  new UnitModelState.Pose(ProneCause.NONE, 0, 0));
            var selection = new BoardScene.UnitModel("synthetic", "", "", 1, 0, BoardScene.LocationDamage.NONE, state);
            unit = new BoardScene.Unit(71, -1, "Leg bend fixture", new BoardScene.Waypoint(new Coords(0, 0), 0, 0),
                  null, false, null, 2, false, selection, 0);
        }

        void apply(UnitMotion.Sample motion, Vector3 ground) {
            animator.apply(model, instance, unit, motion, motion.steps(), 0, true, 0);
            model.place(instance, camera.up, ground, 0, unit);
        }

        Vector3 sole(String side) {
            return new Vector3(0, 0, -5).mul(instance.joint(side + "L-foot").globalTransform).mul(instance.transform);
        }

        private Vector3 joint(String id, Matrix4 coordinates) {
            return instance.joint(id).globalTransform.getTranslation(new Vector3()).mul(coordinates);
        }

        void assertKneeSide(String side, Vector3 bendPlane, int direction) {
            assertKneeSide(side, bendPlane, direction, instance.transform, "");
        }

        void assertKneeSide(String side, Vector3 bendPlane, int direction, Matrix4 coordinates, String context) {
            Vector3 hip = joint(side + "L", coordinates), knee = joint(side + "L-shin", coordinates),
                  ankle = joint(side + "L-foot", coordinates);
            Vector3 line = ankle.cpy().sub(hip);
            Vector3 projection = hip.cpy().mulAdd(line, knee.cpy().sub(hip).dot(line) / line.len2());
            assertTrue(knee.sub(projection).dot(bendPlane) * direction > .05f,
                  context + ": the " + side + " knee must remain on its authored side of the hip-to-ankle line");
        }
    }

    private static void bounds(UnitPose.Joint node, Vector3 center, Vector3 halfExtents) {
        node.parts.add(UnitTestGeometry.bounded(center, halfExtents));
    }

    private static UnitPose.Joint node(String id, float x, float y, float z) {
        UnitPose.Joint node = new UnitPose.Joint(id);
        node.translation.set(x, y, z);
        return node;
    }
}
