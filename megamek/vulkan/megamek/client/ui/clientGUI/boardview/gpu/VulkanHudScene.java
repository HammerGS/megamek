/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.*;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.toolkit.UiScene;
import megamek.client.ui.toolkit.UiScene.Blend;
import megamek.client.ui.toolkit.UiScene.Depth;
import megamek.client.ui.toolkit.UiScene.Format;
import megamek.client.ui.toolkit.UiScene.Mesh;
import megamek.client.ui.toolkit.UiScene.Primitive;
import megamek.client.ui.toolkit.UiScene.Program;
import megamek.client.ui.widgets.Texture;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanGraphicsPipeline;
import org.megamek.render.vulkan.VulkanSprites;
import org.megamek.render.vulkan.VulkanTarget;

/** Meshes and sprites share the desktop's queue, frame slots, image uploads and painter order. */
final class VulkanHudScene implements UiScene.Renderer, AutoCloseable {
    private final VulkanDevice gpu;
    private final VulkanSprites sprites;
    private final VulkanHudTextures textures;
    private final VulkanHudBatch batch;
    private final VulkanScenePipelines pipelines;
    private final VulkanSceneMeshes meshes;
    private final Map<VkCommandBuffer, Slot> slots = new IdentityHashMap<>();
    private final List<Draw> draws = new ArrayList<>();
    private final List<Bake> bakes = new ArrayList<>();
    private final List<Integer> retired = new ArrayList<>();
    private final int alignment;
    private Surface surface;
    private int white, count;
    private boolean clearDepth;

    VulkanHudScene(VulkanDevice gpu, long cache, VulkanTarget target, VulkanSprites sprites, VulkanHudTextures textures,
          VulkanHudBatch batch) {
        this.gpu = gpu;
        this.sprites = sprites;
        this.textures = textures;
        this.batch = batch;
        alignment = gpu.uniformAlignment();
        pipelines = new VulkanScenePipelines(gpu, cache, target);
        meshes = new VulkanSceneMeshes(gpu);
    }

    private class Image implements VulkanHudTextures.Image {
        final int id = textures.reserve();
        final int width, height;
        final Filter filter;

        Image(int width, int height, Filter filter) {
            this.width = width;
            this.height = height;
            this.filter = filter;
        }

        @Override public int id() { return id; }
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public Filter getFilter() { return filter; }

        @Override
        public void dispose() {
            // A view can disappear after recording but before this frame's images have been resolved.
            retired.add(id);
        }
    }

    private final class Surface extends Image implements UiScene.Target {
        final VulkanTarget view;
        int start;

        Surface(int width, int height) {
            super(width, height, Filter.LINEAR);
            view = sprites.surface(id, width, height);
        }

        @Override
        public void begin() {
            if (surface != null) { throw new IllegalStateException("Nested scene target"); }
            surface = this;
            start = count;
            sprites.sample(id);
            clearDepth = true;
        }

        @Override
        public void end() {
            if (surface != this) { throw new IllegalStateException("Unmatched scene target"); }
            // An empty view still clears its previous contents, e.g. after removing the last unit.
            if (start == count) { nextDraw(); }
            surface = null;
        }
    }

    private final class Snapshot extends Image implements UiScene.Snapshot {
        Snapshot(int width, int height) {
            super(width, height, Filter.LINEAR);
            sprites.snapshot(id, width, height);
        }

        @Override
        public void capture() {
            if (surface != null) { throw new IllegalStateException("Capture inside a scene target"); }
            sprites.sample(id);
            nextDraw().snapshot = this;
        }
    }

    @Override public UiScene.Snapshot snapshot(int width, int height) { return new Snapshot(width, height); }
    @Override public UiScene.Target target(int width, int height) { return new Surface(width, height); }
    @Override public void clearDepth() { clearDepth = true; }

    @Override
    public Texture texture(int width, int height, int layers, Format format, ByteBuffer pixels) {
        boolean filtered = format == Format.ARRAY || format == Format.REPEAT;
        var page = new Image(width, height, filtered ? Texture.Filter.MIPMAP : Texture.Filter.NEAREST);
        if (format == Format.ARRAY) {
            sprites.material(page.id, width, height, layers, pixels);
        } else {
            var storage = switch (format) {
                case REPEAT -> VulkanSprites.Format.RGBA8;
                case RGBA32F -> VulkanSprites.Format.RGBA32F;
                case RGBA16I -> VulkanSprites.Format.RGBA16I;
                default -> throw new IllegalArgumentException("Not a 2D texture " + format);
            };
            sprites.upload(page.id, width, height, storage, pixels, filtered ? Integer.MAX_VALUE : 0, filtered,
                  filtered, filtered, sprites.maxAnisotropy());
        }
        return page;
    }

    private int sample(Texture texture) {
        if (texture != null) { return VulkanHudTextures.id(texture); }
        // Shared prop shaders may switch off the base/detail map. The descriptor must still be valid.
        if (white == 0) {
            white = textures.reserve();
            sprites.upload(white, 1, 1, VulkanSprites.Format.RGBA8, ByteBuffer.allocate(4).putInt(0, -1),
                  0, false, false, false, 1);
        }
        return white;
    }

    private class Call {
        VulkanScenePipelines.Pipeline pipeline;
        int[] images;
        byte[] parameters;
        int offset, size;

        void record(Program program, VulkanScenePipelines.Pipeline state) {
            pipeline = state;
            int pages = program.images.length;
            if (images == null || images.length < pages) { images = new int[pages]; }
            for (int i = 0; i < pages; i++) { images[i] = sample(program.images[i]); }
            size = program.parameters.capacity();
            if (parameters == null || parameters.length < size) { parameters = new byte[size]; }
            program.parameters.get(0, parameters, 0, size);
        }

        int place(int start) {
            for (int i = 0; i < pipeline.layout().images(); i++) { sprites.sample(images[i]); }
            offset = start;
            return (start + size + alignment - 1) & -alignment;
        }

        void bind(Slot slot, MemoryStack stack, VkCommandBuffer cmd, int point, VulkanBuffer output) {
            var layout = pipeline.layout();
            slot.constants.mapped().put(offset, parameters, 0, size);
            long set = slot.bindings.bind(layout, slot.constants, size, images, output);
            vkCmdBindDescriptorSets(cmd, point, layout.pipeline(), 0, stack.longs(set), stack.ints(offset));
        }
    }

    private final class Bake extends Call {
        int id, sizeX, layers;
        boolean volume;

        void dispatch(Slot slot, VkCommandBuffer cmd) {
            int bytes = sizeX * sizeX * layers * (volume ? 2 : 4);
            var output = new VulkanBuffer(gpu, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                  | VK_BUFFER_USAGE_TRANSFER_SRC_BIT, false);
            slot.outputs.add(output);
            try (var stack = MemoryStack.stackPush()) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
                bind(slot, stack, cmd, VK_PIPELINE_BIND_POINT_COMPUTE, output);
                // Each invocation writes one packed pair of half floats. Volume samples occupy one component.
                vkCmdDispatch(cmd, sizeX / (volume ? 16 : 8), sizeX / 8, layers);
                var barrier = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                      .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                      0, barrier, null, null);
                sprites.fillTable(cmd, id, output.handle());
            }
        }
    }

    @Override
    public Texture bake(Program program, int size, int layers, Format format) {
        var job = new Bake();
        job.volume = format == Format.R16F_VOLUME;
        if (size % (job.volume ? 16 : 8) != 0 || (!job.volume && format != Format.RG16F_ARRAY)) {
            throw new IllegalArgumentException("Unsupported lookup table " + format + " " + size);
        }
        var page = new Image(size, size, job.volume ? Texture.Filter.LINEAR : Texture.Filter.MIPMAP);
        job.record(program, pipelines.pipeline(program, null, null, null));
        job.id = page.id;
        job.sizeX = size;
        job.layers = layers;
        sprites.table(page.id, size, layers,
              job.volume ? VulkanSprites.Format.R16F_VOLUME : VulkanSprites.Format.RG16F_ARRAY);
        bakes.add(job);
        return page;
    }

    private final class Draw extends Call {
        VulkanSceneMeshes.Slice geometry;
        VulkanTarget target;
        Snapshot snapshot;
        int first, count, split;
        boolean clear;

        void issue(Slot slot, VkCommandBuffer cmd, boolean changed, int width, int height) {
            try (var stack = MemoryStack.stackPush()) {
                if (changed) {
                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.handle());
                    if (pipeline.primitive() == Primitive.POINTS) {
                        vkCmdPushConstants(cmd, pipeline.layout().pipeline(), VK_SHADER_STAGE_VERTEX_BIT, 0,
                              stack.floats(2f / width, 2f / height));
                    }
                }
                bind(slot, stack, cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, null);
                long buffer = geometry.buffer();
                vkCmdBindVertexBuffers(cmd, 0, stack.longs(buffer), stack.longs(geometry.offset));
                if (pipeline.primitive() == Primitive.POINTS) {
                    vkCmdDraw(cmd, 4, count, 0, first);
                } else if (geometry.indices != 0) {
                    vkCmdBindIndexBuffer(cmd, buffer, geometry.indices, VK_INDEX_TYPE_UINT16);
                    vkCmdDrawIndexed(cmd, count, 1, first, 0, 0);
                } else {
                    vkCmdDraw(cmd, count, 1, first, 0);
                }
            }
        }
    }

    @Override
    public void prepare(Program program, Mesh mesh, Blend blend, Depth depth) {
        pipelines.pipeline(program, mesh, blend, depth);
    }

    private Draw nextDraw() {
        batch.flush();
        if (count == draws.size()) { draws.add(new Draw()); }
        var draw = draws.get(count++);
        draw.pipeline = null;
        draw.target = surface == null ? null : surface.view;
        draw.split = sprites.split();
        draw.clear = clearDepth;
        clearDepth = false;
        return draw;
    }

    @Override
    public void draw(Program program, Mesh mesh, Blend blend, Depth depth, int first, int length) {
        var draw = nextDraw();
        draw.record(program, pipelines.pipeline(program, mesh, blend, depth));
        draw.geometry = meshes.acquire(mesh);
        draw.first = first;
        draw.count = length;
    }

    @Override
    public void release(UiScene.Resource resource) {
        if (resource instanceof Mesh mesh) { meshes.release(mesh); }
        if (resource instanceof Program program) { pipelines.release(program); }
    }

    private final class Slot implements AutoCloseable {
        final VulkanSceneBindings bindings = new VulkanSceneBindings(gpu.handle(), sprites);
        final List<VulkanSceneMeshes.Slice> oldMeshes = new ArrayList<>();
        final List<VulkanBuffer> outputs = new ArrayList<>();
        VulkanBuffer constants;

        void retire() {
            for (int i = 0; i < outputs.size(); i++) { outputs.get(i).close(); }
            outputs.clear();
            bindings.reset();
            meshes.recycle(oldMeshes);
        }

        @Override
        public void close() {
            for (var output : outputs) { output.close(); }
            if (constants != null) { constants.close(); }
            bindings.close();
        }
    }

    void begin() {
        for (int i = 0; i < count; i++) {
            var draw = draws.get(i);
            draw.target = null;
            draw.snapshot = null;
            draw.geometry = null;
        }
        count = 0;
        clearDepth = false;
        surface = null;
    }

    void render(VkCommandBuffer cmd, VulkanTarget desktop) {
        if (count == 0 && bakes.isEmpty()) {
            var previous = slots.get(cmd);
            if (previous != null) { previous.retire(); }
            sprites.draw(cmd, desktop);
        } else {
            var slot = slots.computeIfAbsent(cmd, ignored -> new Slot());
            slot.retire();
            int bytes = 0;
            for (int i = 0; i < bakes.size(); i++) {
                var job = bakes.get(i);
                sprites.sample(job.id);
                bytes = job.place(bytes);
            }
            for (int i = 0; i < count; i++) {
                var draw = draws.get(i);
                if (draw.pipeline != null) { bytes = draw.place(bytes); }
            }
            if (bytes > 0) {
                slot.constants = VulkanBuffer.fit(gpu, slot.constants, bytes, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
            }
            sprites.prepareLayers(cmd);
            for (int i = 0; i < bakes.size(); i++) { bakes.get(i).dispatch(slot, cmd); }
            bakes.clear();
            drawLayers(cmd, desktop, slot);
        }
        for (int i = 0; i < retired.size(); i++) { sprites.remove(retired.get(i)); }
        retired.clear();
    }

    private void drawLayers(VkCommandBuffer cmd, VulkanTarget desktop, Slot slot) {
        int drawn = 0;
        VulkanTarget active = null;
        VulkanScenePipelines.Pipeline previous = null;
        for (int i = 0; i < count; i++) {
            var draw = draws.get(i);
            var next = draw.target == null ? desktop : draw.target;
            if (active != next || draw.clear || drawn != draw.split || draw.snapshot != null) {
                if (active != null) { active.end(cmd); }
                sprites.layer(cmd, desktop, drawn, draw.split);
                drawn = draw.split;
                if (draw.snapshot != null) {
                    sprites.captureInto(cmd, draw.snapshot.id, desktop);
                    active = null;
                    continue;
                }
                next.beginCanvas(cmd);
                try (var stack = MemoryStack.stackPush()) {
                    VulkanGraphicsPipeline.viewport(cmd, next.width(), next.height(), stack);
                }
                active = next;
                previous = null;
            }
            if (draw.pipeline == null) { continue; }
            draw.issue(slot, cmd, draw.pipeline != previous, next.width(), next.height());
            previous = draw.pipeline;
        }
        if (active != null) { active.end(cmd); }
        sprites.layer(cmd, desktop, drawn, sprites.split());
    }

    @Override
    public void close() {
        for (var slot : slots.values()) { slot.close(); }
        slots.clear();
        meshes.close();
        pipelines.close();
    }
}
