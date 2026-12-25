/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.UnitRig.LEGS;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleSupplier;

import megamek.common.units.FallSide;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

/**
 * Fit a forced fall to the assembled Mek, including its weapons. The playback clock owns the fall side, turn
 * and timing. Solve for supported joints once from rest so a paused replay, a skipped frame and a unit loaded
 * already prone all have the same pose. Angles are in degrees and clearances are fractions of standing height.
 */
final class MekFall {
    private record Target(UnitPose.Joint joint, Quaternion rotation) { }

    final FallSide side;
    final boolean flatHull;
    private final int lateral;
    private final float height;
    private final List<Target> targets = new ArrayList<>();
    private final Quaternion rotation = new Quaternion();

    MekFall(UnitAnimator.Body body, FallSide side) {
        this.side = side;
        lateral = side == FallSide.RIGHT ? 1 : side == FallSide.LEFT ? -1 : 0;
        height = body.restHeight;
        var root = body.node("root");
        var tipped = new Quaternion(root.rotation).mul(UnitMotion.Posture.tip(side, 90));
        root.rotation.set(tipped);
        flatHull = fit(body, root);
        // Playback supplies the main tip. Keep only the corrections from the neutral, tipped pose.
        for (var joint : body.joints.values()) {
            var node = joint.node();
            var rest = node == root ? tipped : joint.rotation();
            var delta = new Quaternion(rest).conjugate().mul(node.rotation);
            if (Math.abs(delta.w) < .999999f) { targets.add(new Target(node, delta)); }
        }
        body.reset();
    }

    void apply(float amount) {
        for (int i = 0; i < targets.size(); i++) {
            var target = targets.get(i);
            target.joint.rotation.mul(amount >= 1 ? target.rotation : rotation.idt().slerp(target.rotation, amount));
        }
    }

    private boolean fit(UnitAnimator.Body body, UnitPose.Joint root) {
        var upper = new ArrayList<>(root.subtree());
        var lower = new ArrayList<UnitPose.Joint>();
        for (var leg : LEGS) {
            var hip = body.node(leg[0]);
            if (hip != null) { lower.addAll(hip.subtree()); }
        }
        upper.removeAll(lower);
        var chest = new UnitBounds.Floor(List.copyOf(upper));
        var legs = new UnitBounds.Floor(lower);
        var left = body.node("leftArm");
        var right = body.node("rightArm");
        if (left != null) { upper.removeAll(left.subtree()); }
        if (right != null) { upper.removeAll(right.subtree()); }
        var hull = new UnitBounds.Floor(upper);
        root.updateSubtree();
        var box = new BoundingBox().inf();
        var corner = new Vector3();
        for (var joint : upper) { joint.extend(box, corner, joint.globalTransform); }
        boolean flat = box.getDepth() > .75f * height && Math.max(box.getWidth(), box.getHeight()) > .75f * height;
        fold(body, flat);
        root.updateSubtree();

        float ground = hull.height();
        if (!Float.isFinite(ground)) { return flat; }
        var torso = body.node("torso");
        if (!flat && torso != null && left != null && right != null) {
            ground = clearWeapon(torso, left, right, hull, ground);
        }
        // Bend distal joints before moving the whole arm. Keep the original hip and shoulder attachments.
        for (var leg : LEGS) { settle(body.node(leg[0]), ground, 31); }
        settle(body.node("leftForearm"), ground, 28);
        settle(body.node("rightForearm"), ground, 28);
        settle(left, ground, 70);
        settle(right, ground, 70);

        // Pitch the body until legs and upper body carry weight together, then lower unweighted limbs.
        constrain(root, UnitMotion.Posture.tipAxis(side), 44, .68f * height, () -> chest.height() - legs.height());
        ground = Math.min(chest.height(), legs.height());
        settle(left, ground, 45);
        settle(right, ground, 45);
        for (var leg : LEGS) { settle(body.node(leg[0]), ground, 38); }
        return flat;
    }

    /** A long gun can prop up the entire hull. Roll clear only if the lower shoulder also has room. */
    private float clearWeapon(UnitPose.Joint torso, UnitPose.Joint left, UnitPose.Joint right,
          UnitBounds.Floor hull, float ground) {
        float span = Math.abs(left.translation.x - right.translation.x);
        if (torso.globalTransform.val[Matrix4.M23] - ground <= .5f * span + .10f * height) { return ground; }
        var start = new Quaternion(torso.rotation);
        float limit = span > .55f * height ? 35 : 62;
        float best = 0;
        for (int sign = -1; sign <= 1; sign += 2) {
            if (lateral != 0 && sign != lateral) { continue; }
            torso.rotation.set(start).mul(rotation.set(Vector3.Z, sign * limit));
            torso.updateSubtree();
            float level = hull.height();
            float shoulder = Math.min(left.globalTransform.val[Matrix4.M23], right.globalTransform.val[Matrix4.M23]);
            if (Math.min(level, shoulder - .15f * height) > ground + .025f * height) {
                ground = level;
                best = sign * limit;
            }
        }
        torso.rotation.set(start).mul(rotation.set(Vector3.Z, best));
        torso.updateSubtree();
        return ground;
    }

    /** Start inside the leg's authored bend direction and leave travel for the contact pass. */
    private void fold(UnitAnimator.Body body, boolean flat) {
        boolean front = side == FallSide.FRONT;
        if (flat) {
            // A wide, low hull folds about the waist so it rests on a face instead of a narrow rim.
            body.rotate("hips", Vector3.Z, -lateral * 55);
            if (lateral == 0) {
                body.rotate("torso", Vector3.X, front ? 98 : -103);
            } else {
                body.rotate("torso", new Vector3(MathUtils.sinDeg(55), -lateral * MathUtils.cosDeg(55), 0), 97);
            }
        } else {
            body.rotate("hips", Vector3.Z, -lateral * 20);
            body.rotate("torso", Vector3.Z, -lateral * 60);
        }
        for (var leg : LEGS) {
            var thigh = body.node(leg[0]);
            if (thigh == null) { continue; }
            float bend = body.rig.kneeDirection(leg[0]);
            float outward = Math.signum(thigh.translation.x);
            boolean underneath = lateral == outward;
            float hip = lateral == 0 ? (front ? 9 : 20) * bend : (underneath ? -12 : 25) + bend * 18;
            float knee = -bend * (lateral == 0 ? (outward > 0 ? 21 : 32) : underneath ? 32 : 43);
            body.rotate(leg[0], Vector3.Y, lateral == 0 ? -outward * 14 : -lateral * 15);
            for (String role : leg) { body.rotate(role, Vector3.X, body.travelPitch.getOrDefault(role, 0f) * .83f); }
            body.rotate(leg[0], Vector3.X, hip);
            body.rotate(leg[1], Vector3.X, knee);
            body.rotate(leg[2], Vector3.X, -.7f * (hip + knee));
        }
        foldArm(body, "leftArm", "leftForearm", -1, flat);
        foldArm(body, "rightArm", "rightForearm", 1, flat);
    }

    private void foldArm(UnitAnimator.Body body, String arm, String elbow, int sign, boolean flat) {
        boolean below = sign == lateral;
        boolean forward = body.reachesForward(elbow);
        if (flat) {
            body.rotate(arm, Vector3.Y, -sign * (below ? 34 : 47));
            body.rotate(arm, Vector3.X, side == FallSide.REAR ? 22 : 14);
            body.rotate(elbow, Vector3.X, side == FallSide.REAR ? 10 : -9);
        } else if (lateral == 0) {
            body.rotate(arm, Vector3.Y, -sign * (side == FallSide.FRONT ? 29 : 37));
            body.rotate(arm, Vector3.X, side == FallSide.FRONT ? (forward ? -54 : -25) : 8);
            body.rotate(elbow, Vector3.X, forward ? 0 : 16);
        } else {
            body.rotate(arm, Vector3.Z, below ? lateral * 12 : -lateral * 14);
            body.rotate(arm, Vector3.Y, below ? -lateral * 36 : lateral * 37);
            body.rotate(arm, Vector3.X, (below ? 13 : 43) - (forward ? 70 : 0));
            body.rotate(elbow, Vector3.X, forward ? 0 : below ? 7 : 8);
        }
    }

    private void settle(UnitPose.Joint link, float ground, float limit) {
        if (link == null) { return; }
        var floor = new UnitBounds.Floor(link);
        float gap = floor.height() - ground;
        if (!Float.isFinite(gap) || Math.abs(gap) < .008f * height) { return; }
        // Project the torque of gravity about the joint into the link's local frame.
        var center = link.bounds().getCenter(new Vector3());
        var m = link.globalTransform.val;
        float x = center.x - m[Matrix4.M03], y = center.y - m[Matrix4.M13];
        float radius = (float) Math.hypot(x, y);
        if (radius < .01f * height) { return; }
        var axis = new Vector3(x * m[Matrix4.M10] - y * m[Matrix4.M00], x * m[Matrix4.M11] - y * m[Matrix4.M01],
              x * m[Matrix4.M12] - y * m[Matrix4.M02]).nor();
        constrain(link, axis, limit, 1.7f * radius, () -> floor.height() - ground);
    }

    /** Estimate the first angle from the lever arm, then use the measured change in clearance to converge. */
    private void constrain(UnitPose.Joint link, Vector3 axis, float limit, float lever, DoubleSupplier clearance) {
        float error = (float) clearance.getAsDouble();
        if (!Float.isFinite(error) || Math.abs(error) < .005f * height) { return; }
        var start = new Quaternion(link.rotation);
        float angle = 0, previous = 0, delta = 0;
        for (int i = 0; i < 6; i++) {
            float change = (previous - error) * delta > 0 ? error * delta / (previous - error)
                  : MathUtils.atan2(error, lever) * MathUtils.radiansToDegrees;
            float next = Math.clamp(angle + change, -limit, limit);
            if (Math.abs(next - angle) < .1f) { return; }
            link.rotation.set(start).mul(rotation.set(axis, next));
            link.updateSubtree();
            float check = (float) clearance.getAsDouble();
            if (Math.abs(check) > Math.abs(error)) {
                link.rotation.set(start).mul(rotation.set(axis, angle));
                link.updateSubtree();
                return;
            }
            if (Math.abs(check) < .005f * height) { return; }
            previous = error;
            error = check;
            delta = next - angle;
            angle = next;
        }
    }
}
