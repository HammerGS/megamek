/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.Vector3;

/** Triangle fixtures with real CPU bounds for placement, picking and visibility tests. */
final class UnitTestGeometry {
    private UnitTestGeometry() { }

    static UnitPose.Part triangle() {
        return triangle(new float[] { 0, 0, 0, 1, 0, 0, 0, 1, 0 });
    }

    static UnitPose.Part bounded(Vector3 center, Vector3 half) {
        return triangle(new float[] {
              center.x - half.x, center.y - half.y, center.z - half.z,
              center.x + half.x, center.y + half.y, center.z + half.z,
              center.x + half.x, center.y - half.y, center.z });
    }

    private static UnitPose.Part triangle(float[] vertices) {
        var mesh = new UnitGeometry(vertices, new short[] { 0, 1, 2 }, 3, 0, -1, -1, -1);
        var finish = new UnitGeometry.Finish(1, 1, 1, 1, 0, .85f, 0, null);
        return new UnitPose.Part(new UnitGeometry.Range(mesh, 0, 3), new UnitGeometry.Material("paint", finish));
    }
}
