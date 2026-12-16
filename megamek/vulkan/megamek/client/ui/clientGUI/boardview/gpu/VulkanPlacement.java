/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.math.Matrix4;

/** Static replacements use the board's existing 16-float record and retain its owner, LOD and paint. */
final class VulkanPlacement {
    // Ordinary structure paint is an exact integer in [-2^24, -1]. Reserve a disjoint pair of exponent
    // ranges so every paint bit survives the affine tag. See board-placement.glsl.
    private static final int AFFINE = 0xcc000000;

    private VulkanPlacement() { }

    static boolean fullPose(float paint) { return paint < -(1 << 24); }

    /** The unmodified source pose packed by GpuTreeInstances.append, before culling writes wind or dissolve. */
    static Matrix4 original(float[] record) {
        var result = new Matrix4().setToTranslation(record[0], record[1], record[2]);
        float horizontal = record[3], x = record[4], y = record[5];
        result.val[Matrix4.M00] = x * Math.abs(horizontal);
        result.val[Matrix4.M10] = y * Math.abs(horizontal);
        result.val[Matrix4.M01] = -y * horizontal;
        result.val[Matrix4.M11] = x * horizontal;
        result.val[Matrix4.M22] = record[6];
        return result;
    }

    /** Replace a static pose. This borrows the unused wind and scatter lanes for the full linear transform. */
    static void place(float[] record, Matrix4 pose) {
        float[] m = pose.val;
        record[0] = m[Matrix4.M03];
        record[1] = m[Matrix4.M13];
        record[2] = m[Matrix4.M23];
        record[3] = m[Matrix4.M00];
        record[4] = m[Matrix4.M10];
        record[5] = m[Matrix4.M20];
        record[6] = m[Matrix4.M01];
        record[8] = m[Matrix4.M11];
        record[9] = m[Matrix4.M21];
        record[10] = m[Matrix4.M02];
        record[11] = m[Matrix4.M12];
        record[14] = m[Matrix4.M22];
        // A positive value marks a swaying crown. It has no paint and stays rigid during a tilted preview.
        if (!fullPose(record[12])) {
            record[12] = Float.intBitsToFloat(AFFINE - Math.min(0, (int) record[12]));
        }
    }
}
