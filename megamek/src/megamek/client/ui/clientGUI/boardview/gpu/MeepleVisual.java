/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/** Token-only geometry, paint and attachment points. Shared renderers still own buffers, textures and effects. */
final class MeepleVisual {
    static final String ROOT = "meeple";
    static final String ARTWORK = "meeple-artwork";
    static final float HEIGHT = 32;
    /** The depth interval reserved for flat artwork by the tactical Vulkan shader. */
    static final float ICON_DEPTH = .001f;
    /** How bright the token's plain underside is, as a share of its walls' colour. */
    private static final float UNDERSIDE = .4f;
    // Reuse the four body overlays, limiting coverage so even heavy damage preserves the player's camouflage.
    static final float DAMAGE_OPACITY = .5f;
    private MeepleVisual() { }

    static boolean isMeeple(UnitPose instance) {
        return instance != null && instance.joint(ROOT) != null;
    }

    static Vector3 nozzle(BoundingBox bounds, Matrix4 placement, int side) {
        return new Vector3(bounds.getCenterX() + side * bounds.getWidth() * .18f, bounds.getCenterY(), bounds.min.z)
              .mul(placement);
    }

    /** Rock about the grip, rather than letting a swarmer drift across the carrier's surface. */
    static void swarm(Matrix4 socket, Vector3 suitSize, float clock, int id, float grip, boolean meepleHost) {
        float pulse = Math.max(0, MathUtils.sin(clock * 7 + id)) * 5 * grip;
        var orientation = socket.getRotation(new Quaternion(), true).nor();
        var scale = socket.getScale(new Vector3());
        var reach = new Vector3(0, suitSize.z * (meepleHost ? .25f : .34f), suitSize.z * .55f);
        var anchor = socket.getTranslation(new Vector3()).add(reach.cpy().mul(orientation));
        orientation.mul(new Quaternion(Vector3.X, pulse));
        socket.set(anchor.sub(reach.mul(orientation)), orientation, scale);
    }

    /** Placement, picking and the token upload share the same normalized contour geometry. */
    static UnitPose build(BoardScene.Pixels pixels) {
        var pose = new UnitPose();
        var root = new UnitPose.Joint(ROOT);
        pose.roots.add(root);
        var cutout = GpuStandee.build(pixels, HEIGHT);
        if (cutout != null) {
            var rgb = cutout.paint();
            root.parts.add(part(ARTWORK, cutout.front(), 1, 1, 1));
            root.parts.add(part("paint", cutout.walls(), rgb[0], rgb[1], rgb[2]));
            root.parts.add(part("underside", cutout.back(), rgb[0] * UNDERSIDE, rgb[1] * UNDERSIDE, rgb[2] * UNDERSIDE));
        }
        return pose;
    }

    private static UnitPose.Part part(String id, GpuStandee.Part part, float red, float green, float blue) {
        var geometry = new UnitGeometry(part.vertices(), part.indices(), GpuStandee.STRIDE, 0, 3, 6, -1);
        var finish = new UnitGeometry.Finish(red, green, blue, 1, 0, .85f, 0, null);
        return new UnitPose.Part(new UnitGeometry.Range(geometry, 0, part.indices().length),
              new UnitGeometry.Material(id, finish));
    }

    /** Both caps have the same outline. Only the lower visible one can touch the ground. */
    static float bottom(UnitPose.Joint root, Matrix4 placement) {
        if (root.parts.isEmpty()) { return 0; }
        var m = placement.val;
        float x = m[Matrix4.M20], y = m[Matrix4.M21], z = m[Matrix4.M22];
        var underside = root.parts.getLast();
        var face = (z > 0 && underside.enabled() ? underside : root.parts.getFirst()).range;
        // Upright, or lying flat on one edge, a single extent suffices. During a roll a box
        // corner can be empty space far outside the cutout, leaving the figure floating.
        if (x == 0 || y == 0) {
            return x * face.center.x + y * face.center.y + z * face.center.z
                  - Math.abs(x) * face.halfExtents.x - Math.abs(y) * face.halfExtents.y;
        }
        return UnitBounds.Floor.project(face, x, y, z);
    }

    /** Actual alpha-contour grips: friendly riders use the rear, hostile swarmers the front. */
    static Matrix4 socket(UnitPose host, int index, boolean hostile, Matrix4 suit, Vector3 suitSize,
          UnitPicking picking) {
        var bounds = host.local(new BoundingBox(), new Vector3());
        var center = bounds.getCenter(new Vector3());
        float sign = hostile ? 1 : -1;
        var frame = host.transform;
        float slot = (index % 3 - 1) * .25f;
        var target = new Vector3(center.x + slot * bounds.getWidth(), center.y,
              bounds.min.z + bounds.getDepth() * (index < 3 ? .8f : .45f)).mul(frame);
        var origin = new Vector3(center.x + slot * bounds.getWidth(), center.y + sign * bounds.getHeight() * 2,
              bounds.min.z + bounds.getDepth() * (index < 3 ? .8f : .45f)).mul(frame);
        var ray = new Ray(origin, target.cpy().sub(origin).nor());
        float distance = picking.distance(host, ray);
        var point = target;
        if (Float.isFinite(distance)) { point.set(origin).mulAdd(ray.direction, (float) Math.sqrt(distance)); }
        else {
            var surface = picking.surface(host, "*", origin, index + (hostile ? 71 : 13));
            if (surface != null) { surface.world(host, point); }
        }
        var turn = frame.getRotation(new Quaternion(), true).nor().mul(new Quaternion(Vector3.Z, hostile ? 180 : 0));
        point.add(new Vector3(0, -suitSize.z * .25f, -suitSize.z * .55f).mul(turn));
        return new Matrix4(point, turn, suit.getScale(new Vector3()));
    }
}
