/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK10.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.FloatArray;
import org.megamek.render.IntArray;
import org.megamek.render.ShortArray;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.*;

/** Marsh sedges rooted on the installed ground. Each chunk shares one instance stream across all three card meshes. */
final class VulkanReeds implements AutoCloseable {
    private static final int LEVELS = GpuBiomeVegetation.DENSITY.length;
    private static final int INSTANCE_WORDS = GpuBiomeVegetation.STRIDE + 1;

    // Every board uses these same three templates. The plant pipeline reads position, normal and UV.
    private static final int[] FIRST = new int[LEVELS + 1];
    private static final float[] VERTICES;
    private static final short[] INDICES;

    static {
        var vertices = new FloatArray();
        var indices = new ShortArray();
        for (int lod = 0; lod < LEVELS; lod++) {
            addCards(vertices, indices, lod);
            FIRST[lod + 1] = indices.size;
        }
        VERTICES = vertices.toArray();
        INDICES = indices.toArray();
    }

    private static void addCards(FloatArray vertices, ShortArray indices, int lod) {
        int cards = lod == 2 ? 1 : 2;
        int segments = lod == 0 ? 2 : 1;
        float height = 1.1f, width = .58f;
        for (int card = 0; card < cards; card++) {
            float angle = card * (float) Math.PI / cards;
            Vector3 side = new Vector3((float) Math.cos(angle), (float) Math.sin(angle), 0);
            Vector3 outward = new Vector3(-side.y, side.x, 0);
            for (int row = 0; row < segments; row++) {
                float low = row / (float) segments, high = (row + 1) / (float) segments;
                // Keep the near clump's spread at the middle tier. A vertical quad vanishes in calm overhead views.
                float start = segments == 2 && row == 1 ? .28f : 0;
                float end = lod == 1 || (segments == 2 && row == 0) ? .28f : 0;
                Vector3 a = new Vector3(outward).scl(start).add(0, 0, low * height);
                Vector3 b = new Vector3(outward).scl(end).add(0, 0, high * height);
                Vector3 normal = new Vector3(side).crs(new Vector3(b).sub(a)).nor();
                float bottom = .98f - low * .98f, top = .98f - high * .98f;
                short base = (short) (vertices.size / 8);
                vertex(vertices, a, side, -width, normal, 0, bottom);
                vertex(vertices, a, side, width, normal, 1, bottom);
                vertex(vertices, b, side, width, normal, 1, top);
                vertex(vertices, b, side, -width, normal, 0, top);
                indices.add(base, (short) (base + 1), (short) (base + 2));
                indices.add((short) (base + 2), (short) (base + 3), base);
            }
        }
    }

    private static void vertex(FloatArray vertices, Vector3 point, Vector3 side, float x, Vector3 normal, float u, float v) {
        vertices.add(point.x + x * side.x, point.y + x * side.y, point.z);
        vertices.add(normal.x, normal.y, normal.z);
        vertices.add(u, v);
    }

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

        Section capture(BoardScene scene, PreparedTerrain prepared, List<Coords> owners) {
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
        void collect(BoardScene scene, PreparedTerrain prepared, List<Coords> owners) {
            if (prepared.plants().isEmpty()) { return; }
            int first = roots.size / INSTANCE_WORDS;
            var bounds = new BoundingBox().inf();
            int[] count = new int[LEVELS];
            float lower = 0;
            for (int lod = LEVELS - 1; lod >= 0; lod--) {
                float upper = GpuBiomeVegetation.DENSITY[lod];
                for (Coords owner : owners) {
                    var plants = prepared.plants().get(owner);
                    if (plants == null) { continue; }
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
        for (int lod = 0; lod < LEVELS; lod++) { visible[lod] = new IntArray(chunks.length); }
        instanceBytes = VERTICES.length * Float.BYTES;
        indexBytes = instanceBytes + plan.roots.size * Integer.BYTES;
        pass = VulkanMeshPass.plants(gpu, cache, renderPass, materials, shader("reeds.vert"), shader("reeds.frag"));
        try {
            buffer = new VulkanBuffer(gpu, indexBytes + INDICES.length * Short.BYTES,
                  VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT, true);
            var data = buffer.mapped();
            var card = GpuMaterialMaps.board(GpuBiomeVegetation.SEDGE).card();
            float[] vertices = VERTICES;
            if (card != null) {
                vertices = VERTICES.clone();
                card.apply(vertices, 6, vertices.length, 8);
            }
            data.asFloatBuffer().put(vertices);
            data.position(instanceBytes).asIntBuffer().put(plan.roots.items, 0, plan.roots.size);
            data.position(indexBytes).asShortBuffer().put(INDICES);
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
                draws.add(ends[lod], FIRST[lod], FIRST[lod + 1] - FIRST[lod], chunk.first(), chunk.count()[lod]);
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
