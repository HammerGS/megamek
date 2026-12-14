/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;

import java.io.IOException;
import java.util.Locale;

import com.badlogic.gdx.math.Matrix4;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** A world-aligned growth, owner and height map under the visible ribbons. Owned by one installed board. */
final class VulkanCover implements AutoCloseable {
    private static final int SIZE = GpuGroundMap.SIZE;
    private final GroundCoverPlan plan;
    private final GpuGroundMap.Window window = new GpuGroundMap.Window();
    private final float[] push = new float[32];
    private final float[] planes = { 1, 0, 0, 0, -1, 0, 0, 0, 0, 1, 0, 0, 0, -1, 0, 0 };
    private final int[] first;
    private final VulkanTarget map;
    private final VulkanMeshPass[] passes;
    private final int structureDraws;
    private VulkanMeshPass ground, structures, soil;
    private VulkanReeds reeds;
    private VulkanBuffer templates;
    private int indexBytes;
    private boolean visible;
    private boolean grass = true;
    private int redraws;

    VulkanCover(VulkanDevice gpu, long cache, long renderPass, VulkanMaterials materials,
          GroundCoverPlan plan, VulkanReeds.Plan roots, int structureDraws, boolean crust) throws IOException {
        this.plan = plan;
        this.structureDraws = structureDraws;
        passes = new VulkanMeshPass[plan.layers.length];
        first = new int[2 * plan.layers.length + 1];
        push[28] = 1;
        // Create compatible pipelines at installation. Defer the full images until a view actually shows cover.
        map = plan.has(GroundCoverPlan.Kind.GRASS) || plan.fields()
              ? new VulkanTarget(gpu, 1, 1, VulkanTarget.Mode.SAMPLED) : null;
        try {
            if (plan.needsProfile() || plan.has(GroundCoverPlan.Kind.GRASS)) {
                // Resolve the field and wetland path once when installing the board, alongside its soil texture.
                soil = VulkanMeshPass.specialized(gpu, cache, renderPass, materials, shader("soil.vert"),
                      shader(crust ? "soil-crust.frag" : "soil.frag"), plan.needsSoil() ? 1 : 0);
            } else if (crust) {
                soil = new VulkanMeshPass(gpu, cache, renderPass, materials, shader("mesh.vert"), shader("crust.frag"), false);
            }
            if (!roots.empty()) { reeds = new VulkanReeds(gpu, cache, renderPass, materials, roots); }
            if (map == null) { return; }
            var mapVertex = shader("map.vert");
            var mapFragment = shader("map.frag");
            ground = new VulkanMeshPass(gpu, cache, map.renderPass(), materials, mapVertex, mapFragment, false);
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

    /** Two levels per kind, with the position streams followed by a single index stream. */
    private void pack(VulkanDevice gpu) {
        var ribbons = new GroundCoverPlan.Ribbon[first.length - 1];
        int count = 0;
        for (var layer : plan.layers) {
            for (var ribbon : layer.kind.templates) {
                ribbons[count] = ribbon;
                indexBytes += ribbon.points().length / 7 * 4 * Float.BYTES;
                first[count + 1] = first[count] + ribbon.indices().length;
                count++;
            }
        }
        templates = new VulkanBuffer(gpu, indexBytes + first[count] * Short.BYTES,
              VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT, true);
        var data = templates.mapped();
        var positions = data.asFloatBuffer();
        var indices = data.slice(indexBytes, data.capacity() - indexBytes).order(data.order()).asShortBuffer();
        for (var ribbon : ribbons) {
            int base = positions.position() / 4;
            for (int i = 0; i < ribbon.points().length; i += 7) { positions.put(ribbon.points(), i, 4); }
            for (short index : ribbon.indices()) { indices.put((short) (index + base)); }
        }
    }

    void setGrass(boolean enabled, float height) {
        grass = enabled;
        push[28] = height;
    }

    void prepare(VkCommandBuffer cmd, VulkanIndexedBatch batch, BoardScene scene, BoardCamera board, BoardSwitches switches,
          int afterRoad, int opaque, int water, float phase) {
        push[27] = phase;
        visible = false;
        if (map == null || board.tactical()) { return; }
        plan.prepare(scene, board.camera, grass && switches.get(BoardSwitch.MEADOW_SHARE) > 0, switches);
        if (!plan.mapped) { return; }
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
        // Use a stable footprint through camera LOD changes. Only water needs the stream beyond the structures.
        int draws = water == 0 ? afterRoad + structureDraws : opaque + water;
        batch.cullPrefix(cmd, planes, 0, draws, VulkanLod.display(VulkanLod.NEAR));
        VulkanInstancePass.beforeDraw(cmd);
        map.begin(cmd);
        push[19] = 0;
        ground.bind(cmd, SIZE, SIZE, push);
        batch.draw(cmd, ground, 0, afterRoad);
        if (water > 0) {
            push[19] = 1;
            ground.bind(cmd, SIZE, SIZE, push);
            batch.draw(cmd, ground, opaque, water);
        }
        if (structures != null) {
            // Lower the actual shell by one blade height. Only pieces reaching the ground clear its growth.
            push[19] = -GroundCoverPlan.MAX_HEIGHT_FRACTION * BoardGeometry.width();
            structures.bind(cmd, SIZE, SIZE, push);
            batch.draw(cmd, structures, afterRoad, structureDraws);
        }
        map.end(cmd);
        VulkanInstancePass.beforeRewrite(cmd);
    }

    VulkanMeshPass soil() { return soil; }
    int redraws() { return redraws; }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera board, VulkanCamera camera) {
        if (board.tactical()) { return 0; }
        int calls = reeds == null ? 0 : reeds.draw(cmd, target, board, camera, push[27]);
        if (!visible) { return calls; }
        System.arraycopy(camera.camera, 0, push, 0, 19);
        push[19] = BoardGeometry.width() * Math.abs(board.camera.projection.val[Matrix4.M11]) * target.height() * .5f;
        for (var layer : plan.layers) {
            if (layer.instances.isEmpty()) { continue; }
            var blades = passes[layer.kind.ordinal()];
            blades.bind(cmd, target.width(), target.height(), push, map.sampledSet());
            int i = layer.kind.ordinal() * 2 + (plan.fine ? 1 : 0);
            blades.drawRuns(cmd, templates.handle(), indexBytes, first[i], first[i + 1] - first[i],
                  layer.instances.items, layer.instances.size, layer.runs.items, 24 * Float.BYTES);
            calls += layer.instances.size;
        }
        return calls;
    }

    @Override
    public void close() {
        if (reeds != null) { reeds.close(); }
        if (templates != null) { templates.close(); }
        for (var pass : passes) { if (pass != null) { pass.close(); } }
        if (soil != null) { soil.close(); }
        if (structures != null) { structures.close(); }
        if (ground != null) { ground.close(); }
        if (map != null) { map.close(); }
    }
}
