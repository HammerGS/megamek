/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/** Exterior placement after the carrier's final pose, shared by drawing, shadows, effects and picking. */
final class UnitAttachments {
    private final Map<String, Matrix4> previous = new HashMap<>();
    private final BoardSurface.Cache surfaces;
    private final UnitPicking picking = new UnitPicking();

    UnitAttachments() { this(new BoardSurface.Cache()); }

    UnitAttachments(BoardSurface.Cache surfaces) { this.surfaces = surfaces; }

    void clear() { previous.clear(); picking.clear(); }

    void geometryChanged() { picking.clear(); }

    void place(BoardScene scene, Map<String, GpuUnitInstance> instances, Map<String, UnitAnimator> animators,
          UnitAttachmentMotion motion, Vector3 cameraUp, Map<BoardScene.Unit, Vector3> anchors, float clock) {
        Map<Integer, BoardScene.Unit> units = new HashMap<>();
        scene.units().forEach(unit -> units.put(unit.id(), unit));
        Set<String> retained = new HashSet<>();
        for (var unit : scene.units()) {
            if (unit.sensorContact() || unit.model() == null) { continue; }
            String key = unit.id() + ":" + unit.part();
            var shown = instances.get(key);
            if (shown == null) { continue; }
            var model = shown.visual();
            if (model == null || !(model.infantry() || model.meeple())) { continue; }
            var instance = shown.pose();
            var transition = motion != null && motion.event.entityId() == unit.id() && motion.progress() < 1 ? motion : null;
            var binding = transition == null ? unit.attachment() : transition.boarding()
                  ? transition.event.after().attachment() : transition.event.before().attachment();
            var carrier = binding == null ? null : units.get(binding.carrierId());
            var mount = carrier == null ? null : instances.get(carrier.id() + ":" + carrier.part());
            var host = mount == null ? null : mount.pose();
            var hostModel = mount == null ? null : mount.visual();
            var members = model.meeple() ? java.util.List.of(instance.joint(MeepleVisual.ROOT))
                  : instance.rigs.stream().filter(rig -> rig.container() != null && rig.trooper())
                        .map(rig -> instance.joint(rig.container())).filter(java.util.Objects::nonNull).toList();
            var ground = new Matrix4[members.size()];
            for (int i = 0; i < members.size(); i++) {
                ground[i] = members.get(i).world(new Matrix4());
            }
            var animator = animators.get(key);
            if (animator != null && binding != null && host != null) {
                animator.attachmentPose(binding.hostile(), clock, transition);
            }
            for (int index = 0; index < members.size(); index++) {
                var member = members.get(index);
                String memberKey = key + ":" + member.id;
                retained.add(memberKey);
                Matrix4 destination = ground[index];
                if (binding != null && host != null && hostModel != null) {
                    int slot = member.id.startsWith("trooper-") ? Integer.parseInt(member.id.substring(8)) - 1 : index;
                    Vector3 suitSize = model.restPose().joint(member.id).bounds().getDimensions(new Vector3())
                          .scl(scale(instance.transform));
                    float suitHeight = suitSize.z;
                    Matrix4 socket = hostModel.meeple()
                          ? MeepleVisual.socket(host, slot, binding.hostile(), destination, suitSize, picking)
                          : socket(hostModel, host, slot, binding.hostile(), destination, suitSize);
                    if (model.meeple() && binding.hostile()) {
                        MeepleVisual.swarm(socket, suitSize, clock, unit.id(), transition == null ? 1 : transition.grip(), hostModel.meeple());
                    }
                    if (transition == null) { destination = socket; }
                    else {
                        if (transition.boarding()) { destination = socket; }
                        var landingTile = scene.tile(transition.event.destination().coords());
                        if (transition.event.after() == null && landingTile != null && landingTile.waterDepth() > 0 && !landingTile.frozen()) {
                            destination = destination.cpy().trn(0, 0, -BoardGeometry.level() * .35f
                                  * UnitAttack.smooth((transition.progress() - .65f) / .35f));
                        }
                        var flight = transition.flights.get(memberKey);
                        if (flight == null) {
                            // Travel/landing may finish in this tick. Release from the carrier's current pose,
                            // not a cached world position drawn partway through that earlier movement.
                            Matrix4 origin = !transition.boarding() ? socket.cpy()
                                  : previous.containsKey(memberKey) ? previous.get(memberKey).cpy()
                                        : ground[index].cpy();
                            if (transition.boarding() && !previous.containsKey(memberKey)) {
                                var before = transition.event.before().location();
                                origin.trn(BoardGeometry.center(before.coords(), before.elevation())
                                      .sub(BoardGeometry.center(unit.location().coords(), unit.location().elevation())));
                            }
                            Vector3 from = origin.getTranslation(new Vector3());
                            Vector3 outward = socket.getTranslation(new Vector3()).sub(host.transform.getTranslation(new Vector3()));
                            outward.z = 0;
                            if (outward.isZero(.001f)) { outward.set(slot % 2 == 0 ? -1 : 1, 0, 0); }
                            var bounds = host.world();
                            boolean water = transition.event.release() == BoardScene.Release.WATER;
                            float clearance = transition.thrown() ? Math.max(bounds.getWidth(), bounds.getHeight()) * (water ? .2f : .6f) : 0;
                            // A launch that must cross the hull travels above it, including a destination on the other side.
                            float lift = water ? 0 : transition.thrown() ? Math.max(BoardGeometry.level() * .25f,
                                  bounds.max.z - Math.min(from.z, destination.getTranslation(new Vector3()).z))
                                  : BoardGeometry.level() * .12f;
                            outward.nor();
                            if (!water) {
                                // Raise only this cosmetic arc when the installed terrain crosses its route.
                                var to = destination.getTranslation(new Vector3());
                                for (int sample = 1; sample < 10; sample++) {
                                    float t = sample / 10f, arc = 16 * t * t * (1 - t) * (1 - t);
                                    var point = UnitAttachmentMotion.trajectory(from, to, outward, t, 0, clearance, new Vector3());
                                    float floor = UnitLandingSupports.ground(scene, point.x, point.y, surfaces);
                                    if (Float.isFinite(floor)) {
                                        lift = Math.max(lift, (floor + suitHeight * .3f * MathUtils.sin(t * MathUtils.PI) - point.z) / arc);
                                    }
                                }
                            }
                            flight = new UnitAttachmentMotion.Flight(origin, outward, lift, clearance);
                            transition.flights.put(memberKey, flight);
                        }
                        Matrix4 start = flight.origin();
                        Vector3 from = start.getTranslation(new Vector3()), to = destination.getTranslation(new Vector3());
                        Vector3 position = UnitAttachmentMotion.trajectory(from, to, flight.outward(), transition.progress(), flight.lift(),
                              flight.clearance(), new Vector3());
                        Quaternion turn = rotation(start).slerp(rotation(destination), UnitAttack.smooth(transition.progress()));
                        if (transition.thrown()) {
                            float tumble = MathUtils.sin(transition.progress() * MathUtils.PI);
                            turn.mul(new Quaternion(Vector3.X, (slot % 2 == 0 ? 1 : -1)
                                  * (transition.event.release() == BoardScene.Release.WATER ? 35 : 105) * tumble));
                        }
                        destination = new Matrix4(position, turn, scale(destination));
                    }
                    // A whole token has no parent joint. Keep its rigid world transform intact under nonuniform token scale.
                    if (model.meeple()) { instance.transform.set(destination); }
                    else { setWorld(instance, member, destination); }
                }
                previous.put(memberKey, destination);
            }
            if (binding != null && host != null) {
                // The trooper containers are siblings. Update their descendants together once all grips are placed.
                if (hostModel != null && !model.meeple() && !members.isEmpty()) { instance.calculateTransforms(); }
                anchors.put(unit, model.anchor(instance, cameraUp));
            }
        }
        previous.keySet().retainAll(retained);
    }

    /** Fixed friendly/hostile surfaces avoid moving either squad when the other attaches or leaves. */
    private static Matrix4 socket(GpuUnitModel model, UnitPose host, int index, boolean hostile, Matrix4 suit,
          Vector3 suitSize) {
        UnitRig rig = model.rigs().isEmpty() ? null : model.rigs().getFirst();
        boolean mek = rig != null && rig.mek();
        String role = mek && index < 2 ? index == 0 ? "leftArm" : "rightArm" : mek ? "torso" : "hull";
        if (mek && hostile && index >= 4) { role = index % 2 == 0 ? "leftLeg" : "rightLeg"; }
        if (mek && !"torso".equals(role) && !rig.joints().containsKey(role)) {
            // A quadruped's front legs provide the grips a biped carries on its arms.
            role = (index < 2 ? "F" : "R") + (index % 2 == 0 ? "L" : "R") + "L";
        }
        var restPose = model.restPose();
        var rest = rig == null ? null : restPose.joint(rig.joints().getOrDefault(role, ""));
        var posed = rest == null ? null : host.joint(rest.id);
        boolean fallback = posed == null || !posed.visible();
        if (fallback) {
            rest = restPose.joints().getFirst();
            posed = host.joints().getFirst();
        }
        // All detail levels contribute to the same local socket, regardless of the current zoom.
        var bounds = new BoundingBox().inf();
        var frame = new Matrix4();
        var point = new Vector3();
        for (var part : rest.parts) { part.extend(bounds, point, frame); }
        if (!bounds.isValid()) { bounds = rest.bounds().mul(rest.globalTransform.cpy().inv()); }
        posed.world(frame);
        bounds.getCenter(point);
        // A narrow central torso must still leave space between the two full-sized suits.
        float pairedSpacing = Math.max(bounds.getWidth() * .28f, suitSize.x * .6f / frame.getScaleX());
        float yaw;
        if (hostile && mek) {
            // Fronts of arms, torso and legs leave the riding squad's side/rear grips free.
            if ("torso".equals(role) || fallback) { point.x += pairedSpacing * (index % 2 == 0 ? -1 : 1); }
            point.y = bounds.max.y;
            yaw = 180;
        } else if (hostile) {
            // Vehicles carry riders down their sides; swarmers use three grips at each end.
            float spacing = Math.max(bounds.getWidth() * .3f, suitSize.x * 1.2f / frame.getScaleX());
            point.x += spacing * (index / 2 % 3 - 1);
            point.y = index % 2 == 0 ? bounds.max.y : bounds.min.y;
            yaw = index % 2 == 0 ? 180 : 0;
        } else if (mek && index >= 2 && index < 4) {
            point.x += pairedSpacing * (index % 2 == 0 ? -1 : 1);
            point.y = bounds.min.y;
            yaw = 0;
        } else {
            point.x = index % 2 == 0 ? bounds.min.x : bounds.max.x;
            point.y += bounds.getHeight() * (index / 2 % 3 - 1) * .25f;
            yaw = index % 2 == 0 ? -90 : 90;
        }
        float height = mek ? .72f : .9f;
        if (mek && hostile && index >= 4) { height = .35f; }
        point.z = bounds.min.z + bounds.getDepth() * height;
        point.mul(frame);
        Quaternion orientation = frame.getRotation(new Quaternion(), true).mul(new Quaternion(Vector3.Z, yaw));
        // Container origin is at the boots. Hands reach the socket while the boots brace below it.
        // Strike poses need extra room at the corners beside friendly riders.
        float reach = hostile ? .34f : .22f;
        point.add(new Vector3(0, -suitSize.z * reach, -suitSize.z * .55f).mul(orientation));
        // Keep the suit's own scale; only its attachment frame inherits the animated carrier joint.
        return new Matrix4(point, orientation, suit.getScale(new Vector3()));
    }

    private static void setWorld(UnitPose instance, UnitPose.Joint member, Matrix4 world) {
        Matrix4 parent = instance.transform.cpy();
        if (member.parent != null) { parent.mul(member.parent.globalTransform); }
        Matrix4 local = parent.inv().mul(world);
        local.getTranslation(member.translation);
        member.rotation.set(rotation(local));
        member.scale.set(scale(local));
    }

    /** Remove column scale before extracting rotation: a toppled token has different horizontal/vertical scales. */
    static Quaternion rotation(Matrix4 frame) {
        var scale = scale(frame);
        return frame.cpy().scale(1 / scale.x, 1 / scale.y, 1 / scale.z).getRotation(new Quaternion()).nor();
    }

    static Vector3 scale(Matrix4 frame) {
        return new Vector3(new Vector3(Vector3.X).rot(frame).len(), new Vector3(Vector3.Y).rot(frame).len(),
              new Vector3(Vector3.Z).rot(frame).len());
    }
}
