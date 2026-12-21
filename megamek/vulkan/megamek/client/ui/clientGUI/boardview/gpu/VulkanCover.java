/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntConsumer;

import megamek.logging.MMLogger;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.IntArray;
import org.megamek.render.vulkan.*;

/** A world-aligned growth, owner and height map under the visible ribbons. Owned by one installed board. */
final class VulkanCover implements AutoCloseable {
    private static final MMLogger LOGGER = MMLogger.create(VulkanCover.class);
    private static final int SIZE = GpuGroundMap.SIZE;
    private final GroundCoverPlan plan;
    private final GpuGroundMap.Window window = new GpuGroundMap.Window();
    // The placement pass can rebuild its map on any frame without changing the blade pass's pixel scale.
    private static final int MAP_LAYER = 29;
    private final float[] push = new float[32];
    private final float[] planes = { 1, 0, 0, 0, -1, 0, 0, 0, 0, 1, 0, 0, 0, -1, 0, 0 };
    private final int[] first, ends;
    private final IntArray tiles = new IntArray();
    private final VulkanDrawList draws;
    private final VulkanTarget map;
    private final VulkanMeshPass[] passes;
    private final int structureDraws, paintDraws;
    private final int[] plainGround;
    private VulkanMeshPass ground, structures;
    private final VulkanMeshPass[] soil = new VulkanMeshPass[2], plain = new VulkanMeshPass[2];
    private CompletableFuture<Boolean> dry;
    private int mode;
    private VulkanReeds reeds;
    private VulkanBuffer templates;
    private int indexBytes;
    private boolean visible;
    private boolean grass = true;
    private int redraws;

    VulkanCover(VulkanDevice gpu, long cache, long renderPass, VulkanMaterials materials,
          VulkanScene.Revision revision, boolean offsets) throws IOException {
        plan = revision.planting();
        var roots = revision.reeds();
        structureDraws = revision.trees().firstDraw() - revision.afterRoad();
        paintDraws = revision.paintDraws();
        boolean crust = revision.hasCrust();
        boolean profile = plan.needsProfile() || plan.has(GroundCoverPlan.Kind.GRASS);
        int[] ranges = revision.plainGround();
        boolean level = profile && !crust && ranges.length == 2 && ranges[0] == 0 && ranges[1] == revision.firstRoad();
        plainGround = profile && !level ? ranges : new int[0];
        passes = new VulkanMeshPass[plan.layers.length];
        first = new int[2 * plan.layers.length];
        ends = new int[plan.layers.length + 1];
        draws = new VulkanDrawList(gpu, offsets);
        push[28] = 1;
        // Create compatible pipelines at installation. Defer the full images until a view actually shows cover.
        map = plan.has(GroundCoverPlan.Kind.GRASS) || plan.fields()
              ? new VulkanTarget(gpu, 1, 1, VulkanTarget.Mode.SAMPLED) : null;
        try {
            if (profile) {
                var vertex = shader("soil.vert");
                var fragment = shader(crust ? "soil-crust.frag" : "soil.frag");
                var top = crust && plainGround.length > 0 ? shader("soil.frag") : fragment;
                boolean shore = plan.riverbed() || revision.water() != null || revision.ice() != null;
                int detail = (plan.needsSoil() ? 1 : 0) | (plan.has(GroundCoverPlan.Kind.TUSSOCK) ? 2 : 0)
                      | (shore ? 4 : 0);
                int arid = revision.desertLayers();
                int altitude = revision.altitudeLayers();
                int metals = revision.terrainMetalMaps() ? 1 : 0;
                int projected = revision.projectedOnly() ? 1 : 0;
                // Do not capture the revision or its upload buffers in the background job.
                IntConsumer install = index -> {
                    soil[index] = VulkanMeshPass.rigid(gpu, cache, renderPass, materials, vertex, fragment,
                          detail, level ? 1 : 0, arid, index, metals, altitude, projected);
                    if (plainGround.length > 0) {
                        plain[index] = VulkanMeshPass.rigid(gpu, cache, renderPass, materials, vertex, top,
                              detail, 1, arid, index, metals, altitude);
                    }
                };
                // Weather and tuning may change on any frame. Make the general pipelines available
                // immediately, then specialize the same shader bytes without stalling the first switch.
                install.accept(0);
                if (simpleLighting(revision.picking().settings().switches())) {
                    dry = CompletableFuture.supplyAsync(() -> {
                        try {
                            install.accept(1);
                            return true;
                        } catch (RuntimeException failure) {
                            LOGGER.warn(failure, "Could not specialize dry ground. Keeping the general terrain shader.");
                            return false;
                        }
                    });
                }
            } else if (crust) {
                soil[0] = new VulkanMeshPass(gpu, cache, renderPass, materials, shader("mesh.vert"),
                      shader("crust.frag"), false);
            }
            if (!roots.empty()) { reeds = new VulkanReeds(gpu, cache, renderPass, materials, roots, offsets); }
            if (map == null) { return; }
            var mapVertex = shader("map.vert");
            var mapFragment = shader("map.frag");
            ground = VulkanMeshPass.specialized(gpu, cache, map.renderPass(), materials, mapVertex, mapFragment);
            if (structureDraws > 0) {
                structures = VulkanMeshPass.behindSurface(gpu, cache, map.renderPass(), materials, mapVertex, mapFragment);
            }
            var fragment = shader("cover.frag");
            for (var layer : plan.layers) {
                if (!plan.has(layer.kind)) { continue; }
                var vertex = shader("cover-" + layer.kind.name().toLowerCase(Locale.ROOT) + ".vert");
                passes[layer.kind.ordinal()] = VulkanMeshPass.templates(gpu, cache, renderPass, materials, vertex,
                      fragment, map.sampledLayout());
            }
            pack(gpu);
        } catch (IOException | RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** One tile per instance. Draw only the prefix of the ribbon array that survives at this density. */
    private void pack(VulkanDevice gpu) {
        int vertices = 0, indices = 0;
        for (var layer : plan.layers) {
            var kind = layer.kind;
            if (!plan.has(kind)) { continue; }
            int candidates = candidates(kind);
            for (int lod = 0; lod < kind.templates.length; lod++) {
                var ribbon = kind.templates[lod];
                first[kind.ordinal() * 2 + lod] = indices;
                vertices += candidates * ribbon.vertices();
                indices += candidates * ribbon.indices().length;
            }
        }
        if (vertices > 65536) { throw new IllegalStateException("Cover exceeds 16-bit indices"); }
        indexBytes = vertices * GroundCoverPlan.Ribbon.STRIDE * Float.BYTES;
        templates = new VulkanBuffer(gpu, indexBytes + indices * Short.BYTES,
              VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT, true);
        var data = templates.mapped();
        var points = data.asFloatBuffer();
        var elements = data.slice(indexBytes, data.capacity() - indexBytes).order(data.order()).asShortBuffer();
        for (var layer : plan.layers) {
            if (!plan.has(layer.kind)) { continue; }
            for (var ribbon : layer.kind.templates) {
                float[] src = ribbon.points();
                int count = candidates(layer.kind);
                for (int rank = 0; rank < count; rank++) {
                    int base = points.position() / GroundCoverPlan.Ribbon.STRIDE;
                    for (int i = 0; i < src.length; i += GroundCoverPlan.Ribbon.STRIDE) {
                        // All part numbers fit in four bits. Both fields are exact in a float (terrain-grass.glsl).
                        points.put(src[i]).put(src[i + 1]).put((rank << 4) + src[i + 2]).put(src[i + 3]);
                    }
                    for (short index : ribbon.indices()) { elements.put((short) (index + base)); }
                }
            }
        }
    }

    private static int candidates(GroundCoverPlan.Kind kind) {
        return switch (kind) {
            case GRASS, WHEAT -> GroundCoverPlan.TILE_BLADES;
            case TUSSOCK -> GroundCoverPlan.TUFTS * GroundCoverPlan.TUFT_BLADES;
            case MAIZE -> 2 * GroundCoverPlan.CROP_CELLS * GroundCoverPlan.CROP_CELLS;
        };
    }

    /** Preserve row order and holes in the growth map. Equal densities on different rows can now share one draw. */
    private void gather() {
        tiles.clear();
        draws.clear();
        int lod = plan.fine ? 1 : 0;
        for (var layer : plan.layers) {
            int kind = layer.kind.ordinal();
            int start = draws.size();
            int index = first[2 * kind + lod], stride = layer.kind.templates[lod].indices().length;
            float[] runs = layer.runs.items;
            for (int i = 0; i < layer.instances.size; i++) {
                int x = (int) runs[3 * i], y = (int) runs[3 * i + 1], drawn = (int) runs[3 * i + 2];
                if (drawn > candidates(layer.kind)) { throw new IllegalStateException("Invalid tile density"); }
                int count = layer.instances.items[i] / drawn;
                draws.add(start, index, stride * drawn, tiles.size / 2, count);
                for (int j = 0; j < count; j++) { tiles.add(x + j, y); }
            }
            ends[kind + 1] = draws.size();
        }
    }

    void setGrass(boolean enabled, float height) {
        grass = enabled;
        push[28] = height;
    }

    void prepare(VkCommandBuffer cmd, VulkanIndexedBatch batch, BoardScene scene, BoardCamera board, BoardSwitches switches,
          int afterRoad, int opaque, int water, float phase, float hexPixels) {
        push[19] = hexPixels;
        push[27] = phase;
        visible = false;
        if (map == null || board.tactical()) { return; }
        boolean changed = plan.prepare(scene, board.camera, grass && switches.get(BoardSwitch.MEADOW_SHARE) > 0, switches);
        if (!plan.mapped) { return; }
        // A reinstalled revision can already have a matching plan but no draw list on this device.
        if (changed || draws.size() == 0) { gather(); }
        visible = true;
        if (!window.fit(plan.minX, plan.minY, plan.maxX, plan.maxY, plan.resurveyed)) { return; }
        if (redraws++ == 0) { map.resize(SIZE, SIZE); }
        push[20] = window.originX;
        push[21] = window.originY;
        push[22] = 1 / window.side();
        push[23] = window.texel;
        planes[3] = -window.originX;
        planes[7] = window.originX + window.side();
        planes[11] = -window.originY;
        planes[15] = window.originY + window.side();
        // Only the liquid and paint ranges need the prefix beyond the structures.
        int draws = water + paintDraws == 0 ? afterRoad + structureDraws : opaque + water + paintDraws;
        batch.cullPrefix(cmd, planes, 0, draws, VulkanLod.display(VulkanLod.NEAR));
        VulkanInstancePass.beforeDraw(cmd);
        map.begin(cmd);
        push[MAP_LAYER] = 0;
        ground.bind(cmd, SIZE, SIZE, push);
        batch.draw(cmd, ground, 0, afterRoad);
        if (water > 0) {
            push[MAP_LAYER] = 1;
            ground.bind(cmd, SIZE, SIZE, push);
            batch.draw(cmd, ground, opaque, water);
        }
        if (paintDraws > 0) {
            push[MAP_LAYER] = 2;
            ground.bind(cmd, SIZE, SIZE, push);
            batch.draw(cmd, ground, opaque + water, paintDraws);
        }
        if (structures != null) {
            // Lower the actual shell by one blade height. Only pieces reaching the ground clear its growth.
            push[MAP_LAYER] = -GroundCoverPlan.MAX_HEIGHT_FRACTION * BoardGeometry.width();
            structures.bind(cmd, SIZE, SIZE, push);
            batch.draw(cmd, structures, afterRoad, structureDraws);
        }
        map.end(cmd);
        VulkanInstancePass.beforeRewrite(cmd);
    }

    private static boolean simpleLighting(BoardSwitches switches) {
        return !switches.on(BoardSwitch.AMBIENT_OCCLUSION) && !switches.on(BoardSwitch.SPECULAR_ANTI_ALIASING)
              && !switches.on(BoardSwitch.CONTACT_SHADOWS);
    }

    void lighting(BoardSwitches switches, boolean normals, float wetness) {
        mode = dry != null && dry.getNow(false) && normals && wetness == 0 && simpleLighting(switches) ? 1 : 0;
    }

    boolean hasSoil() { return soil[0] != null; }

    void bindSoil(VkCommandBuffer cmd, VulkanTarget target, float[] camera) {
        soil[mode].bindGround(cmd, target.width(), target.height(), camera);
    }

    int drawSoil(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera, VulkanIndexedBatch batch, int end) {
        int first = 0, calls = 0;
        for (int i = 0; i <= plainGround.length; i++) {
            int last = i == plainGround.length ? end : plainGround[i];
            if (last > first) {
                var pass = (i & 1) == 0 ? soil[mode] : plain[mode];
                pass.bindGround(cmd, target.width(), target.height(), camera.camera);
                calls += batch.draw(cmd, pass, first, last - first);
            }
            first = last;
        }
        return calls;
    }

    int redraws() { return redraws; }

    float grassPixels() { return grass && visible ? push[19] : 0; }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera board, VulkanCamera camera) {
        if (board.tactical()) { return 0; }
        int calls = reeds == null ? 0 : reeds.draw(cmd, target, board, camera, push[27]);
        if (!visible) { return calls; }
        System.arraycopy(camera.camera, 0, push, 0, 19);
        draws.bind(cmd, templates.handle(), indexBytes, 0, tiles.items, tiles.size);
        for (int i = 0; i < passes.length; i++) {
            if (ends[i] == ends[i + 1]) { continue; }
            passes[i].bind(cmd, target.width(), target.height(), push, map.sampledSet());
            calls += draws.draw(cmd, ends[i], ends[i + 1]);
        }
        return calls;
    }

    @Override
    public void close() {
        if (reeds != null) { reeds.close(); }
        draws.close();
        if (templates != null) { templates.close(); }
        for (var pass : passes) { if (pass != null) { pass.close(); } }
        // Both variants borrow the material layouts, render pass and cache until creation finishes.
        try {
            if (dry != null) { dry.join(); }
        } finally {
            for (var pass : plain) { if (pass != null) { pass.close(); } }
            for (var pass : soil) { if (pass != null) { pass.close(); } }
            if (structures != null) { structures.close(); }
            if (ground != null) { ground.close(); }
            if (map != null) { map.close(); }
        }
    }
}
