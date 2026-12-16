/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.environment.DirectionalLight;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.graphics.glutils.ShapeRenderer;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.tileset.MekTileset;
import megamek.common.ResolvedAttack;
import megamek.common.battleArmor.BattleArmor;
import megamek.common.board.Coords;
import megamek.common.units.ConvInfantry;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.EntityMovementType;
import megamek.common.units.Mek;
import megamek.common.units.ProneCause;
import megamek.common.units.QuadMek;
import megamek.common.units.Targetable;
import megamek.common.units.TripodMek;
import megamek.common.units.UnitLocation;

/** Native integration proofs, with image sequences from the production pose/placement/effects code. */
final class GpuPlaybackReview {
    private GpuPlaybackReview() { }

    static void verify(GpuUnitModels library, MekTileset tileset, Entity atlas) {
        var selection = UnitModelSelection.capture(atlas, -1, false, tileset);
        var model = library.get(selection, atlas.getId());
        var unit = unit(atlas, selection);
        try (var renderer = new ReviewRenderer()) {
            movementFrames(renderer, model, unit, false);
            postureFrames(renderer, library, tileset, atlas);
            attacks(renderer, library, model, unit);
            var members = new ArrayList<Entity>();
            var armor = new BattleArmor();
            armor.setSquadSize(6);
            for (int i = 1; i <= 6; i++) { armor.initializeInternal(1, i); }
            members.add(armor);
            var infantry = new ConvInfantry();
            infantry.initializeInternal(28, ConvInfantry.LOC_INFANTRY);
            members.add(infantry);
            members.add(new QuadMek());
            members.add(new TripodMek());
            int id = 9100;
            for (var entity : members) {
                entity.setId(id++);
                if (entity instanceof Mek) {
                    for (int i = 0; i < entity.locations(); i++) { entity.initializeInternal(10, i); }
                    entity.setWeight(50);
                }
                var selected = UnitModelSelection.capture(entity, -1, false, tileset);
                var body = library.get(selected, entity.getId());
                measureFeet(body, unit(entity, selected));
                var family = UnitFamilyScale.forFamily(body.rigs().getFirst().family());
                withFamilyScale(family, () -> measureFeet(body, unit(entity, selected)));
                // A smaller body takes shorter, quicker steps: the measurement must follow it down as well as up.
                withFamilyScale(family, .5f, 1, () -> measureFeet(body, unit(entity, selected)));
                if (entity instanceof BattleArmor) {
                    groupJumpFrames(renderer, body, unit(entity, selected));
                }
            }
            infantry.setId(9200);
            infantry.setMovementMode(EntityMovementMode.WHEELED);
            var selected = UnitModelSelection.capture(infantry, -1, false, tileset);
            var transport = library.get(selected, infantry.getId());
            measureVehicles(transport, unit(infantry, selected));
            movementFrames(renderer, transport, unit(infantry, selected), true);
            GpuInfantryPlaybackReview.verify(library, tileset);
            withFamilyScale(UnitFamilyScale.INFANTRY, () -> {
                measureVehicles(transport, unit(infantry, selected));
                GpuInfantryPlaybackReview.verify(library, tileset);
            });
            var original = BoardGeometry.tuning();
            try {
                BoardGeometry.tune(new BoardGeometry.Tuning(original.hexScale(), 1, original.unitHeightScale(),
                      original.levelHeight(), original.gridShade(), original.multiHexUnitScale()));
                GpuInfantryPlaybackReview.verify(library, tileset);
            } finally {
                BoardGeometry.tune(original);
            }
        }
    }

    private static void withFamilyScale(UnitFamilyScale family, Runnable review) {
        withFamilyScale(family, 1.25f, 1.4f, review);
    }

    private static void withFamilyScale(UnitFamilyScale family, float sizeFactor, float heightFactor, Runnable review) {
        float size = family.UNIT_SCALE, height = family.HEIGHT_SCALE;
        try {
            family.UNIT_SCALE = size * sizeFactor;
            family.HEIGHT_SCALE = height * heightFactor;
            review.run();
        } finally {
            family.UNIT_SCALE = size;
            family.HEIGHT_SCALE = height;
        }
    }

    private static void postureFrames(ReviewRenderer renderer, GpuUnitModels library, MekTileset tileset, Entity atlas) {
        ProneCause original = atlas.getProneCause();
        try {
            for (ProneCause cause : List.of(ProneCause.VOLUNTARY, ProneCause.FORCED, ProneCause.NONE)) {
                atlas.setProne(cause);
                var selection = UnitModelSelection.capture(atlas, -1, false, tileset);
                var model = library.get(selection, atlas.getId());
                var unit = unit(atlas, selection);
                var from = unit.location().withProneCause(cause == ProneCause.NONE ? ProneCause.FORCED : ProneCause.NONE);
                var to = unit.location().withProneCause(cause);
                var motion = new UnitMotion(from);
                motion.append(List.of(from, to), EntityMovementType.MOVE_NONE, 0);
                var instance = new GpuUnitInstance(model.instance.model);
                var animator = new UnitAnimator();
                for (int frame = 0; frame <= 8; frame++) {
                    motion.advance(frame == 0 ? 0 : UnitMotion.POSTURE_SECONDS / 8, 1);
                    animator.apply(model, instance.pose(), unit, motion.sample(), 0, 0, false, 0);
                    model.place(instance.pose(), renderer.camera.up, motion.position(), 0, unit);
                    renderer.frame(List.of(instance), motion.position(), null);
                }
                assertEquals(cause, motion.sample().proneCause());
                assertFalse(motion.isMoving());
            }
        } finally {
            atlas.setProne(original);
        }
    }

    private static void groupJumpFrames(ReviewRenderer renderer, GpuUnitModel model, BoardScene.Unit unit) {
        var start = new BoardScene.Waypoint(new Coords(2, 3), 0, 0);
        var motion = new UnitMotion(start);
        motion.append(List.of(start, unit.location()), EntityMovementType.MOVE_JUMP, 2, false, 2, 6);
        var instance = new GpuUnitInstance(model.instance.model);
        var animator = new UnitAnimator();
        var jets = new GpuJumpJets();
        int frames = (int) Math.ceil((motion.remainingSeconds() / UnitMotion.Speed.NORMAL.rate + 1) * 24);
        boolean mixedTakeoff = false, mixedLanding = false;
        try {
            for (int frame = 0; frame <= frames; frame++) {
                motion.advance(frame == 0 ? 0 : 1.0 / 24, UnitMotion.Speed.NORMAL.rate);
                var sample = motion.sample();
                animator.apply(model, instance.pose(), unit, sample, frame / 48f, 1f / 48, false, 0);
                model.place(instance.pose(), renderer.camera.up, motion.position(), 0, unit);
                jets.beginFrame();
                jets.update("stagger-review", model, instance.pose(), unit, sample);
                jets.endFrame();
                int flying = 0;
                for (var rig : model.rigs()) {
                    var member = sample.member(unit.id(), rig.container());
                    if (member.jets() != null) { flying++; }
                    if (!member.moving()) {
                        var bounds = UnitBounds.subtree(instance.getNode(rig.container()));
                        float floor = new Vector3(0, 0, bounds.min.z).mul(instance.transform).z;
                        assertEquals(.5f, floor, .02f, "Waiting/landed suits remain on the ground while other suits fly");
                    }
                }
                assertEquals(flying * 2, jets.emitterCount(), "Each suit's nozzles follow its own takeoff and landing");
                if (flying > 0 && flying < 6) {
                    mixedTakeoff |= sample.progress() < .5f;
                    mixedLanding |= sample.progress() > .5f;
                }
                renderer.frame(List.of(instance), new Vector3(motion.position().x, motion.position().y, 0),
                      null, jets);
            }
            assertTrue(mixedTakeoff && mixedLanding, "The native reel must include staggered departures and arrivals");
            assertEquals(0, jets.emitterCount());
            var skipped = new GpuUnitInstance(model.instance.model);
            new UnitAnimator().apply(model, skipped.pose(), unit, UnitMotion.Sample.STILL, 0, 0, true, 0);
            for (var rig : model.rigs()) {
                assertEquals(skipped.getNode(rig.container()).translation, instance.getNode(rig.container()).translation);
                assertEquals(skipped.getNode(rig.container()).rotation, instance.getNode(rig.container()).rotation);
            }
            motion.append(List.of(start, unit.location()), EntityMovementType.MOVE_JUMP, 2, false, 2, 6);
            motion.advance(.08, 1);
            animator.apply(model, instance.pose(), unit, motion.sample(), 1, .08f, false, 0);
            motion.finish();
            animator.apply(model, instance.pose(), unit, motion.sample(), 1, 0, true, 0);
            for (var rig : model.rigs()) {
                assertEquals(skipped.getNode(rig.container()).translation, instance.getNode(rig.container()).translation,
                      "Skipping during staggered takeoff clears every child's temporary offset");
                assertEquals(skipped.getNode(rig.container()).rotation, instance.getNode(rig.container()).rotation);
            }
        } finally {
            jets.dispose();
        }
    }

    private static void measureVehicles(GpuUnitModel model, BoardScene.Unit unit) {
        var instance = new GpuUnitInstance(model.instance.model);
        var animator = new UnitAnimator();
        var camera = new OrthographicCamera();
        var motion = new UnitMotion(new BoardScene.Waypoint(new Coords(2, 5), 0, 0));
        var previousPosition = new HashMap<String, Vector3>();
        var previousAngle = new HashMap<String, Float>();
        float driven = 0, rolled = 0;
        // Two consecutive routes exercise opposite approach directions, parking, and per-event wheel accumulation.
        for (int trip = 0; trip < 2; trip++) {
            var start = new BoardScene.Waypoint(new Coords(2, trip == 0 ? 5 : 1), 0, 0);
            var finish = new BoardScene.Waypoint(new Coords(2, trip == 0 ? 1 : 5), 0, 0);
            motion.append(List.of(start, finish), EntityMovementType.MOVE_WALK, 0, true, 4);
            float dt = (float) (motion.remainingSeconds() / 600);
            for (int frame = 0; frame < 600; frame++) {
                motion.advance(frame == 0 ? 0 : dt, 1);
                var sample = motion.sample();
                animator.apply(model, instance.pose(), unit, sample, frame * dt, dt, false, 0);
                model.place(instance.pose(), camera.up, motion.position(), 0, unit);
                for (var rig : model.rigs()) {
                    var container = instance.getNode(rig.container());
                    if (rig.trooper()) {
                        if (sample.boarding().stage() == UnitMotion.Stage.DRIVE) {
                            assertFalse(UnitBounds.subtree(container).isValid(), "Passengers remain inside until parking completes");
                        }
                        continue;
                    }
                    var wheelId = rig.joints().entrySet().stream().filter(entry -> entry.getKey().startsWith("wheel-"))
                          .findFirst().orElseThrow().getValue();
                    var wheel = GpuUnitInstance.find(container.getChildren(), wheelId);
                    var restWheel = GpuUnitInstance.find(model.instance.getNode(rig.container()).getChildren(), wheelId);
                    float radius = UnitBounds.subtree(restWheel).getDepth() * .5f * model.horizontalScale(unit);
                    float angle = wheel.rotation.getAngleAround(Vector3.X);
                    var position = container.globalTransform.getTranslation(new Vector3()).mul(instance.transform);
                    var previous = previousPosition.put(rig.container(), position);
                    Float rotation = previousAngle.put(rig.container(), angle);
                    if (frame > 0 && previous != null) {
                        float distance = position.dst(previous);
                        float rolling = Math.abs(UpperBodyTurn.shortestTurn(angle - rotation))
                              * com.badlogic.gdx.math.MathUtils.degreesToRadians * radius;
                        if (sample.boarding().stage() == UnitMotion.Stage.UNLOAD) {
                            assertEquals(0, distance, .02f, "Vehicles remain parked while troops unload");
                        } else {
                            driven += distance;
                            rolled += rolling;
                        }
                    }
                }
            }
            motion.advance(dt * 2, 1);
        }
        System.out.println("Transport wheel rolling / actual path distance = " + rolled / driven);
        assertTrue(driven > 100);
        assertEquals(1, rolled / driven, .015f, "Wheel rotation follows the vehicle's curved path, including reversing");
    }

    static BoardScene.Unit unit(Entity entity, BoardScene.UnitModel model) {
        return new BoardScene.Unit(entity.getId(), -1, entity.getShortName(), new BoardScene.Waypoint(new Coords(2, 1), 0, 0),
              null, false, null, 3, false, model, 0);
    }

    static void measureFeet(GpuUnitModel model, BoardScene.Unit unit) {
        for (var rig : model.rigs()) {
            var feet = rig.joints().entrySet().stream().filter(joint -> joint.getKey().endsWith("Foot"))
                  .map(Map.Entry::getValue).toList();
            if (feet.size() < 2) { continue; }
            var instance = new GpuUnitInstance(model.instance.model);
            var animator = new UnitAnimator();
            var start = new BoardScene.Waypoint(new Coords(2, 5), 0, 0);
            var motion = new UnitMotion(start);
            motion.append(List.of(start, unit.location()), EntityMovementType.MOVE_WALK, 0, false, 6,
                  rig.trooper() ? model.rigs().size() : 0);
            var camera = new OrthographicCamera();
            // Strides and foot lift follow the body's size, which unit, family and level tuning all change: sample
            // every body height of the route 40 times, and count a foot as still relative to that height.
            model.place(instance.pose(), camera.up, motion.position(), 0, unit);
            float height = (rig.container() == null ? UnitBounds.world(instance)
                  : UnitBounds.subtree(instance.getNode(rig.container())).mul(instance.transform)).getDepth();
            float route = BoardGeometry.center(start.coords(), 0)
                  .dst(BoardGeometry.center(unit.location().coords(), 0));
            int frames = Math.max(480, (int) Math.ceil(route / height * 40));
            float still = height * .0005f;
            float dt = (float) (motion.remainingSeconds() / frames);
            var previous = new Vector3();
            var previousRoot = new Vector3();
            String previousFoot = "";
            float drift = 0, travel = 0;
            for (int frame = 0; frame < frames; frame++) {
                motion.advance(dt, 1);
                animator.apply(model, instance.pose(), unit, motion.sample(), frame * dt, dt, false, 0);
                model.place(instance.pose(), camera.up, motion.position(), 0, unit);
                var container = rig.container() == null ? instance.nodes : instance.getNode(rig.container()).getChildren();
                Vector3 planted = null;
                String supporting = "";
                for (String foot : feet) {
                    var position = GpuUnitInstance.find(container, foot).globalTransform.getTranslation(new Vector3()).mul(instance.transform);
                    if (planted == null || position.z < planted.z) { planted = position; supporting = foot; }
                }
                var individual = motion.sample().member(unit.id(), rig.container());
                var memberOrigin = rig.container() == null ? instance.transform.getTranslation(new Vector3())
                      : instance.getNode(rig.container()).globalTransform.getTranslation(new Vector3()).mul(instance.transform);
                if (frame > 0 && individual.progress() > .15f && individual.progress() < .85f
                      && supporting.equals(previousFoot) && Math.abs(planted.z - previous.z) < still) {
                    drift += (float) Math.hypot(planted.x - previous.x, planted.y - previous.y);
                    travel += (float) Math.hypot(memberOrigin.x - previousRoot.x, memberOrigin.y - previousRoot.y);
                }
                previous.set(planted);
                previousRoot.set(memberOrigin);
                previousFoot = supporting;
            }
            System.out.println(rig.type() + " " + rig.container() + " foot drift / travel = " + drift / travel);
            assertTrue(travel > 10 && drift / travel < .08f, rig.type() + " " + rig.container() + " drift ratio " + drift / travel);
        }
    }

    /** Render and check the same reverse-knee contract on each authored body. */
    static void reverseLegFrames(ReviewRenderer renderer, GpuUnitModel model, BoardScene.Unit unit,
          String name, EntityMovementType mode, int speed) {
        var motion = new UnitMotion(unit.location());
        var to = new BoardScene.Waypoint(unit.location().coords().translated(0, 3), 0, 0);
        motion.append(List.of(unit.location(), to), mode, mode == EntityMovementType.MOVE_JUMP ? 3 : 0, false, speed);
        var animator = new UnitAnimator();
        var instance = new GpuUnitInstance(model.instance.model);
        var jets = new GpuJumpJets();
        var originalView = renderer.viewOffset.cpy();
        float dt = (float) motion.remainingSeconds() / 48;
        try {
            for (int frame = 0; frame <= 48; frame++) {
                motion.advance(frame == 0 ? 0 : dt, 1);
                animator.apply(model, instance.pose(), unit, motion.sample(), frame * dt, dt, false, 0);
                model.place(instance.pose(), renderer.camera.up, motion.position(), motion.facing(), unit);
                jets.beginFrame();
                jets.update(name, model, instance.pose(), unit, motion.sample());
                assertTrue(instance.calculateBoundingBox(new com.badlogic.gdx.math.collision.BoundingBox()).isValid());
                for (String leg : List.of("LL", "RL")) {
                    var hip = instance.getNode(leg).globalTransform.getTranslation(new Vector3());
                    var knee = instance.getNode(leg + "-shin").globalTransform.getTranslation(new Vector3());
                    var ankle = instance.getNode(leg + "-foot").globalTransform.getTranslation(new Vector3());
                    var axis = ankle.sub(hip);
                    var projected = hip.cpy().mulAdd(axis, knee.cpy().sub(hip).dot(axis) / axis.len2());
                    assertTrue(knee.y < projected.y, mode + " frame " + frame + ": reverse knee crossed its leg axis");
                }
                renderer.viewOffset.set(originalView);
                renderer.frame(List.of(instance), motion.position(), null, jets);
                renderer.viewOffset.set(180, 0, 43);
                renderer.frame(List.of(instance), motion.position(), null, jets);
            }
        } finally {
            renderer.viewOffset.set(originalView);
            jets.dispose();
        }
    }

    private static void movementFrames(ReviewRenderer renderer, GpuUnitModel model, BoardScene.Unit unit, boolean transports) {
        var corner = unit.location().coords().translated(4, 2);
        var start = new BoardScene.Waypoint(corner.translated(3, 3), 0, 0);
        var motion = new UnitMotion(start);
        motion.append(List.of(start, new BoardScene.Waypoint(corner, 0, 0), new BoardScene.Waypoint(corner, 0, 1),
              new BoardScene.Waypoint(unit.location().coords(), 0, 1), unit.location()), EntityMovementType.MOVE_WALK, 0, transports, 4);
        var instance = new GpuUnitInstance(model.instance.model);
        var animator = new UnitAnimator();
        double duration = motion.remainingSeconds() / UnitMotion.Speed.NORMAL.rate + UnitPlayback.COMPLETION_HOLD_SECONDS;
        int frames = (int) Math.ceil(duration * 24);
        for (int frame = 0; frame <= frames; frame++) {
            motion.advance(frame == 0 ? 0 : 1.0 / 24, UnitMotion.Speed.NORMAL.rate);
            animator.apply(model, instance.pose(), unit, motion.sample(), frame / 48f, 1f / 48, false, 0);
            model.place(instance.pose(), renderer.camera.up, motion.position(), motion.facing(), unit);
            renderer.frame(List.of(instance), motion.position(), null);
        }
    }

    private static void attacks(ReviewRenderer renderer, GpuUnitModels library, GpuUnitModel model, BoardScene.Unit unit) {
        var attacker = new GpuUnitInstance(model.instance.model);
        var target = new ModelInstance(model.instance.model);
        var victimPose = GpuUnitInstance.pose(target);
        var animator = new UnitAnimator();
        var victim = new BoardScene.Unit(unit.id() + 1, -1, "Target", new BoardScene.Waypoint(new Coords(2, 0), 0, 3),
              null, false, null, 3, false, unit.model(), 0);
        var origin = BoardGeometry.center(unit.location().coords(), 0);
        model.place(victimPose, renderer.camera.up, BoardGeometry.center(victim.location().coords(), 0), 180, victim);
        var effects = new GpuAttackEffects();
        try {
            int index = model.equipment().stream().filter(binding -> binding.emitters().stream()
                  .anyMatch(emitter -> "laser".equals(emitter.effect()))).findFirst().orElseThrow().index();
            for (var kind : List.of(ResolvedAttack.Kind.SHOT, ResolvedAttack.Kind.PUNCH, ResolvedAttack.Kind.KICK,
                  ResolvedAttack.Kind.PUSH, ResolvedAttack.Kind.CLUB)) {
                int location = kind == ResolvedAttack.Kind.KICK ? Mek.LOC_LEFT_LEG : Mek.LOC_LEFT_ARM;
                var result = new ResolvedAttack(UUID.randomUUID(), kind,
                      new UnitLocation(unit.id(), unit.location().coords(), 0, 0, 0),
                      new UnitLocation(victim.id(), victim.location().coords(), 3, 0, 0), Targetable.TYPE_ENTITY,
                      index, "ISMediumLaser", location, true);
                var combat = new BoardScene.Combat(result, unit, victim, victim.location());
                var attack = new UnitAttack(combat);
                for (int frame = 0; frame < 50; frame++) {
                    attack.seconds = Math.min(attack.duration, frame / 48f);
                    animator.apply(model, attacker.pose(), unit, UnitMotion.Sample.STILL,
                          frame / 48f, 1f / 48, false, 0);
                    animator.attack(model, unit, attack);
                    model.place(attacker.pose(), renderer.camera.up, origin, 0, unit);
                    var center = UnitAttack.center(victimPose, victim.location(), new Vector3());
                    animator.aim(model, unit, attack, center, victimPose);
                    effects.update(attack, library, Map.of(unit.id() + ":-1", attacker, victim.id() + ":-1", target));
                    renderer.frame(List.of(attacker, target), origin.cpy().add(0, BoardGeometry.HEIGHT * .4f, 0), effects);
                }
                if (kind == ResolvedAttack.Kind.SHOT) {
                    attack.seconds = UnitAttack.ANTICIPATION_SECONDS;
                    animator.apply(model, attacker.pose(), unit, UnitMotion.Sample.STILL, 2, 0, true, 0);
                    model.place(attacker.pose(), renderer.camera.up, origin, 0, unit);
                    var binding = model.equipment().stream().filter(attack::fires).findFirst().orElseThrow();
                    var emitter = binding.emitters().getFirst();
                    var muzzle = new Vector3();
                    var direction = new Vector3();
                    emitter.world(attacker.pose(), muzzle, direction);
                    // A shot aims at its own point on the target, where its drawn beam ends, not at a given point.
                    effects.update(attack, library, Map.of(unit.id() + ":-1", attacker, victim.id() + ":-1", target));
                    var aimPoint = effects.emissions(attack).getFirst().target();
                    float originalAlignment = direction.dot(aimPoint.cpy().sub(muzzle).nor());
                    animator.aim(model, unit, attack, aimPoint, victimPose);
                    emitter.world(attacker.pose(), muzzle, direction);
                    assertTrue(direction.dot(aimPoint.cpy().sub(muzzle).nor()) > .97f,
                          "The resting arm must turn its muzzle onto the shot's target; before " + originalAlignment);
                }
                animator.apply(model, attacker.pose(), unit, UnitMotion.Sample.STILL, 2, .1f, false, 0);
                animator.attack(model, unit, null);
                for (var binding : model.equipment()) {
                    assertEquals(model.instance.getNode(binding.node()).translation, attacker.getNode(binding.node()).translation,
                          "Cancelled/completed attacks cannot leave a displaced mount");
                }
            }
        } finally {
            effects.dispose();
        }
    }

    static final class ReviewRenderer implements AutoCloseable {
        final OrthographicCamera camera = new OrthographicCamera(180, 135);
        final Vector3 viewOffset = new Vector3(95, -150, 105);
        final ModelBatch batch = new ModelBatch(GpuUnitShader.provider());
        final ShaderProgram lineShader = GpuGlsl.compile("Playback review lines", "",
              GpuShaderSource.read("scene-lines.vert"), GpuShaderSource.read("scene-lines.frag"));
        final ShapeRenderer lines = new ShapeRenderer(2000, lineShader);
        final Environment light = new Environment();
        final GpuSceneTestOutput output = new GpuSceneTestOutput(640, 480);
        boolean topView;

        ReviewRenderer() {
            camera.near = 1;
            camera.far = 2000;
            light.set(ColorAttribute.createAmbientLight(.65f, .65f, .65f, 1));
            light.add(new DirectionalLight().set(.8f, .8f, .8f, -.3f, -.5f, -1));
        }

        void frame(List<ModelInstance> models, Vector3 origin, GpuAttackEffects effects) {
            frame(models, origin, effects, null);
        }

        void frame(List<ModelInstance> models, Vector3 origin, GpuAttackEffects effects, GpuJumpJets jets) {
            begin();
            camera.position.set(origin);
            if (topView) { camera.position.add(0, 0, 260); }
            else { camera.position.add(viewOffset); }
            camera.up.set(topView ? Vector3.Y : Vector3.Z);
            camera.lookAt(origin.x, origin.y, origin.z + 22);
            camera.update();
            Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
            lines.setProjectionMatrix(camera.combined);
            lines.begin(ShapeRenderer.ShapeType.Line);
            lines.setColor(.33f, .37f, .39f, 1);
            for (int x = 0; x < 6; x++) {
                for (int y = 0; y < 8; y++) {
                    var center = BoardGeometry.center(new Coords(x, y), 0);
                    for (int edge = 0; edge < 6; edge++) {
                        float a = edge * 60 * com.badlogic.gdx.math.MathUtils.degreesToRadians;
                        float b = (edge + 1) * 60 * com.badlogic.gdx.math.MathUtils.degreesToRadians;
                        lines.line(center.x + 42 * (float) Math.cos(a), center.y + 42 * (float) Math.sin(a), 0,
                              center.x + 42 * (float) Math.cos(b), center.y + 42 * (float) Math.sin(b), 0);
                    }
                }
            }
            lines.end();
            batch.begin(camera);
            models.forEach(model -> batch.render(model, light));
            batch.end();
            if (effects != null) { effects.render(camera); }
            if (jets != null) { jets.render(camera); }
            output.display();
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
            output.pixels().end();
        }

        /**
         * How many pixels of the frame last drawn show an effect's light: a PPC's blue, or a medium laser's green
         * (GpuAttackEffects#laserTint: a laser's colour follows its size and family).
         */
        int effectPixels(boolean blue) {
            output.pixels().begin();
            var pixels = Pixmap.createFromFrameBuffer(0, 0, 640, 480);
            output.pixels().end();
            int count = 0;
            for (int y = 0; y < pixels.getHeight(); y++) {
                for (int x = 0; x < pixels.getWidth(); x++) {
                    int color = pixels.getPixel(x, y);
                    int red = color >>> 24, green = color >> 16 & 255, blueLevel = color >> 8 & 255;
                    if (blue ? blueLevel > 170 && blueLevel > red * 1.15f && green > red * 1.1f
                          : green > 180 && green > red * 1.5f && green > blueLevel * 1.5f) { count++; }
                }
            }
            pixels.dispose();
            return count;
        }

        void begin() {
            output.begin(.15f, .19f, .23f, 1);
        }

        @Override
        public void close() {
            output.close();
            lines.dispose();
            lineShader.dispose();
            batch.dispose();
        }
    }
}
