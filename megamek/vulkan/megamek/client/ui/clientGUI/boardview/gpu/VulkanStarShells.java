/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.util.Arrays;
import java.util.Map;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanEffects;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;

/**
 * Illumination rounds in Vulkan, from {@link GpuStarShells}: each flare's pool of light over the finished opaque scene
 * (flare-pool.frag, baked from flare-light.frag), its parachute, and its smoke wisp, glowing point, halo and rays
 * (starshell.frag) in the effects pass.
 */
final class VulkanStarShells implements AutoCloseable {
    private static final int FLARE_FLOATS = 6;
    private final GpuStarShells shells = new GpuStarShells();
    private final float[] parameters = new float[32];
    private final int[] table = new int[GpuStarShells.MAX_LIGHTS * FLARE_FLOATS];
    private final Matrix4 inverse = new Matrix4();
    private final Vector3 centre = new Vector3();
    private long[] order = new long[0];
    private VulkanComposite pool;
    private VulkanShapes canopies;
    private long revision;
    private int lights, quads;

    void prepare(VulkanDevice gpu, long cache, VulkanTarget target) throws IOException {
        if (pool == null) { pool = new VulkanComposite(gpu, cache, target, shader("fov.vert"), shader("flare-pool.frag")); }
        if (canopies == null) { canopies = VulkanShapes.triangles(gpu, cache, target); }
    }

    void clear() {
        shells.clear();
    }

    /**
     * Follows the scene's flares, as GpuStarShells#update, and queues this frame's pools, parachutes and flares.
     *
     * @param openings where each illumination round that just landed burst, by its target hex
     * @param seconds  the time since the last frame
     * @param daylight 0 at night to 1 in full daylight
     */
    void collect(BoardScene scene, Map<Coords, Vector3> openings, float seconds, Camera camera, float daylight) {
        shells.update(scene, openings, seconds);
        lights = shells.lights(daylight);
        for (int light = 0; light < lights; light++) {
            int at = light * FLARE_FLOATS;
            table[at] = Float.floatToRawIntBits(shells.lightHexes()[light * 3]);
            table[at + 1] = Float.floatToRawIntBits(shells.lightHexes()[light * 3 + 1]);
            table[at + 2] = Float.floatToRawIntBits(shells.lightHexes()[light * 3 + 2]);
            table[at + 3] = Float.floatToRawIntBits(shells.lightCenters()[light * 2]);
            table[at + 4] = Float.floatToRawIntBits(shells.lightCenters()[light * 2 + 1]);
            table[at + 5] = Float.floatToRawIntBits(shells.lightStrengths()[light]);
        }
        if (lights > 0) { revision++; }
        shells.collectFlares(camera, daylight);
        quads = shells.flareQuads();
        if (canopies != null) { canopies(camera); }
    }

    /**
     * The parachutes back to front: their cloth blends over the scene without writing depth, so the far panels must
     * not cover the near ones.
     */
    private void canopies(Camera camera) {
        canopies.clear();
        var cloth = shells.canopies();
        int vertex = GpuFlareCanopies.STRIDE, stride = 3 * vertex, count = cloth.floats() / stride;
        if (count == 0) { return; }
        if (order.length < count) { order = new long[count]; }
        float[] vertices = cloth.vertices();
        for (int triangle = 0; triangle < count; triangle++) {
            int a = triangle * stride, b = a + vertex, c = b + vertex;
            centre.set(vertices[a], vertices[a + 1], vertices[a + 2])
                  .add(vertices[b], vertices[b + 1], vertices[b + 2])
                  .add(vertices[c], vertices[c + 1], vertices[c + 2]).scl(1 / 3f);
            // Positive distances order as their bits do.
            order[triangle] = (long) Float.floatToRawIntBits(centre.dst2(camera.position)) << 32 | triangle;
        }
        Arrays.sort(order, 0, count);
        for (int index = count - 1; index >= 0; index--) {
            canopies.shaded(vertices, (int) order[index] * stride);
        }
    }

    /** Lights the opaque scene under the flares; call outside any pass, before the effects are drawn over it. */
    int drawPools(VkCommandBuffer cmd, VulkanTarget target, float[] view) {
        if (lights == 0 || pool == null) { return 0; }
        System.arraycopy(inverse.set(view).inv().val, 0, parameters, 0, 16);
        parameters[16] = BoardGeometry.width();
        parameters[17] = BoardGeometry.height();
        parameters[18] = lights;
        parameters[19] = GpuStarShells.LIFT;
        parameters[20] = GpuStarShells.LIGHT.r;
        parameters[21] = GpuStarShells.LIGHT.g;
        parameters[22] = GpuStarShells.LIGHT.b;
        pool.draw(cmd, target, parameters, table, revision);
        return 1;
    }

    /** Draw after the glow so it does not shine through the cloth. Scene depth still hides obstructed panels. */
    int drawCanopies(VkCommandBuffer cmd, VulkanTarget target, float[] view) {
        return canopies == null || canopies.triangleCount() == 0 ? 0 : canopies.draw(cmd, target, view);
    }

    /** The smoke wisps, then the glowing points, halos and rays, in the effects pass. */
    int drawFlares(VulkanEffects.Pass pass) {
        return quads == 0 ? 0 : pass.draw(VulkanEffects.Style.FLARE, shells.flareVertices(), 0, quads);
    }

    /** Whether anything burns or sputters out: its pools, parachutes or flares. */
    boolean visible() {
        return shells.size() > 0;
    }

    int flareQuads() {
        return quads;
    }

    @Override
    public void close() {
        shells.dispose();
        if (pool != null) { pool.close(); }
        if (canopies != null) { canopies.close(); }
        pool = null;
        canopies = null;
    }
}
