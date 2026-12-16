/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK10.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** Marsh sedges rooted on the installed ground. Each chunk shares one instance stream across all three card meshes. */
final class VulkanReeds implements AutoCloseable {
    private static final int LEVELS = GpuBiomeVegetation.DENSITY.length;
    private static final int INSTANCE_WORDS = GpuBiomeVegetation.STRIDE + 1;
    private record Chunk(BoundingBox bounds, int first, int[] count) { }

    /** The finished root words and immutable culling data for a single chunk, independent of the draw offset. */
    static final class Section {
        private final Chunk chunk;
        private final int[] roots;

        private Section(Chunk chunk, int[] roots) {
            this.chunk = chunk;
            this.roots = roots;
        }

        long bytes() { return 256L + Integer.BYTES * ((long) roots.length + chunk.count.length); }
    }

    static final class Plan {
        private final List<Chunk> chunks = new ArrayList<>();
        private final IntArray roots = new IntArray();
        private GpuBiomeVegetation.ReedFinish finish;
        int layer;

        boolean empty() { return chunks.isEmpty(); }

        Section capture(BoardScene scene, GpuTerrain.Prepared prepared, List<Coords> owners) {
            int start = roots.size;
            collect(scene, prepared, owners);
            if (start == roots.size) { return null; }
            return new Section(chunks.getLast(), Arrays.copyOfRange(roots.items, start, roots.size));
        }

        void append(Section section) {
            if (section == null) { return; }
            if (finish == null) { finish = GpuBiomeVegetation.reedFinish(); }
            chunks.add(new Chunk(section.chunk.bounds, roots.size / INSTANCE_WORDS, section.chunk.count));
            roots.addAll(section.roots);
        }

        /** Pack the sparsest roots first. Each finer draw extends the same prefix with one more seed interval. */
        void collect(BoardScene scene, GpuTerrain.Prepared prepared, List<Coords> owners) {
            if (prepared.plants().isEmpty()) { return; }
            int first = roots.size / INSTANCE_WORDS;
            var bounds = new BoundingBox().inf();
            int[] count = new int[LEVELS];
            float lower = 0;
            for (int lod = LEVELS - 1; lod >= 0; lod--) {
                float upper = GpuBiomeVegetation.DENSITY[lod];
                for (Coords owner : owners) {
                    var plants = prepared.plants().get(owner);
                    if (plants == null || plants.reeds() == null || prepared.reused().contains(owner)) { continue; }
                    var reeds = plants.reeds();
                    int id = VulkanScene.id(scene, owner);
                    for (int i = 0; i < reeds.size; i += GpuBiomeVegetation.STRIDE) {
                        float seed = reeds.items[i + 3];
                        if (seed < lower || seed >= upper) { continue; }
                        float x = reeds.items[i], y = reeds.items[i + 1], z = reeds.items[i + 2];
                        bounds.ext(x, y, z);
                        roots.add(Float.floatToRawIntBits(x), Float.floatToRawIntBits(y),
                              Float.floatToRawIntBits(z), Float.floatToRawIntBits(seed));
                        roots.add(id);
                    }
                }
                count[lod] = roots.size / INSTANCE_WORDS - first;
                lower = upper;
            }
            if (count[0] == 0) { return; }
            if (finish == null) { finish = GpuBiomeVegetation.reedFinish(); }
            // Match the shader's reach, including tilted leaves, gusts and the distant camera-facing card.
            float reach = 3 * BoardRelief.metres(1) + BoardGeometry.level();
            bounds.set(bounds.min.sub(reach, reach, reach), bounds.max.add(reach, reach, reach));
            chunks.add(new Chunk(bounds, first, count));
        }
    }

    private final Chunk[] chunks;
    private final IntArray[] visible = new IntArray[LEVELS];
    private final int[] first = new int[LEVELS + 1];
    private final float[] push = new float[32];
    private final VulkanMeshPass pass;
    private final VulkanDrawList draws;
    private final int[] ends = new int[LEVELS + 1];
    private VulkanBuffer buffer;
    private final int instanceBytes, indexBytes;

    VulkanReeds(VulkanDevice gpu, long cache, long renderPass, VulkanMaterials materials, Plan plan, boolean offsets)
          throws IOException {
        draws = new VulkanDrawList(gpu, offsets);
        chunks = plan.chunks.toArray(Chunk[]::new);
        push[21] = plan.layer;
        push[22] = plan.finish.surface()[0];
        System.arraycopy(plan.finish.glow(), 0, push, 24, 3);
        var cards = GpuBiomeVegetation.reedCards(false);
        for (int lod = 0; lod < LEVELS; lod++) {
            visible[lod] = new IntArray(chunks.length);
            GpuBiomeVegetation.addReedCards(cards, lod);
            first[lod + 1] = cards.getNumIndices();
        }
        // The card vertices, instance data and indices are immutable for the lifetime of the board.
        instanceBytes = cards.getNumVertices() * cards.getAttributes().vertexSize;
        indexBytes = instanceBytes + plan.roots.size * Integer.BYTES;
        var vertices = new float[instanceBytes / Float.BYTES];
        var indices = new short[cards.getNumIndices()];
        cards.getVertices(vertices, 0);
        cards.getIndices(indices, 0);
        pass = VulkanMeshPass.plants(gpu, cache, renderPass, materials, shader("reeds.vert"), shader("reeds.frag"));
        try {
            buffer = new VulkanBuffer(gpu, indexBytes + indices.length * Short.BYTES,
                  VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT, true);
            var data = buffer.mapped();
            data.asFloatBuffer().put(vertices);
            data.position(instanceBytes).asIntBuffer().put(plan.roots.items, 0, plan.roots.size);
            data.position(indexBytes).asShortBuffer().put(indices);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Bound the shader's projected width over the entire chunk. The shader fades at the exact depth of each root. */
    private int select(BoardCamera board) {
        for (var list : visible) { list.clear(); }
        int draws = 0;
        float x = push[Matrix4.M30], y = push[Matrix4.M31], z = push[Matrix4.M32];
        for (int i = 0; i < chunks.length; i++) {
            var chunk = chunks[i];
            var box = chunk.bounds();
            if (!board.camera.frustum.boundsInFrustum(box)) { continue; }
            float w = x * box.getCenterX() + y * box.getCenterY() + z * box.getCenterZ() + push[Matrix4.M33];
            float radius = .5f * (Math.abs(x) * box.getWidth() + Math.abs(y) * box.getHeight()
                  + Math.abs(z) * box.getDepth());
            float near = push[19] / Math.max(.001f, w - radius);
            float far = push[19] / Math.max(.001f, Math.abs(w) + radius);
            for (int lod = 0; lod < LEVELS; lod++) {
                if (chunk.count()[lod] > 0 && GpuBiomeVegetation.contributes(lod, near, far)) {
                    visible[lod].add(i);
                    draws++;
                }
            }
        }
        return draws;
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera board, VulkanCamera camera, float phase) {
        System.arraycopy(camera.camera, 0, push, 0, 19);
        push[19] = BoardGeometry.width() * Math.abs(board.camera.projection.val[Matrix4.M11]) * target.height() * .5f;
        push[27] = phase;
        if (select(board) == 0) { return 0; }
        draws.clear();
        for (int lod = 0; lod < LEVELS; lod++) {
            var list = visible[lod];
            for (int i = 0; i < list.size; i++) {
                var chunk = chunks[list.items[i]];
                draws.add(ends[lod], first[lod], first[lod + 1] - first[lod], chunk.first(), chunk.count()[lod]);
            }
            ends[lod + 1] = draws.size();
        }
        draws.bind(cmd, buffer.handle(), indexBytes, instanceBytes, null, 0);
        int calls = 0;
        for (int lod = 0; lod < LEVELS; lod++) {
            if (ends[lod] == ends[lod + 1]) { continue; }
            push[20] = lod;
            pass.bind(cmd, target.width(), target.height(), push);
            calls += draws.draw(cmd, ends[lod], ends[lod + 1]);
        }
        return calls;
    }

    @Override
    public void close() {
        if (buffer != null) { buffer.close(); }
        draws.close();
        pass.close();
    }
}
