/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import megamek.common.board.HexTile;
import megamek.common.units.EntityMovementType;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

/** Ground support after world placement; the board's existing surfaces remain authoritative. */
final class UnitGroundContact {
    private record Contact(UnitPose.Joint node, Vector3 point, Leg leg) { }

    /** Refit the current stride to the road in each leg's bend plane. Keep the sole parallel to the slope. */
    private static final class Leg {
        final UnitPose.Joint hip, shin, foot;
        final float bend, upper, lower, thighPitch;
        final Vector3 up = new Vector3(), ankle = new Vector3(), along = new Vector3();
        final Quaternion tilt = new Quaternion(), turn = new Quaternion();
        float height, knee, scale;

        static Leg bind(UnitRig rig, String role, UnitPose.Joint foot) {
            if (!rig.mek() || foot.parent == null || foot.parent.parent == null) { return null; }
            for (var chain : UnitRig.LEGS) {
                if (role.equals(chain[2]) && foot.parent.id.equals(rig.joints().get(chain[1]))
                      && foot.parent.parent.id.equals(rig.joints().get(chain[0]))) {
                    var leg = new Leg(foot, rig.kneeDirection(chain[0]));
                    return leg.upper < .001f || leg.lower < .001f ? null : leg;
                }
            }
            return null;
        }

        private Leg(UnitPose.Joint foot, float bend) {
            this.foot = foot;
            shin = foot.parent;
            hip = shin.parent;
            this.bend = bend;
            thighPitch = UnitAnimator.Body.pitch(shin.translation);
            upper = UnitAnimator.Body.pitchLength(shin.translation);
            lower = UnitAnimator.Body.pitchLength(foot.translation);
        }

        void target(Vector3 normal, Vector3 sole, Vector3 position) {
            var frame = foot.globalTransform;
            tilt.setFromCross(up.set(Vector3.Z).unrotate(frame).nor(), ankle.set(normal).unrotate(frame).nor());
            position.set(sole).mul(tilt).mul(frame);
            height = ankle.set(sole).mul(frame).z - position.z;
            scale = hip.globalTransform.getScaleZ();
            up.set(Vector3.Z).unrotate(hip.globalTransform).nor();
            along.set(0, up.z, -up.y).rot(hip.globalTransform).nor();
            float grade = normal.dot(along) / normal.z;
            // Shorten steps along steep grades so the downhill leg can reach without straightening
            // the knee or pulling the pelvis down on each footfall.
            float shift = (position.x * along.x + position.y * along.y) * (1 / (1 + 2 * grade * grade) - 1);
            position.mulAdd(along, shift);
            ankle.set(foot.translation).mul(shin.rotation);
            knee = UnitAnimator.Body.pitch(ankle) - thighPitch;
            ankle.add(shin.translation).mulAdd(along.set(0, up.z, -up.y), shift / scale);
        }

        void place(float pelvis, float weight) {
            // The ankle cannot fold all the way up into its hip.
            float above = -(ankle.y * up.y + ankle.z * up.z);
            float raise = Math.min((height - pelvis) / scale, above - .25f * (upper + lower));
            ankle.mulAdd(up, raise);
            var target = UnitAnimator.reach(upper, lower, ankle.y, -ankle.z, bend);
            float hipTurn = (target.hip() - thighPitch) * weight;
            float kneeTurn = (target.knee() - knee) * weight;
            hip.rotation.mul(turn.set(Vector3.X, hipTurn));
            shin.rotation.mul(turn.set(Vector3.X, kneeTurn));
            foot.rotation.mulLeft(turn.set(Vector3.X, -hipTurn - kneeTurn)).mul(turn.idt().slerp(tilt, weight));
        }
    }

    private record Body(UnitRig rig, UnitPose.Joint root, BoundingBox bounds, List<Contact> contacts) { }
    private final UnitPose instance;
    private final BoardSurface.Cache surfaces;
    private final List<Body> bodies = new ArrayList<>();

    UnitGroundContact(UnitPose instance, UnitPose rest, List<UnitRig> rigs, BoardSurface.Cache surfaces) {
        this.instance = instance;
        this.surfaces = surfaces;
        for (var rig : rigs) {
            if (!(rig.mek() || rig.trooper() || rig.transport() || "vehicle-v1".equals(rig.type()) || "proto-v1".equals(rig.type()))) {
                continue;
            }
            String rootId = rig.joints().get("root");
            var root = instance.joint(rig, rootId);
            var local = new Matrix4();
            var bounds = rest.joint(rig, rootId).bounds(local);
            List<Contact> contacts = new ArrayList<>();
            rig.joints().forEach((role, id) -> {
                if (role.endsWith("Foot")) {
                    var sole = rest.joint(rig, id).bounds(local);
                    var node = instance.joint(rig, id);
                    var point = new Vector3(sole.getCenterX(), sole.getCenterY(), sole.min.z);
                    contacts.add(new Contact(node, point, Leg.bind(rig, role, node)));
                }
            });
            if (contacts.isEmpty()) {
                for (float x : new float[] { bounds.min.x, bounds.max.x }) {
                    for (float y : new float[] { bounds.min.y, bounds.max.y }) {
                        contacts.add(new Contact(root, new Vector3(x, y, bounds.min.z), null));
                    }
                }
            }
            bodies.add(new Body(rig, root, bounds, contacts));
        }
    }

    /**
     * @param parked whether the vehicle body in a container (null: the unit's own) parks in dug ground: a transport at a
     *               vehicle stand, a vehicle in its hex's middle, as in a strongpoint's pit, but not one waiting in the
     *               hide
     */
    boolean apply(BoardScene scene, BoardScene.Unit unit, UnitMotion.Sample motion, float onFeet, Predicate<String> parked) {
        if (unit.sensorContact() || unit.footprint().size() > 1 || motion.airborne(unit)) { return false; }
        boolean changed = false;
        for (var body : bodies) {
            var member = motion.member(unit.id(), body.rig.container());
            if (member.type() == EntityMovementType.MOVE_JUMP || !body.root.visible()) { continue; }
            boolean mek = body.rig.mek();
            if (mek && onFeet == 0) { continue; }
            boolean resting = !member.moving() && motion.boarding() == null;
            // What rests in dug ground, troops, Meks and vehicles parked there, stands on it, below the hex's top (a
            // trench's floor, a vehicle pit's), where the check below would refuse them.
            if (resting && (!vehicle(body) || parked.test(body.rig.container()))
                  && standUpright(body, scene, unit, true)) {
                changed = true;
                continue;
            }
            // The root moves as the knees flex. Measure the road at the placement, independent of that pose.
            var frame = mek ? instance.transform : new Matrix4(instance.transform).mul(body.root.globalTransform);
            var center = new Vector3(0, 0, body.bounds.min.z).mul(frame);
            float ground = UnitLandingSupports.terrain(scene, center.x, center.y, surfaces);
            // A roof, bridge, airborne elevation or unmodelled cliff step is not this unit's ground plane.
            if (!Float.isFinite(ground) || Math.abs(center.z - ground) > 2 * BoardGeometry.hexScale()) { continue; }
            if (resting && body.rig.trooper() && standUpright(body, scene, unit, false)) {
                changed = true;
                continue;
            }
            float span = Math.max(2, Math.min(body.bounds.getWidth(), body.bounds.getHeight()) * .3f);
            // Sample across the road inside its verges, and farther along the stride so the hind
            // feet of a long chassis still see the ramp as its forefeet leave it.
            if (mek) { span = Math.min(span, HexTile.ROAD_HALF_WIDTH * .65f * BoardGeometry.hexScale() / frame.getScaleX()); }
            float right = mek ? member.lateral() : 0, forward = mek ? member.forward() : 1;
            float depth = mek ? 2 * span : span;
            float across = difference(scene, frame, new Vector3(span * forward, -span * right, 0));
            float along = difference(scene, frame, new Vector3(depth * right, depth * forward, 0)) * (span / depth);
            float dx = across * forward + along * right;
            float dy = along * forward - across * right;
            float up = new Vector3(Vector3.Z).rot(frame).z;
            if (!Float.isFinite(dx + dy) || Math.abs(dx) + Math.abs(dy) < .0001f || up <= .0001f) { continue; }
            var normal = new Vector3(-dx / (2 * span * up), -dy / (2 * span * up), 1).nor();
            if (mek) {
                // Fade out on flat ground and on cliff faces. A hard threshold snaps the knees mid-step.
                float weight = onFeet * Math.clamp((normal.z - .45f) / .17f, 0, 1)
                      * Math.clamp((Math.abs(dx) + Math.abs(dy)) / (span * up * .24f), 0, 1);
                if (weight > 0 && placeFeet(body, scene, ground, normal, up, weight)) { changed = true; }
                continue;
            }
            // A rigid contact plane is sufficient for vehicles. Do not tilt against cliff faces.
            if (normal.z < .7f) { continue; }
            body.root.rotation.mul(new Quaternion().setFromCross(Vector3.Z, normal));
            instance.calculateTransforms();
            float lift = Float.NEGATIVE_INFINITY;
            for (var contact : body.contacts) {
                var point = new Vector3(contact.point).mul(contact.node.globalTransform).mul(instance.transform);
                float surface = UnitLandingSupports.terrain(scene, point.x, point.y, surfaces);
                if (Float.isFinite(surface)) { lift = Math.max(lift, surface - point.z); }
            }
            if (Float.isFinite(lift) && Math.abs(lift) <= BoardGeometry.level()) {
                float parentUp = body.root.parent == null ? instance.transform.getScaleZ()
                      : new Vector3(Vector3.Z).rot(body.root.parent.globalTransform).rot(instance.transform).z;
                body.root.translation.z += lift / parentUp;
            }
            instance.calculateTransforms();
            changed = true;
        }
        return changed;
    }

    private boolean placeFeet(Body body, BoardScene scene, float ground, Vector3 normal, float up, float weight) {
        // Lower the hips once with the grade. Following whichever foot is low would bounce
        // the whole body at twice the stride frequency.
        float grade = (float) Math.hypot(normal.x, normal.y);
        float length = Float.POSITIVE_INFINITY;
        var point = new Vector3();
        for (var contact : body.contacts) {
            var leg = contact.leg;
            if (leg == null) { return false; }
            leg.target(normal, contact.point, point);
            point.mul(instance.transform);
            float surface = UnitLandingSupports.terrain(scene, point.x, point.y, surfaces);
            if (!Float.isFinite(surface)) { return false; }
            float reach = (leg.upper + leg.lower) * leg.scale;
            length = Math.min(length, reach);
            float limit = .63f * reach;
            leg.height += Math.clamp((surface - ground) / up, -limit, limit);
        }
        float pelvis = -.32f * grade * length;
        for (var contact : body.contacts) { contact.leg.place(pelvis, weight); }
        body.root.translation.z += pelvis * weight;
        instance.calculateTransforms();
        return true;
    }

    private static boolean vehicle(Body body) {
        return body.rig.transport() || "vehicle-v1".equals(body.rig.type());
    }

    private float difference(BoardScene scene, Matrix4 frame, Vector3 offset) {
        var plus = new Vector3(offset).mul(frame);
        var minus = new Vector3(offset).scl(-1).mul(frame);
        return UnitLandingSupports.terrain(scene, plus.x, plus.y, surfaces) - UnitLandingSupports.terrain(scene, minus.x, minus.y, surfaces);
    }

    /**
     * Stand upright on what is underfoot: after the formation sought a gap, on any boulder left there rather than moving
     * off a rim; or, {@code dug}, on the hex's dug ground, as a trench's floor below its top ({@link BoardGroundCut}). A
     * body without feet there, a vehicle or a meeple, settles its middle onto it, down in a pit or hole whose walls its
     * corners may reach.
     */
    private boolean standUpright(Body body, BoardScene scene, BoardScene.Unit unit, boolean dug) {
        var tile = scene.tile(unit.location().coords());
        BoardSurface surface = tile == null ? null : surfaces.get(scene, tile);
        if (surface == null || (dug ? !surface.dug() : surface.rough.isEmpty())) { return false; }
        List<Vector3> points = new ArrayList<>();
        for (var contact : body.contacts) {
            points.add(new Vector3(contact.point).mul(contact.node.globalTransform).mul(instance.transform));
        }
        if (dug && (vehicle(body) || body.rig.meeple())) {
            Vector3 middle = new Vector3();
            for (Vector3 point : points) { middle.mulAdd(point, 1f / points.size()); }
            points = List.of(middle);
        }
        float lift = Float.NEGATIVE_INFINITY;
        for (Vector3 point : points) {
            float height = dug ? UnitLandingSupports.terrain(scene, point.x, point.y, surfaces)
                  : UnitLandingSupports.ground(scene, point.x, point.y, surfaces);
            if (Float.isFinite(height)) { lift = Math.max(lift, height - point.z); }
        }
        // Up onto a boulder, and in dug ground down to its floor too; never further than a level.
        if (!Float.isFinite(lift) || lift > BoardGeometry.level()
              || (dug ? lift < -BoardGeometry.level() : lift <= .001f)) { return false; }
        float parentUp = body.root.parent == null ? instance.transform.getScaleZ()
              : new Vector3(Vector3.Z).rot(body.root.parent.globalTransform).rot(instance.transform).z;
        if (parentUp <= .0001f) { return false; }
        body.root.translation.z += lift / parentUp;
        instance.calculateTransforms();
        return true;
    }
}
