/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Ordered, clipped sprites and glyphs. Each draw records into one fence-protected command slot on the graphics queue.
 * The owner waits for the slots before closing. No windowing or widget toolkit is required.
 */
public final class VulkanSprites implements AutoCloseable {
    public enum Format {
        RGBA8(VK_FORMAT_R8G8B8A8_UNORM, 4, 0),
        COVERAGE8(VK_FORMAT_R8_UNORM, 1, 1),
        /** Single-channel mask with premultiplied linear vertex light and separate opacity. */
        LIGHT8(VK_FORMAT_R8_UNORM, 1, 2),
        RGBA32F(VK_FORMAT_R32G32B32A32_SFLOAT, 16, 0),
        RGBA16I(VK_FORMAT_R16G16B16A16_SINT, 8, 0),
        ARRAY(VK_FORMAT_R8G8B8A8_UNORM, 4, 0),
        R16F_VOLUME(VK_FORMAT_R16_SFLOAT, 2, 0),
        RG16F_ARRAY(VK_FORMAT_R16G16_SFLOAT, 4, 0);

        private final int vk, bytes, mode;

        Format(int vk, int bytes, int mode) {
            this.vk = vk;
            this.bytes = bytes;
            this.mode = mode;
        }
    }

    private static final int ADDITIVE = 4, FILTER = 8;
    // Viewport at 0, ordinary sprite mode at 8, up to seven aligned vec4s for a filtered quad.
    private static final int FILTER_OFFSET = 16, PUSH_BYTES = 128;
    private final long cache, uiPass;
    private static final int VERTEX = 5, QUAD = 4 * VERTEX, INDEX_QUADS = 4096;
    private static final int PAGE = 64, TYPE = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    private static final int LINEAR = 1, REPEAT_U = 2, REPEAT_V = 4;
    private final VulkanDevice gpu;
    private final VkDevice device;
    private final Map<Integer, Texture> textures = new HashMap<>();
    private final IdentityHashMap<VkCommandBuffer, Slot> slots = new IdentityHashMap<>();
    private long sequence;
    private final List<Run> runs = new ArrayList<>();
    private final List<Long> pools = new ArrayList<>();
    private final ArrayDeque<Long> free = new ArrayDeque<>();
    // Three low bits select filtering and wrapping. Upper bits select 1x through 16x anisotropy.
    private final long[] samplers = new long[8 * 16];
    private long setLayout, layout, pipeline, hidden;
    private Background background;
    private Mesh mesh;
    private VulkanBuffer indices;
    private float[] vertices = new float[QUAD * 256];
    private final VertexChanges dirty = new VertexChanges();
    private int count, used, split;
    private int[] samples = new int[16];
    private int sampleCount;
    private long nextVersion;

    public VulkanSprites(VulkanDevice gpu, long cache, VulkanTarget target) throws IOException {
        this(gpu, cache, target, VulkanDevice.readShader(VulkanSprites.class, "sprites.vert"),
              VulkanDevice.readShader(VulkanSprites.class, "sprites.frag"), false);
    }

    /** A world-space batch uses the same page, sampler and in-flight upload machinery as the HUD. */
    public static VulkanSprites projected(VulkanDevice gpu, long cache, VulkanTarget target, ByteBuffer vertex,
          ByteBuffer fragment) {
        return new VulkanSprites(gpu, cache, target, vertex, fragment, true);
    }

    private VulkanSprites(VulkanDevice gpu, long cache, VulkanTarget target, ByteBuffer vert, ByteBuffer frag,
          boolean projected) {
        this.gpu = gpu;
        this.cache = cache;
        uiPass = projected ? 0 : target.uiPass();
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var descriptor = VkDescriptorSetLayoutBinding.calloc(1, stack).descriptorType(TYPE).descriptorCount(1)
                  .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(descriptor), null, result), "Create sprite descriptors");
            setLayout = result.get(0);
            var range = VkPushConstantRange.calloc(projected ? 1 : 2, stack);
            range.get(0).stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(projected ? 72 : 8);
            if (!projected) { range.get(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).offset(8).size(PUSH_BYTES - 8); }
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(range), null, result),
                  "Create sprite layout");
            layout = result.get(0);
            var input = input(stack, projected);
            var blend = VulkanGraphicsPipeline.premultiplied(stack);
            if (projected) {
                var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true);
                hidden = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout, vert, frag, input,
                      VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, depth.depthCompareOp(VK_COMPARE_OP_LESS), blend);
                pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout, vert, frag, input,
                      VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, depth.depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL), blend);
            } else {
                pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.uiPass(), layout, vert, frag, input,
                      VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, null, blend);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private static VkPipelineVertexInputStateCreateInfo input(MemoryStack stack, boolean projected) {
        var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(VERTEX * Float.BYTES);
        var attributes = VkVertexInputAttributeDescription.calloc(projected ? 2 : 3, stack);
        if (projected) {
            attributes.get(0).location(0).format(VK_FORMAT_R32G32B32_SFLOAT);
        } else {
            attributes.get(0).location(0).format(VK_FORMAT_R32G32_SFLOAT);
            attributes.get(1).location(1).format(VK_FORMAT_R8G8B8A8_UNORM).offset(2 * Float.BYTES);
        }
        int uv = attributes.capacity() - 1;
        attributes.get(uv).location(uv).format(VK_FORMAT_R32G32_SFLOAT).offset(3 * Float.BYTES);
        return VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
              .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
    }

    public int maxAnisotropy() { return Math.min(16, (int) gpu.maxAnisotropy()); }

    /**
     * Borrow tightly packed pixels through the first draw using this page. A coverage byte represents the alpha
     * of a white texel. The inclusive maximum mip level is clamped to the page dimensions. Zero disables mipmaps.
     */
    public void upload(int id, int width, int height, Format format, ByteBuffer pixels, int maxLevel,
          boolean linear, boolean repeatU, boolean repeatV, int anisotropy) {
        upload(id, width, height, format, pixels, maxLevel, linear, repeatU, repeatV, anisotropy, 0, height);
    }

    /**
     * As the whole upload, for a page of which only {@code rows} whole rows from {@code top} changed since it was
     * last given. The pixels are still those of the whole page. A page that is not on the device with these
     * properties goes whole.
     */
    public void upload(int id, int width, int height, Format format, ByteBuffer pixels, int maxLevel,
          boolean linear, boolean repeatU, boolean repeatV, int anisotropy, int top, int rows) {
        if (width < 1 || height < 1 || maxLevel < 0) { throw new IllegalArgumentException("Invalid sprite page"); }
        if (top < 0 || rows < 1 || rows > height - top) { throw new IllegalArgumentException("Invalid sprite rows"); }
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), format.bytes);
        if (pixels.remaining() < bytes) { throw new IllegalArgumentException("Incomplete sprite pixels"); }
        int last = Integer.SIZE - 1 - Integer.numberOfLeadingZeros(Math.max(width, height));
        int levels = Math.min(maxLevel, last) + 1;
        int mode = (linear ? LINEAR : 0) | (repeatU ? REPEAT_U : 0) | (repeatV ? REPEAT_V : 0);
        if (linear) { mode |= (Math.clamp(anisotropy, 1, maxAnisotropy()) - 1) << 3; }
        var page = page(id, width, height, format, levels, mode);
        if (page.image == null || !page.image.uploaded()) {
            top = 0;
            rows = height;
        } else if (page.pixels != null) {
            // Rows given earlier still wait for the page's next draw.
            int bottom = Math.max(top + rows, page.top + page.rows);
            top = Math.min(top, page.top);
            rows = bottom - top;
        }
        page.top = top;
        page.rows = rows;
        page.pixels = pixels.slice(pixels.position(), bytes);
    }

    /** A material array has one view, one binding and a mip chain per layer. */
    public void material(int id, int width, int height, int layers, ByteBuffer pixels) {
        int levels = Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(width, height));
        int mode = LINEAR | REPEAT_U | REPEAT_V | ((maxAnisotropy() - 1) << 3);
        var page = page(id, width, height, Format.ARRAY, levels, mode);
        page.layers = layers;
        page.rows = height;
        page.pixels = pixels.slice(pixels.position(), page.waitingBytes());
    }

    /** Reserve an image whose texels a compute pass will supply on this queue. */
    public void table(int id, int size, int layers, Format format) {
        boolean volume = format == Format.R16F_VOLUME;
        int levels = volume ? 1 : Integer.SIZE - Integer.numberOfLeadingZeros(size);
        var page = page(id, size, size, format, levels, volume ? LINEAR | REPEAT_U | REPEAT_V : LINEAR);
        page.layers = layers;
        try (var stack = MemoryStack.stackPush()) {
            page.allocate(stack);
        }
    }

    public void fillTable(VkCommandBuffer cmd, int id, long source) {
        var page = textures.get(id);
        try (var stack = MemoryStack.stackPush()) {
            int depth = page.format == Format.R16F_VOLUME ? page.layers : 1;
            page.image.copy(stack, cmd, source, 0, 0, page.height, depth);
        }
    }

    /** The surface is owned by its page and remains alive through the last fence that sampled or wrote it. */
    public VulkanTarget surface(int id, int width, int height) {
        var page = page(id, width, height, Format.RGBA8, 1, LINEAR);
        try (var stack = MemoryStack.stackPush()) {
            page.surface = new VulkanTarget(gpu, width, height, VulkanTarget.Mode.TEXTURE);
            page.set = descriptor(stack, page.surface.colorView(), page.mode);
            return page.surface;
        }
    }

    /** Copy a completed view before the UI pass. No readback or per-frame descriptor allocation. */
    public void capture(VkCommandBuffer cmd, int id, VulkanTarget source) {
        snapshot(id, source.width(), source.height());
        captureInto(cmd, id, source);
    }

    /** Reserve a reusable destination before collecting sprite and scene references. */
    public void snapshot(int id, int width, int height) {
        var page = page(id, width, height, Format.RGBA8, 1, LINEAR);
        try (var stack = MemoryStack.stackPush()) {
            page.pixels = null;
            page.allocate(stack);
        }
    }

    public void captureInto(VkCommandBuffer cmd, int id, VulkanTarget source) {
        try (var stack = MemoryStack.stackPush()) {
            textures.get(id).image.copy(stack, cmd, source);
        }
    }

    private Texture page(int id, int width, int height, Format format, int levels, int mode) {
        var page = textures.get(id);
        if (page == null || page.width != width || page.height != height
              || page.format != format || page.levels != levels || page.mode != mode) {
            if (page != null) { page.release(); }
            page = new Texture(width, height, format, levels, mode);
            textures.put(id, page);
        }
        return page;
    }

    /** Release the ID immediately. Already submitted frames retain the old page independently. */
    public void remove(int id) {
        var page = textures.remove(id);
        if (page != null) { page.release(); }
    }

    /** Fullscreen UI backdrop. The input pages share the sprites' sampler pool and in-flight lifetimes. */
    public final class Background implements AutoCloseable {
        private final int[] ids;
        private final Texture[] inputs;
        private final int bytes;
        private long layout, pipeline;
        private ByteBuffer parameters;
        private int position;

        public Background(long cache, VulkanTarget target, ByteBuffer vertex, ByteBuffer fragment, int pages,
              int bytes, boolean composite) {
            ids = new int[pages];
            inputs = new Texture[pages];
            this.bytes = bytes;
            try (var stack = MemoryStack.stackPush()) {
                var result = stack.mallocLong(1);
                var sets = stack.mallocLong(pages);
                for (int i = 0; i < pages; i++) { sets.put(i, setLayout); }
                var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).size(bytes);
                check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                      .pSetLayouts(sets).pPushConstantRanges(range), null, result), "Create UI backdrop layout");
                layout = result.get(0);
                pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.uiPass(), layout, vertex, fragment,
                      VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default(), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                      null, composite ? VulkanGraphicsPipeline.premultiplied(stack)
                            : VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(15));
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        /** Parameters are borrowed until draw. */
        public void queue(ByteBuffer parameters, int[] pages) {
            if (parameters.remaining() != bytes || pages.length != ids.length) {
                throw new IllegalArgumentException("Incorrect UI backdrop parameters");
            }
            this.parameters = parameters;
            System.arraycopy(pages, 0, ids, 0, pages.length);
            position = count;
            background = this;
        }

        private void draw(VkCommandBuffer cmd, MemoryStack stack) {
            var sets = stack.mallocLong(inputs.length);
            for (int i = 0; i < inputs.length; i++) { sets.put(i, inputs[i].set); }
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0, parameters);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, sets, null);
            vkCmdDraw(cmd, 3, 1, 0, 0);
        }

        @Override public void close() {
            vkDestroyPipeline(device, pipeline, null);
            vkDestroyPipelineLayout(device, layout, null);
            pipeline = layout = 0;
        }
    }

    /** Immutable triangles behind the sprite list. Attribute sizes are in floats. */
    public final class Mesh implements AutoCloseable {
        private static final int STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
        private final int vertices, bytes;
        private final VulkanBuffer buffer;
        private long layout, pipeline;
        private ByteBuffer parameters;

        public Mesh(long cache, VulkanTarget target, ByteBuffer vertex, ByteBuffer fragment, float[] data,
              int bytes, int... sizes) {
            int stride = Arrays.stream(sizes).sum();
            vertices = data.length / stride;
            this.bytes = bytes;
            buffer = new VulkanBuffer(gpu, Math.multiplyExact(data.length, Float.BYTES), VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true);
            try (var stack = MemoryStack.stackPush()) {
                buffer.mapped().asFloatBuffer().put(data);
                var result = stack.mallocLong(1);
                var range = VkPushConstantRange.calloc(1, stack).stageFlags(STAGES).size(bytes);
                check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                      .pPushConstantRanges(range), null, result), "Create sprite mesh layout");
                layout = result.get(0);
                var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(stride * Float.BYTES);
                var attributes = VkVertexInputAttributeDescription.calloc(sizes.length, stack);
                int offset = 0;
                for (int i = 0; i < sizes.length; i++) {
                    int format = switch (sizes[i]) {
                        case 1 -> VK_FORMAT_R32_SFLOAT;
                        case 2 -> VK_FORMAT_R32G32_SFLOAT;
                        case 3 -> VK_FORMAT_R32G32B32_SFLOAT;
                        case 4 -> VK_FORMAT_R32G32B32A32_SFLOAT;
                        default -> throw new IllegalArgumentException("Invalid attribute size");
                    };
                    attributes.get(i).location(i).format(format).offset(offset);
                    offset += sizes[i] * Float.BYTES;
                }
                var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                      .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
                pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.uiPass(), layout, vertex, fragment, input,
                      VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, null, VulkanGraphicsPipeline.premultiplied(stack));
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public void queue(ByteBuffer values) {
            if (values.remaining() != bytes) { throw new IllegalArgumentException("Incorrect sprite mesh parameters"); }
            parameters = values;
            mesh = this;
        }

        private void draw(VkCommandBuffer cmd, MemoryStack stack) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(buffer.handle()), stack.longs(0));
            vkCmdPushConstants(cmd, layout, STAGES, 0, parameters);
            vkCmdDraw(cmd, vertices, 1, 0, 0);
        }

        @Override public void close() {
            vkDestroyPipeline(device, pipeline, null);
            vkDestroyPipelineLayout(device, layout, null);
            buffer.close();
        }
    }

    /** Start a new list while retaining textures and space for the previous high-water mark. */
    public void clear() {
        for (int i = 0; i < count; i++) { runs.get(i).page = null; }
        if (background != null) { Arrays.fill(background.inputs, null); background = null; }
        mesh = null;
        used = count = split = sampleCount = 0;
    }

    /**
     * Append four vertices per quad in perimeter order. Each contains x, y, packed ABGR float, u, v.
     * Positions and clip use bottom-left framebuffer pixels. Offset and length are in floats.
     */
    public void quads(int id, float[] data, int offset, int length, int x, int y, int width, int height) {
        quads(id, data, offset, length, x, y, width, height, false);
    }

    /** Additive light uses the same premultiplied pipeline and descriptors as normal sprites. */
    public void quads(int id, float[] data, int offset, int length, int x, int y, int width, int height,
          boolean additive) {
        Objects.checkFromIndexSize(offset, length, data.length);
        if (length % QUAD != 0) { throw new IllegalArgumentException("Incomplete sprite quad"); }
        if (length == 0 || width <= 0 || height <= 0) { return; }
        append(id, data, offset, length, x, y, width, height, additive ? ADDITIVE : 0);
    }

    /** A fragment stage for one textured quad. Shares clip, transform, uploads and painter order with sprites. */
    public final class Filter implements AutoCloseable {
        private final long program;

        public Filter(ByteBuffer fragment) throws IOException {
            try (var stack = MemoryStack.stackPush()) {
                program = VulkanGraphicsPipeline.create(gpu, cache, uiPass, layout,
                      VulkanDevice.readShader(VulkanSprites.class, "sprites.vert"), fragment, input(stack, false),
                      VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, null, VulkanGraphicsPipeline.premultiplied(stack));
            }
        }

        public void quad(int id, float[] data, int x, int y, int width, int height, FloatBuffer values) {
            if (width <= 0 || height <= 0) { return; }
            if (values.remaining() > (PUSH_BYTES - FILTER_OFFSET) / Float.BYTES) {
                throw new IllegalArgumentException("Too many quad parameters");
            }
            append(id, data, 0, QUAD, x, y, width, height, FILTER);
            var run = runs.get(count - 1);
            run.program = program;
            if (run.values == null || run.values.length != values.remaining()) {
                run.values = new float[values.remaining()];
            }
            values.get(values.position(), run.values);
        }

        @Override
        public void close() { vkDestroyPipeline(device, program, null); }
    }

    /** XYZ and UV triples in drawing order, with a linear RGBA8 tint for each run. */
    public void triangles(int id, float[] data, int length, int tint) {
        if (hidden == 0 || length % (3 * VERTEX) != 0) { throw new IllegalArgumentException("Invalid projection"); }
        if (length > 0) { append(id, data, 0, length, 0, 0, 0, 0, tint); }
    }

    private void append(int id, float[] data, int offset, int length, int x, int y, int width, int height, int ink) {
        int end = Math.addExact(used, length);
        if (end > vertices.length) { vertices = Arrays.copyOf(vertices, Math.max(end, vertices.length * 2)); }
        if (!Arrays.equals(vertices, used, end, data, offset, offset + length)) {
            System.arraycopy(data, offset, vertices, used, length);
            dirty.mark(used, end);
        }
        // Filtered quads have independent constants even when they share an atlas page.
        var run = count == split || (ink == FILTER && hidden == 0) || (background != null && background.position == count)
              ? null : runs.get(count - 1);
        if (run == null || run.id != id || run.ink != ink || run.x != x || run.y != y
              || run.w != width || run.h != height) {
            if (runs.size() == count) { runs.add(new Run()); }
            run = runs.get(count++);
            run.id = id;
            run.x = x;
            run.y = y;
            run.w = width;
            run.h = height;
            run.first = used / VERTEX;
            run.ink = ink;
            run.vertices = 0;
        }
        run.vertices += length / VERTEX;
        used = end;
    }

    private static final class Run {
        Texture page;
        long program;
        float[] values;
        // Packed linear tint for projected geometry, blend flags for screen sprites.
        int id, first, vertices, ink, x, y, w, h;
    }

    private void createIndices() {
        indices = new VulkanBuffer(gpu, INDEX_QUADS * 6 * Short.BYTES, VK_BUFFER_USAGE_INDEX_BUFFER_BIT, true);
        var out = indices.mapped().asShortBuffer();
        for (int v = 0; v < INDEX_QUADS * 4; v += 4) {
            out.put((short) v).put((short) (v + 1)).put((short) (v + 2));
            out.put((short) (v + 2)).put((short) (v + 3)).put((short) v);
        }
    }

    private Slot prepare(VkCommandBuffer cmd) {
        if (!dirty.blocks.isEmpty()) {
            for (var slot : slots.values()) { slot.pending.include(dirty); }
            dirty.clear();
        }
        var slot = slots.computeIfAbsent(cmd, ignored -> new Slot());
        slot.retire();
        slot.prepare(cmd);
        return slot;
    }

    /** Project onto visible surfaces and keep a dimmer silhouette where another surface intervenes. */
    public void project(VkCommandBuffer cmd, VulkanTarget target, float[] view, float occluded) {
        var slot = prepare(cmd);
        if (count == 0) { return; }
        try (var stack = MemoryStack.stackPush()) {
            target.beginLines(cmd);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(slot.buffer.handle()), stack.longs(0));
            var set = stack.mallocLong(1);
            var push = stack.malloc(72);
            push.asFloatBuffer().put(view, 0, 16);
            for (int pass = 0; pass < 2; pass++) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pass == 0 ? hidden : pipeline);
                push.putFloat(68, pass == 0 ? occluded : 1);
                for (int i = 0; i < count; i++) {
                    var run = runs.get(i);
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                          set.put(0, run.page.set), null);
                    vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, push.putInt(64, run.ink));
                    vkCmdDraw(cmd, run.vertices, 1, run.first, 0);
                }
            }
            target.end(cmd);
        }
    }

    /** Record a boundary between sprites on either side of a scene draw, even when their states match. */
    public int split() { return split = count; }

    /** Include a scene page in this frame's transfers and fence retention. */
    public void sample(int id) {
        if (sampleCount == samples.length) { samples = Arrays.copyOf(samples, samples.length * 2); }
        samples[sampleCount++] = id;
    }

    /** Called once, outside a render pass, after any widgets have finished updating their glyphs. */
    public void prepareLayers(VkCommandBuffer cmd) {
        prepare(cmd);
        if (count > 0 && indices == null) { createIndices(); }
    }

    /** Native handles can be recycled after disposal. This identifies an actual binding. */
    public long version(int id) { return textures.get(id).version; }

    public long view(int id) {
        var page = textures.get(id);
        return page.surface == null ? page.image.view() : page.surface.colorView();
    }

    public long sampler(int id) { return samplers[textures.get(id).mode]; }

    /** Replay one consecutive range between mesh draws. */
    public void layer(VkCommandBuffer cmd, VulkanTarget target, int first, int end) {
        if (first == end) { return; }
        try (var stack = MemoryStack.stackPush()) {
            int w = target.width(), h = target.height();
            target.beginUi(cmd);
            VulkanGraphicsPipeline.viewport(cmd, w, h, stack);
            drawRuns(cmd, stack, slots.get(cmd), w, h, first, end);
            target.end(cmd);
        }
    }

    /** Record once per slot submission, after the scene. The slot's previous submission must have finished. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target) {
        var slot = prepare(cmd);
        if (count == 0 && background == null && mesh == null) { return; }
        if (indices == null) { createIndices(); }
        try (var stack = MemoryStack.stackPush()) {
            int w = target.width(), h = target.height();
            target.beginUi(cmd);
            VulkanGraphicsPipeline.viewport(cmd, w, h, stack);
            if (mesh != null) { mesh.draw(cmd, stack); }
            if (background != null) {
                if (background.position > 0) {
                    drawRuns(cmd, stack, slot, w, h, 0, background.position);
                    VulkanGraphicsPipeline.viewport(cmd, w, h, stack);
                }
                background.draw(cmd, stack);
            }
            int first = background == null ? 0 : background.position;
            if (first < count) { drawRuns(cmd, stack, slot, w, h, first, count); }
            target.end(cmd);
        }
    }

    private void drawRuns(VkCommandBuffer cmd, MemoryStack stack, Slot slot, int w, int h, int first, int end) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, stack.floats(2f / w, -2f / h));
        vkCmdBindVertexBuffers(cmd, 0, stack.longs(slot.buffer.handle()), stack.longs(0));
        vkCmdBindIndexBuffer(cmd, indices.handle(), 0, VK_INDEX_TYPE_UINT16);
        var clip = VkRect2D.calloc(1, stack);
        var sets = stack.mallocLong(1);
        var coverage = stack.mallocInt(1);
        FloatBuffer parameters = null;
        long current = pipeline;
        int mode = -1;
        long bound = 0;
        int lastLeft = 0, lastBottom = 0, lastRight = w, lastTop = h;
        for (int i = first; i < end; i++) {
            var run = runs.get(i);
            int left = Math.max(0, run.x), bottom = Math.max(0, run.y);
            int right = (int) Math.min(w, (long) run.x + run.w);
            int top = (int) Math.min(h, (long) run.y + run.h);
            if (left >= right || bottom >= top) { continue; }
            if (left != lastLeft || bottom != lastBottom || right != lastRight || top != lastTop) {
                clip.offset().set(left, h - top);
                clip.extent().set(right - left, top - bottom);
                vkCmdSetScissor(cmd, 0, clip);
                lastLeft = left;
                lastBottom = bottom;
                lastRight = right;
                lastTop = top;
            }
            if (run.ink == FILTER) {
                if (current != run.program) {
                    current = run.program;
                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, current);
                }
                if (parameters == null) { parameters = stack.mallocFloat((PUSH_BYTES - FILTER_OFFSET) / Float.BYTES); }
                parameters.clear().put(run.values).flip();
                vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, FILTER_OFFSET, parameters);
            } else if (current != pipeline) {
                current = pipeline;
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            }
            int next = run.page.format.mode | run.ink;
            if (run.ink != FILTER && next != mode) {
                mode = next;
                coverage.put(0, mode);
                vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 8, coverage);
            }
            if (bound != run.page.set) {
                bound = run.page.set;
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, sets.put(0, bound), null);
            }
            for (int j = 0; j < run.vertices / 4; j += INDEX_QUADS) {
                vkCmdDrawIndexed(cmd, 6 * Math.min(INDEX_QUADS, run.vertices / 4 - j), 1, 0, run.first + 4 * j, 0);
            }
        }
    }

    /** Pool immutable page bindings in chunks. A set is reused only after all referencing fences have retired. */
    private long descriptor(MemoryStack stack, long view, int mode) {
        var result = stack.mallocLong(1);
        if (samplers[mode] == 0) {
            boolean linear = (mode & LINEAR) != 0;
            int filter = linear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
            int clamp = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
            int anisotropy = 1 + (mode >> 3);
            var info = VkSamplerCreateInfo.calloc(stack).sType$Default().minFilter(filter).magFilter(filter)
                  .addressModeU((mode & REPEAT_U) != 0 ? VK_SAMPLER_ADDRESS_MODE_REPEAT : clamp)
                  .addressModeV((mode & REPEAT_V) != 0 ? VK_SAMPLER_ADDRESS_MODE_REPEAT : clamp)
                  .addressModeW((mode & REPEAT_U) != 0 ? VK_SAMPLER_ADDRESS_MODE_REPEAT : clamp)
                  .mipmapMode(linear ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                  .anisotropyEnable(anisotropy > 1).maxAnisotropy(anisotropy)
                  .maxLod(VK_LOD_CLAMP_NONE);
            check(vkCreateSampler(device, info, null, result), "Create sprite sampler");
            samplers[mode] = result.get(0);
        }
        if (free.isEmpty()) {
            var sizes = VkDescriptorPoolSize.calloc(1, stack).type(TYPE).descriptorCount(PAGE);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .maxSets(PAGE).pPoolSizes(sizes), null, result), "Create sprite descriptor pool");
            long pool = result.get(0);
            pools.add(pool);
            var layouts = stack.mallocLong(PAGE);
            for (int i = 0; i < PAGE; i++) { layouts.put(i, setLayout); }
            var sets = stack.mallocLong(PAGE);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(layouts), sets), "Allocate sprite descriptors");
            for (int i = 0; i < PAGE; i++) { free.add(sets.get(i)); }
        }
        long set = free.removeLast();
        var image = VkDescriptorImageInfo.calloc(1, stack).sampler(samplers[mode]).imageView(view)
              .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        vkUpdateDescriptorSets(device, VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(set)
              .descriptorCount(1).descriptorType(TYPE).pImageInfo(image), null);
        return set;
    }

    private final class Texture {
        final long version = ++nextVersion;
        final int width, height, levels, mode;
        final Format format;
        int stagingOffset;
        int references = 1; // The ID and each submitted slot hold one reference apiece.
        long lastDraw;
        /** The whole page's pixels while rows of them wait to be sent, and which rows. */
        ByteBuffer pixels;
        int top, rows;
        VulkanImage image;
        VulkanTarget surface;
        int layers = 1;
        long set;

        Texture(int width, int height, Format format, int levels, int mode) {
            this.width = width;
            this.height = height;
            this.format = format;
            this.levels = levels;
            this.mode = mode;
        }

        void release() {
            if (--references != 0) { return; }
            if (image != null) { image.close(); }
            if (surface != null) { surface.close(); }
            if (set != 0) { free.add(set); }
        }

        void allocate(MemoryStack stack) {
            if (image == null) {
                image = switch (format) {
                    case ARRAY, RG16F_ARRAY, R16F_VOLUME ->
                        VulkanImage.table(gpu, width, height, levels, layers, format.vk, format == Format.R16F_VOLUME);
                    default -> VulkanImage.sprite(gpu, width, height, levels, format.vk);
                };
                set = descriptor(stack, image.view(), mode);
            }
        }

        int waitingBytes() { return Math.multiplyExact(rows * width * format.bytes, layers); }

        void copy(VkCommandBuffer cmd, VulkanBuffer staging) {
            try (var stack = MemoryStack.stackPush()) {
                allocate(stack);
                staging.mapped().put(stagingOffset, pixels, top * width * format.bytes, waitingBytes());
                pixels = null;
                image.copy(stack, cmd, staging.handle(), stagingOffset, top, rows);
            }
        }
    }

    /**
     * Track changed sprite runs across frames in flight. One bit per 512 bytes coalesces nearby edits while
     * keeping distant edits (for example the clock and the bottom card) off the unchanged middle of the HUD.
     */
    static final class VertexChanges {
        private static final int BLOCK = 128;
        private final BitSet blocks = new BitSet();
        private int first = Integer.MAX_VALUE, end;

        void mark(int from, int to) {
            blocks.set(from / BLOCK, Math.ceilDiv(to, BLOCK));
            first = Math.min(first, from);
            end = Math.max(end, to);
        }

        void include(VertexChanges changes) {
            blocks.or(changes.blocks);
            first = Math.min(first, changes.first);
            end = Math.max(end, changes.end);
        }

        void upload(FloatBuffer destination, float[] source, int valid, int used) {
            if (valid < used) { mark(valid, used); }
            int limit = Math.min(end, used);
            for (int block = blocks.nextSetBit(0); block >= 0 && block * BLOCK < limit;) {
                int next = blocks.nextClearBit(block);
                int start = Math.max(first, block * BLOCK);
                int stop = Math.min(limit, next * BLOCK);
                if (start < stop) { destination.put(start, source, start, stop - start); }
                block = blocks.nextSetBit(next);
            }
            clear();
        }

        private void clear() {
            blocks.clear();
            first = Integer.MAX_VALUE;
            end = 0;
        }
    }

    private final class Slot {
        final List<Texture> pages = new ArrayList<>();
        VulkanBuffer buffer, staging;
        final VertexChanges pending = new VertexChanges();
        FloatBuffer mapped;
        int valid;

        void retire() {
            for (int i = 0; i < pages.size(); i++) { pages.get(i).release(); }
            pages.clear();
        }

        void prepare(VkCommandBuffer cmd) {
            // Merge edits across intervening frames. Never read back write-combined mapped memory.
            int bytes = Math.multiplyExact(used, Float.BYTES);
            if (bytes > 0 && (buffer == null || buffer.size() < bytes)) {
                buffer = VulkanBuffer.fit(gpu, buffer, bytes, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
                mapped = buffer.mapped().asFloatBuffer();
                valid = 0;
            }
            pending.upload(mapped, vertices, valid, used);
            valid = used;

            // A font page can be created or updated while widgets emit their quads. Resolve IDs after layout.
            sequence++;
            int size = 0;
            int end = count + (background == null ? 0 : background.ids.length);
            int total = end + sampleCount;
            for (int i = 0; i < total; i++) {
                int id = i < count ? runs.get(i).id : i < end ? background.ids[i - count] : samples[i - end];
                var page = textures.get(id);
                if (page == null) {
                    String use = i < count ? "sprite" : i < end ? "background" : "scene";
                    throw new IllegalArgumentException("Unknown " + use + " page " + id);
                }
                if (i < count) { runs.get(i).page = page; }
                else if (i < end) { background.inputs[i - count] = page; }
                if (page.lastDraw == sequence) { continue; }
                page.lastDraw = sequence;
                page.references++;
                pages.add(page);
                if (page.pixels != null) {
                    page.stagingOffset = size;
                    size = Math.addExact(size, VulkanUploads.alignedBytes(page.waitingBytes()));
                }
            }
            // Large first-use atlas uploads should not permanently size each frame's staging allocation.
            if (staging != null && staging.size() > (4 << 20) && size <= staging.size() / 4) {
                staging.close();
                staging = null;
            }
            if (size == 0) { return; }
            staging = VulkanBuffer.fit(gpu, staging, size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            for (int i = 0; i < pages.size(); i++) {
                var page = pages.get(i);
                if (page.pixels != null) { page.copy(cmd, staging); }
            }
        }

        void close() {
            retire();
            if (staging != null) { staging.close(); }
            if (buffer != null) { buffer.close(); }
        }
    }

    @Override
    public void close() {
        clear();
        slots.values().forEach(Slot::close);
        slots.clear();
        textures.values().forEach(Texture::release);
        textures.clear();
        if (indices != null) { indices.close(); }
        vkDestroyPipeline(device, hidden, null);
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, layout, null);
        for (long pool : pools) { vkDestroyDescriptorPool(device, pool, null); }
        pools.clear();
        free.clear();
        vkDestroyDescriptorSetLayout(device, setLayout, null);
        for (long sampler : samplers) { vkDestroySampler(device, sampler, null); }
        Arrays.fill(samplers, 0);
        hidden = pipeline = layout = setLayout = 0;
    }
}
