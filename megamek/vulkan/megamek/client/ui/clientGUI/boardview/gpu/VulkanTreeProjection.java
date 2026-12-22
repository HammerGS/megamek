/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.BiFunction;

/**
 * Visibility for distant plants. Project cutouts, normals and depth from the same mesh into each view.
 * Only the mesh UV, material number, vertex tint and coverage travel to the draw. Pigment is sampled in mesh.frag
 * from the same live texture array as the branches. No rendered colour is stored on disk.
 */
final class VulkanTreeProjection {
    private static final int COLUMNS = 8;
    private static final float[] ELEVATIONS = { 10, 35.26f, 60, 90 };
    static final int FRAME = 48;
    static final int WIDTH = COLUMNS * FRAME;
    static final int HEIGHT = ELEVATIONS.length * FRAME;
    private static final int SAMPLES = 2;
    private static final int SIDE = FRAME * SAMPLES;
    private static final int STRIDE = RigidGlb.STRIDE;

    // The largest visible impostor is 24 pixels across. Its depth, coverage and vertex light are supersampled.
    final float[] addresses = new float[WIDTH * HEIGHT / 4];
    final byte[] attributes = new byte[WIDTH * HEIGHT * 4];
    final byte[] shape = new byte[WIDTH * HEIGHT * 4];
    private final float[] vertices;
    private final int[] indices;
    private final float[] x, y, depth;
    private final int[] part;
    private final ByteBuffer[] opacity;
    private final int[] threshold, mip;
    private final float[] z = new float[SIDE * SIDE];
    private final int[] address = new int[SIDE * SIDE];
    private final float[] nx = new float[SIDE * SIDE], ny = new float[SIDE * SIDE], nz = new float[SIDE * SIDE];
    private final float[] red = new float[SIDE * SIDE], green = new float[SIDE * SIDE], blue = new float[SIDE * SIDE];

    VulkanTreeProjection(VulkanModel mesh, VulkanModel quad, BiFunction<VulkanModel.Material, Integer, ByteBuffer> cutout) {
        vertices = mesh.vertices().clone();
        indices = mesh.indices();
        int count = vertices.length / STRIDE;
        x = new float[count];
        y = new float[count];
        depth = new float[count];
        part = new int[count];
        int finishes = mesh.ranges().size();
        if (finishes > 4) { throw new IllegalArgumentException("Tree needs more than four far finishes"); }
        opacity = new ByteBuffer[finishes];
        threshold = new int[finishes];
        mip = new int[finishes];
        float radius = Math.abs(quad.vertices()[0]);
        float centre = quad.vertices()[2];
        for (int i = 0; i < finishes; i++) {
            var range = mesh.ranges().get(i);
            var material = range.material();
            Arrays.fill(part, range.first(), range.end(), i);
            if (material.alphaCutoff() > 0) {
                // Overlapping sprays use the last whole mesh mip (mesh.frag caps it at 4.5).
                // Keep full-resolution pigment addresses even when testing filtered coverage.
                mip[i] = VulkanTextures.colorKind(material) == ColorMipmaps.Kind.CANOPY ? 4 : 0;
                opacity[i] = cutout.apply(material, mip[i]);
                threshold[i] = (int) (material.alphaCutoff() * 255);
            }
            if (material.card() != null) {
                material.card().apply(vertices, range.first() * STRIDE + 10, range.end() * STRIDE, STRIDE);
            }
            for (int v = range.first() * STRIDE; v < range.end() * STRIDE; v += STRIDE) {
                vertices[v + 2] -= centre;
                for (int c = 0; c < 3; c++) { vertices[v + c + 6] *= material.baseColor()[c]; }
            }
        }
        for (int row = 0; row < ELEVATIONS.length; row++) {
            for (int column = 0; column < COLUMNS; column++) {
                frame(row, column, SIDE / (2 * radius));
            }
        }
    }

    /** Match impostor-frames.glsl, including the direction of increasing V. */
    private void frame(int row, int column, float scale) {
        double azimuth = column * (Math.TAU / COLUMNS);
        double elevation = Math.toRadians(ELEVATIONS[row]);
        float ca = (float) Math.cos(azimuth), sa = (float) Math.sin(azimuth);
        float ce = (float) Math.cos(elevation), se = (float) Math.sin(elevation);
        for (int i = 0, v = 0; i < x.length; i++, v += STRIDE) {
            float forward = ca * vertices[v] + sa * vertices[v + 1];
            x[i] = SIDE * .5f + scale * (ca * vertices[v + 1] - sa * vertices[v]);
            y[i] = SIDE * .5f + scale * (se * forward - ce * vertices[v + 2]);
            depth[i] = ce * forward + se * vertices[v + 2];
        }
        Arrays.fill(z, Float.NEGATIVE_INFINITY);
        for (int i = 0; i < indices.length; i += 3) { triangle(indices[i], indices[i + 1], indices[i + 2]); }
        for (int j = 0; j < FRAME; j++) {
            for (int i = 0; i < FRAME; i++) {
                int left = column * FRAME + i, top = row * FRAME + j;
                int output = (top * WIDTH + left) * 4;
                int texel = (top / 2) * (WIDTH / 2) + left / 2;
                int at = (j * SIDE + i) * SAMPLES;
                int covered = 0;
                float r = 0, g = 0, b = 0, sx = 0, sy = 0, sz = 0, d = 0;
                for (int k = 0; k < SAMPLES * SAMPLES; k++) {
                    int sample = at + (k / SAMPLES) * SIDE + k % SAMPLES;
                    if (z[sample] == Float.NEGATIVE_INFINITY) { continue; }
                    r += red[sample];
                    g += green[sample];
                    b += blue[sample];
                    sx += nx[sample];
                    sy += ny[sample];
                    sz += nz[sample];
                    d += z[sample];
                    covered++;
                    // A discrete mesh address must never interpolate across leaf UV seams.
                    addresses[texel] = address[sample] + 1;
                }
                // Empty samples contribute zero. The fragment divides by filtered coverage after mip sampling.
                float weight = 1f / (SAMPLES * SAMPLES);
                shape[output] = (byte) (128 + Math.round(127 * sx * weight));
                shape[output + 1] = (byte) (128 + Math.round(127 * sy * weight));
                shape[output + 2] = (byte) (128 + Math.round(127 * sz * weight));
                shape[output + 3] = (byte) Math.clamp(Math.round(128 + 255 * d * weight * scale / SIDE), 0, 255);
                if (covered > 0) {
                    attributes[output] = (byte) ColorMipmaps.srgbCode(r / covered);
                    attributes[output + 1] = (byte) ColorMipmaps.srgbCode(g / covered);
                    attributes[output + 2] = (byte) ColorMipmaps.srgbCode(b / covered);
                    attributes[output + 3] = (byte) Math.round(255f * covered / (SAMPLES * SAMPLES));
                }
            }
        }
    }

    private void triangle(int a, int b, int c) {
        int finish = part[a];
        int shift = mip[finish], side = VulkanTextures.SIZE >> shift;
        int av = a * STRIDE, bv = b * STRIDE, cv = c * STRIDE;
        TreeSamples.triangle(SIDE, x[a], y[a], x[b], y[b], x[c], y[c], (sample, u, v, w) -> {
            float distance = u * depth[a] + v * depth[b] + w * depth[c];
            if (distance <= z[sample]) { return; }
            int s = TreeSamples.coordinate(u * vertices[av + 10] + v * vertices[bv + 10] + w * vertices[cv + 10],
                  VulkanTextures.SIZE);
            int t = TreeSamples.coordinate(u * vertices[av + 11] + v * vertices[bv + 11] + w * vertices[cv + 11],
                  VulkanTextures.SIZE);
            if (opacity[finish] != null) {
                int texel = (t >> shift) * side + (s >> shift);
                if ((opacity[finish].get(texel * 4 + 3) & 255) <= threshold[finish]) { return; }
            }
            z[sample] = distance;
            address[sample] = (finish * VulkanTextures.SIZE + t) * VulkanTextures.SIZE + s;
            nx[sample] = u * vertices[av + 3] + v * vertices[bv + 3] + w * vertices[cv + 3];
            ny[sample] = u * vertices[av + 4] + v * vertices[bv + 4] + w * vertices[cv + 4];
            nz[sample] = u * vertices[av + 5] + v * vertices[bv + 5] + w * vertices[cv + 5];
            red[sample] = u * vertices[av + 6] + v * vertices[bv + 6] + w * vertices[cv + 6];
            green[sample] = u * vertices[av + 7] + v * vertices[bv + 7] + w * vertices[cv + 7];
            blue[sample] = u * vertices[av + 8] + v * vertices[bv + 8] + w * vertices[cv + 8];
        });
    }
}
