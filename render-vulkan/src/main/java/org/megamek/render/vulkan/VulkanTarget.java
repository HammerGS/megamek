/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.awt.Rectangle;
import java.util.ArrayList;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Offscreen color, optional object ID and optional reversed depth (near 1, far 0) for one frame slot. Use one graphics
 * queue. The caller owns the command buffer, readback buffer and completion fence. Retire only after completion.
 */
public final class VulkanTarget implements AutoCloseable {
    /** Mask keeps only sampled object IDs and reversed depth for a subsequent fragment pass. */
    public enum Mode { COLOR, DISPLAY, READBACK, SAMPLED, MASK, TEXTURE }

    private static final int[] MASK = { VK_FORMAT_R32_UINT, VK_FORMAT_D32_SFLOAT };

    private static final int[] COLOR = { VK_FORMAT_R8G8B8A8_UNORM };
    private static final int[] WITH_IDS = { VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R32_UINT, VK_FORMAT_D32_SFLOAT };
    private static final int[] DISPLAY = { VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_D32_SFLOAT };
    private static final int[] CANVAS = { VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_D32_SFLOAT };
    private static final int[] UI_FORMATS = { VK_FORMAT_R8G8B8A8_SRGB };
    private static final int[] LINE_FORMATS = { VK_FORMAT_R8G8B8A8_SRGB, VK_FORMAT_D32_SFLOAT };
    private static final int DRAW_STAGES = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
          | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    private static final int WRITES = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;

    private final VulkanDevice gpu;
    private final VkDevice device;
    private final boolean sampled;
    private final boolean filtered;
    private int width, height;
    private final int[] formats;
    private final int depthIndex;
    private final VulkanImage[] images;
    private long pass, primedPass, framebuffer, uiPass, uiFramebuffer, linePass, lineFramebuffer;
    private long fragmentPass, fragmentFramebuffer;
    private long canvasPass, canvasFramebuffer;
    private VulkanImage canvasDepth;
    private long plumePass, plumeFramebuffer;
    private int opacityFormat;
    private VulkanImage opacity;
    private boolean plumes;
    private VulkanImage refractionDepth;
    private Samples vertexSamples;
    private Snapshot snapshot;
    final ArrayList<VulkanMeshPass.Program> idlePrograms = new ArrayList<>();

    public VulkanTarget(VulkanDevice gpu, int width, int height) {
        this(gpu, width, height, Mode.READBACK);
    }

    public VulkanTarget(VulkanDevice gpu, int width, int height, Mode mode) {
        this(gpu, width, height, mode, false);
    }

    private VulkanTarget(VulkanDevice gpu, int width, int height, Mode mode, boolean filtered) {
        this.filtered = filtered;
        sampled = mode == Mode.SAMPLED || mode == Mode.MASK || mode == Mode.TEXTURE;
        formats = switch (mode) {
            case COLOR -> COLOR;
            case TEXTURE -> CANVAS;
            case DISPLAY -> DISPLAY;
            case MASK -> MASK;
            case READBACK, SAMPLED -> WITH_IDS;
        };
        depthIndex = mode == Mode.COLOR ? -1 : formats.length - 1;
        images = new VulkanImage[formats.length];
        this.gpu = gpu;
        this.device = gpu.handle();
        resize(width, height);
    }

    /** The caller must retire submissions using the old images first. Pipelines keep the same render pass. */
    public void resize(int width, int height) {
        if (width <= 0 || height <= 0) { throw new IllegalArgumentException("Empty Vulkan target"); }
        if (width == this.width && height == this.height) { return; }
        if (framebuffer != 0) { releaseAttachments(); }
        this.width = width;
        this.height = height;
        try (var stack = MemoryStack.stackPush()) {
            var views = stack.mallocLong(images.length);
            for (int i = 0; i < images.length; i++) {
                int usage = (sampled ? VK_IMAGE_USAGE_SAMPLED_BIT : VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                      | (i == depthIndex ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
                if (filtered || i == 0 && depthIndex >= 0) { usage |= VK_IMAGE_USAGE_SAMPLED_BIT; }
                if (!sampled && i == depthIndex) {
                    usage |= VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
                }
                images[i] = new VulkanImage(gpu, width, height, formats[i], usage, aspect(i),
                      !sampled && i == 0 ? UI_FORMATS[0] : VK_FORMAT_UNDEFINED);
                views.put(i, images[i].view());
            }
            if (pass == 0) {
                pass = createRenderPass(formats, Load.CLEAR);
                if (!sampled) { uiPass = createRenderPass(UI_FORMATS, Load.ALL); }
            }
            var result = stack.mallocLong(1);
            var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass)
                  .pAttachments(views).width(width).height(height).layers(1);
            check(vkCreateFramebuffer(device, info, null, result), "Create offscreen framebuffer");
            framebuffer = result.get(0);
            if (sampled) {
                if (formats == WITH_IDS) { vertexSamples = new Samples(images, VK_SHADER_STAGE_VERTEX_BIT); }
            } else {
                info.renderPass(uiPass).pAttachments(stack.longs(images[0].alternateView()));
                check(vkCreateFramebuffer(device, info, null, result), "Create UI framebuffer");
                uiFramebuffer = result.get(0);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public long renderPass() { return pass; }
    boolean ownsMeshPass(VulkanDevice owner, long handle) {
        return gpu == owner && handle != 0 && (handle == pass || handle == linePass || handle == uiPass);
    }

    /** After installing the next board, discard any programs it did not take from its predecessor. */
    public void releaseUnusedPipelines() {
        synchronized (idlePrograms) {
            for (var program : idlePrograms) { program.destroy(device); }
            idlePrograms.clear();
        }
    }

    public long uiPass() { requireDisplay(); return uiPass; }
    public long colorImage() { return images[0].handle(); }
    long colorView() { return images[0].view(); }

    /** A single colour output plus depth, compatible with views rendered directly into a sampled texture. */
    public long canvasPass() {
        if (formats == CANVAS) { return pass; }
        if (formats != COLOR) { throw new IllegalStateException("Expected a desktop or texture"); }
        if (canvasPass == 0) { canvasPass = createRenderPass(CANVAS, Load.CANVAS); }
        return canvasPass;
    }

    /** A desktop only needs a depth attachment if a scene actually draws meshes into it. */
    public void beginCanvas(VkCommandBuffer cmd) {
        if (formats == CANVAS) {
            begin(cmd);
            return;
        }
        long scene = canvasPass();
        if (canvasFramebuffer == 0) {
            try (var stack = MemoryStack.stackPush()) {
                var result = stack.mallocLong(1);
                canvasDepth = new VulkanImage(gpu, width, height, CANVAS[1],
                      VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
                var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(scene)
                      .pAttachments(stack.longs(colorView(), canvasDepth.view())).width(width).height(height).layers(1);
                check(vkCreateFramebuffer(device, info, null, result), "Create desktop scene framebuffer");
                canvasFramebuffer = result.get(0);
            }
        }
        begin(cmd, scene, canvasFramebuffer, true, 0, 0, width, height, 0, 0, 0);
    }
    VulkanImage color() { requireDisplay(); return images[0]; }
    public boolean hasIds() { return formats == WITH_IDS; }
    VulkanImage ids() { return images[1]; }

    /** A lower resolution scene has the same render pass contract as its display, plus fragment sampling. */
    public VulkanTarget scaled(int width, int height) {
        requireDisplay();
        if (!hasDepth()) { throw new IllegalStateException("Scene scaling requires depth"); }
        return new VulkanTarget(gpu, width, height, hasIds() ? Mode.READBACK : Mode.DISPLAY, true);
    }

    /** Sample the completed scene in place, then restore the layout used by readback and the next frame. */
    public void filterLayout(MemoryStack stack, VkCommandBuffer cmd, boolean read) {
        filterLayout(stack, cmd, read, 0);
    }

    /** A downsampled screen pass can sample the last attachment without touching colour or IDs. */
    void filterDepth(MemoryStack stack, VkCommandBuffer cmd, boolean read) {
        filterLayout(stack, cmd, read, depthIndex);
    }

    private void filterLayout(MemoryStack stack, VkCommandBuffer cmd, boolean read, int first) {
        int transfer = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, shader = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        int before = VK_PIPELINE_STAGE_TRANSFER_BIT | DRAW_STAGES;
        int fragment = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        var barriers = VkImageMemoryBarrier.calloc(images.length - first, stack);
        for (int i = first; i < images.length; i++) {
            int access = VK_ACCESS_TRANSFER_READ_BIT | (i == depthIndex
                  ? VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT : VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            barriers.get(i - first).sType$Default().image(images[i].handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(read ? transfer : shader).newLayout(read ? shader : transfer)
                  .srcAccessMask(read ? access : VK_ACCESS_SHADER_READ_BIT)
                  .dstAccessMask(read ? VK_ACCESS_SHADER_READ_BIT : access)
                  .subresourceRange().aspectMask(aspect(i)).levelCount(1).layerCount(1);
        }
        vkCmdPipelineBarrier(cmd, read ? before : fragment, read ? fragment : before, 0, null, null, barriers);
    }

    boolean hasDepth() { return depthIndex >= 0; }
    VulkanImage mask() {
        if (formats != MASK) { throw new IllegalStateException("Expected an object mask"); }
        return images[0];
    }
    VulkanImage depth() { return images[depthIndex]; }
    public int width() { return width; }
    public int height() { return height; }

    /** Set 1 has linear color, nearest unsigned ID and nearest reversed depth at bindings 0, 1 and 2. */
    public long sampledLayout() { return vertexSamples().layout; }

    /** Reacquire after resizing. The new set has an identical layout. */
    public long sampledSet() { return vertexSamples().set; }

    private Samples vertexSamples() {
        if (vertexSamples == null) { throw new IllegalStateException("No sampled target"); }
        return vertexSamples;
    }

    private void requireDisplay() {
        if (sampled) { throw new IllegalStateException("Sampled targets have no UI or transfer source"); }
    }

    private int aspect(int i) { return i == depthIndex ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT; }

    /** The line pass loads color and depth. Omit the ID plane entirely so blending cannot change a pick. */
    long linePass() {
        requireDisplay();
        if (depthIndex < 0) { throw new IllegalStateException("World lines require a depth attachment"); }
        if (linePass == 0) { linePass = createRenderPass(LINE_FORMATS, Load.ALL); }
        return linePass;
    }

    void beginLines(VkCommandBuffer cmd) {
        if (lineFramebuffer == 0) { lineFramebuffer = worldFramebuffer(linePass()); }
        begin(cmd, linePass, lineFramebuffer, false, 0, 0, width, height, 0, 0, 0);
    }

    /** Accumulate the opacity of the visible smoke along the same rays that colour the scene. */
    long plumePass() {
        requireDisplay();
        if (plumePass == 0) {
            try (var stack = MemoryStack.stackPush()) {
                opacityFormat = gpu.imageFormat(stack, VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT
                      | VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BLEND_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT,
                      VK_FORMAT_R8_UNORM, VK_FORMAT_R8G8B8A8_UNORM);
            }
            plumePass = createRenderPass(new int[] { LINE_FORMATS[0], opacityFormat, LINE_FORMATS[1] }, Load.PLUMES);
        }
        return plumePass;
    }

    void beginPlumes(VkCommandBuffer cmd) {
        if (plumeFramebuffer == 0) {
            long pass = plumePass();
            opacity = new VulkanImage(gpu, width, height, opacityFormat,
                  VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
            plumeFramebuffer = worldFramebuffer(pass);
        }
        begin(cmd, plumePass, plumeFramebuffer, true, 0, 0, width, height, 0, 0, 0);
        plumes = true;
    }

    public boolean hasPlumes() { return plumes; }
    VulkanImage plumeOpacity() { return plumes ? opacity : null; }
    /** The opaque depth already copied for this frame's refraction regions, if any. */
    VulkanImage refractionDepth() { return refractionDepth; }

    /** Pieces occlude one another but never replace the ID of a live unit or tile. */
    long fragmentPass() {
        requireDisplay();
        if (fragmentPass == 0) { fragmentPass = createRenderPass(LINE_FORMATS, Load.FRAGMENTS); }
        return fragmentPass;
    }

    void beginFragments(VkCommandBuffer cmd) {
        if (fragmentFramebuffer == 0) { fragmentFramebuffer = worldFramebuffer(fragmentPass()); }
        begin(cmd, fragmentPass, fragmentFramebuffer, false, 0, 0, width, height, 0, 0, 0);
    }

    private long worldFramebuffer(long renderPass) {
        try (var stack = MemoryStack.stackPush()) {
            var out = stack.mallocLong(1);
            long color = images[0].alternateView(), depth = images[depthIndex].view();
            var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(renderPass)
                  .pAttachments(renderPass == plumePass ? stack.longs(color, opacity.view(), depth)
                        : stack.longs(color, depth))
                  .width(width).height(height).layers(1);
            check(vkCreateFramebuffer(device, info, null, out), "Create world overlay framebuffer");
            return out.get(0);
        }
    }

    // The board and refraction passes share a framebuffer. UI binds the sRGB view of the same color image.
    private enum Load { CLEAR, DEPTH, ALL, FRAGMENTS, PLUMES, CANVAS }

    private long createRenderPass(int[] formats, Load load) {
        boolean hasDepth = formats.length > 1;
        boolean mesh = hasDepth && formats == this.formats && formats != CANVAS;
        boolean plume = load == Load.PLUMES;
        boolean lines = formats == LINE_FORMATS && load == Load.ALL || plume;
        boolean preserve = load == Load.ALL || load == Load.FRAGMENTS || plume;
        int depthSlot = formats.length - 1;
        try (var stack = MemoryStack.stackPush()) {
            int endLayout = sampled ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
            var attachments = VkAttachmentDescription.calloc(formats.length, stack);
            for (int i = 0; i < formats.length; i++) {
                attachments.get(i).format(formats[i]).samples(VK_SAMPLE_COUNT_1_BIT)
                      .loadOp(preserve ? VK_ATTACHMENT_LOAD_OP_LOAD : VK_ATTACHMENT_LOAD_OP_CLEAR)
                      .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                      .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                      .initialLayout(preserve ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK_IMAGE_LAYOUT_UNDEFINED)
                      .finalLayout(endLayout);
            }
            if (formats == CANVAS) {
                // Only colour survives a layer. The temporary depth image is never sampled or transferred.
                attachments.get(depthSlot).storeOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                      .finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            }
            if (load == Load.CANVAS) {
                attachments.get(0).loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).initialLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            }
            if (load == Load.DEPTH) {
                attachments.get(depthSlot).loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                      .initialLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            }
            if (plume) {
                attachments.get(1).loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                      .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
            // Keep the same mesh shaders and blend states. Display discards output 1 without an ID attachment.
            var colors = VkAttachmentReference.calloc(mesh || plume ? 2 : 1, stack);
            colors.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            if (mesh || plume) {
                colors.get(1).attachment(depthSlot == 1 ? VK_ATTACHMENT_UNUSED : 1)
                      .layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            }
            var depth = hasDepth ? VkAttachmentReference.calloc(stack).attachment(depthSlot)
                  .layout(lines ? VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL
                        : VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) : null;
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                  .colorAttachmentCount(colors.remaining()).pColorAttachments(colors).pDepthStencilAttachment(depth);
            if (lines) {
                // Keep the post-water depth on the tile. Volumes read the exact pixel the other overlays test.
                var input = VkAttachmentReference.calloc(1, stack).attachment(depthSlot)
                      .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL);
                subpass.pInputAttachments(input);
            }

            // Even a discard must wait for the previous consumer. Make the stores and final transitions
            // visible to the next copy or vertex read, including when two frames overlap on this queue.
            int consumer = sampled ? VK_PIPELINE_STAGE_VERTEX_SHADER_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT;
            if (formats == MASK) { consumer = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT; }
            int access = sampled ? VK_ACCESS_SHADER_READ_BIT : VK_ACCESS_TRANSFER_READ_BIT;
            if (formats == CANVAS) {
                // Use the same dependencies on both sides of a render-to-texture pipeline.
                consumer = VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
                access = VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_SHADER_READ_BIT;
            }
            if (plume) {
                consumer |= VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
                access |= VK_ACCESS_SHADER_READ_BIT;
            }
            int stages = hasDepth ? DRAW_STAGES : VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            int writes = hasDepth ? WRITES : VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            int reads = VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                  | (hasDepth ? VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT : 0);
            if (lines) {
                stages |= VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;
                reads |= VK_ACCESS_INPUT_ATTACHMENT_READ_BIT | VK_ACCESS_SHADER_READ_BIT;
            }
            var deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                  .srcStageMask(stages | consumer).srcAccessMask(writes | access)
                  .dstStageMask(stages).dstAccessMask(writes | reads);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL).srcStageMask(stages)
                  .srcAccessMask(lines ? writes | reads : writes)
                  .dstStageMask(consumer).dstAccessMask(access);
            var result = stack.mallocLong(1);
            var info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachments)
                  .pSubpasses(subpass).pDependencies(deps);
            check(vkCreateRenderPass(device, info, null, result), "Create offscreen render pass");
            return result.get(0);
        }
    }

    public void begin(VkCommandBuffer cmd) { begin(cmd, false); }

    /** Keep only the depth just written for ambient visibility. Clear both scene colour and picking IDs. */
    public void begin(VkCommandBuffer cmd, boolean keepDepth) {
        if (keepDepth && primedPass == 0) {
            if (!hasDepth()) { throw new IllegalStateException("No camera depth to retain"); }
            primedPass = createRenderPass(formats, Load.DEPTH);
        }
        begin(cmd, keepDepth ? primedPass : pass, framebuffer, true, 0, 0, width, height, .035f, .055f, .075f);
    }

    public void begin(VkCommandBuffer cmd, float red, float green, float blue) {
        begin(cmd, pass, framebuffer, true, 0, 0, width, height, red, green, blue);
    }

    /** After the board's end(), blend linear UI colors over the encoded board. Call end() before copy or display. */
    public void beginUi(VkCommandBuffer cmd) {
        begin(cmd, uiPass(), uiFramebuffer, false, 0, 0, width, height, 0, 0, 0);
    }

    private void begin(VkCommandBuffer cmd, long renderPass, long target, boolean clear, int x, int y, int w, int h,
          float red, float green, float blue) {
        if (clear && renderPass != plumePass) {
            plumes = false;
            refractionDepth = null;
        }
        try (var stack = MemoryStack.stackPush()) {
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(renderPass).framebuffer(target);
            if (clear) {
                var values = VkClearValue.calloc(renderPass == canvasPass ? 2 : images.length, stack);
                // calloc leaves ID, reversed depth and the support map's empty color at zero.
                if (!sampled) {
                    values.get(0).color().float32(0, red).float32(1, green).float32(2, blue).float32(3, 1f);
                }
                info.pClearValues(values);
            }
            info.renderArea().offset().set(x, y);
            info.renderArea().extent().set(w, h);
            vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
        }
    }

    public void end(VkCommandBuffer cmd) { vkCmdEndRenderPass(cmd); }

    public int readbackBytes() {
        requireDisplay();
        return Math.multiplyExact(images.length * Integer.BYTES, Math.multiplyExact(width, height));
    }

    /**
     * After end(), copy tight four-byte planes (RGBA, optional unsigned ID, optional float depth) to the supplied byte
     * offset. The caller must synchronize transfer writes before reading or reusing the destination range.
     */
    public void copyTo(VkCommandBuffer cmd, long buffer, long offset) {
        requireDisplay();
        long bytes = (long) width * height * Integer.BYTES;
        if (offset < 0 || (offset & 3) != 0 || offset > Long.MAX_VALUE - images.length * bytes) {
            throw new IllegalArgumentException("Invalid readback offset");
        }
        try (var stack = MemoryStack.stackPush()) {
            var region = VkBufferImageCopy.calloc(1, stack);
            region.imageExtent().set(width, height, 1);
            region.imageSubresource().layerCount(1);
            for (int i = 0; i < images.length; i++) {
                region.bufferOffset(offset + i * bytes);
                region.imageSubresource().aspectMask(aspect(i));
                vkCmdCopyImageToBuffer(cmd, images[i].handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, region);
            }
        }
    }

    /** Set 1 bindings 0 and 1 sample the opaque color and depth. Identical layouts work across target resizes. */
    public long snapshotLayout() { return snapshot(true).samples.layout; }

    private Snapshot snapshot(boolean refraction) {
        requireDisplay();
        if (depthIndex < 0) { throw new IllegalStateException("Snapshot requires a depth attachment"); }
        if (snapshot == null) { snapshot = new Snapshot(); }
        if (refraction && snapshot.samples == null) { snapshot.prepareRefraction(); }
        return snapshot;
    }

    /** Preserve the latest display color. A composite reads depth directly from the line pass. */
    VulkanImage copyColor(VkCommandBuffer cmd) {
        var saved = snapshot(false);
        saved.copyColor(cmd, 0, 0, width, height);
        return saved.copies[0];
    }

    /** Heat shimmer samples the shared colour copy. Depth stays read-only in the line pass. */
    long colorLayout() { return snapshot(false).color().layout; }

    long heatColor(VkCommandBuffer cmd, int x, int y, int w, int h) {
        var saved = snapshot(false);
        saved.copyColor(cmd, x, y, w, h);
        return saved.color().set;
    }

    /**
     * After the opaque end(), freeze color and depth for refraction, then load the existing attachments.
     * Bind the returned set for this target and call end() before readback or presentation.
     */
    public long beginOverlay(VkCommandBuffer cmd) {
        var saved = snapshot(true);
        saved.single[0].setBounds(0, 0, width, height);
        return beginOverlay(cmd, saved.single[0], saved.single, 1);
    }

    /** Snapshot disjoint sample footprints in one transfer per attachment, then render their shared overlay. */
    public long beginOverlay(VkCommandBuffer cmd, Rectangle bounds, Rectangle[] areas, int count) {
        if (bounds.isEmpty() || bounds.x < 0 || bounds.y < 0
              || bounds.x > width - bounds.width || bounds.y > height - bounds.height) {
            throw new IllegalArgumentException("Overlay outside target");
        }
        var saved = snapshot(true);
        saved.copy(cmd, saved.copies.length, areas, count);
        refractionDepth = saved.copies[1];
        begin(cmd, saved.overlay, framebuffer, false, bounds.x, bounds.y, bounds.width, bounds.height, 0, 0, 0);
        return saved.samples.set;
    }

    /** Bind the supplied views without owning their images. Only the first attachment uses filtering. */
    private final class Samples implements AutoCloseable {
        private long layout, nearest, linear, pool, set;

        Samples(VulkanImage[] sources, int stage) {
            try (var stack = MemoryStack.stackPush()) {
                var bindings = VkDescriptorSetLayoutBinding.calloc(sources.length, stack);
                for (int i = 0; i < sources.length; i++) {
                    bindings.get(i).binding(i).descriptorCount(1).stageFlags(stage)
                          .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
                }
                var result = stack.mallocLong(1);
                var info = VkSamplerCreateInfo.calloc(stack).sType$Default()
                      .minFilter(VK_FILTER_NEAREST).magFilter(VK_FILTER_NEAREST)
                      .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                      .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                      .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
                check(vkCreateSampler(device, info, null, result), "Create nearest sampler");
                nearest = result.get(0);
                info.minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR);
                check(vkCreateSampler(device, info, null, result), "Create linear sampler");
                linear = result.get(0);
                check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                      .pBindings(bindings), null, result), "Create sampled image layout");
                layout = result.get(0);
                var sizes = VkDescriptorPoolSize.calloc(1, stack).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                      .descriptorCount(sources.length);
                check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1)
                      .pPoolSizes(sizes), null, result), "Create sampled image pool");
                pool = result.get(0);
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                      .descriptorPool(pool).pSetLayouts(stack.longs(layout)), result), "Allocate sample set");
                set = result.get(0);
                var writes = VkWriteDescriptorSet.calloc(sources.length, stack);
                for (int i = 0; i < sources.length; i++) {
                    var image = VkDescriptorImageInfo.calloc(1, stack).imageView(sources[i].view())
                          .sampler(i == 0 ? linear : nearest)
                          .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1).pImageInfo(image)
                          .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
                }
                vkUpdateDescriptorSets(device, writes, null);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        @Override
        public void close() {
            vkDestroyDescriptorPool(device, pool, null);
            vkDestroyDescriptorSetLayout(device, layout, null);
            vkDestroySampler(device, linear, null);
            vkDestroySampler(device, nearest, null);
        }
    }

    /** Composites and refraction share the color copy. Only refractive draws sample displaced depth. */
    private final class Snapshot implements AutoCloseable {
        private final Rectangle[] single = { new Rectangle() };
        private final int[] sources = { 0, depthIndex };
        private final VulkanImage[] copies = { copyImage(0), null };
        private long overlay;
        private Samples samples, color;

        Samples color() {
            if (color == null) { color = new Samples(new VulkanImage[] { copies[0] }, VK_SHADER_STAGE_FRAGMENT_BIT); }
            return color;
        }

        private VulkanImage copyImage(int source) {
            return new VulkanImage(gpu, width, height, formats[source],
                  VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, aspect(source));
        }

        void prepareRefraction() {
            if (overlay == 0) { overlay = createRenderPass(formats, Load.ALL); }
            if (copies[1] == null) { copies[1] = copyImage(depthIndex); }
            samples = new Samples(copies, VK_SHADER_STAGE_FRAGMENT_BIT);
        }

        void copyColor(VkCommandBuffer cmd, int x, int y, int w, int h) {
            single[0].setBounds(x, y, w, h);
            copy(cmd, 1, single, 1);
        }

        void copy(VkCommandBuffer cmd, int count, Rectangle[] areas, int areaCount) {
            try (var stack = MemoryStack.stackPush()) {
                // Discard the prior snapshot only after all displaced samples from earlier frames have finished.
                var barriers = VkImageMemoryBarrier.calloc(count, stack);
                for (int i = 0; i < count; i++) {
                    barriers.get(i).sType$Default().image(copies[i].handle())
                          .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                          .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                          .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                          .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).subresourceRange()
                          .aspectMask(aspect(sources[i])).levelCount(1).layerCount(1);
                }
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                      VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barriers);
                var regions = VkImageCopy.calloc(areaCount, stack);
                for (int j = 0; j < areaCount; j++) {
                    var area = areas[j];
                    var region = regions.get(j);
                    region.srcOffset().set(area.x, area.y, 0);
                    region.dstOffset().set(area.x, area.y, 0);
                    region.extent().set(area.width, area.height, 1);
                }
                for (int i = 0; i < count; i++) {
                    int source = sources[i];
                    for (int j = 0; j < areaCount; j++) {
                        var region = regions.get(j);
                        region.srcSubresource().aspectMask(aspect(source)).layerCount(1);
                        region.dstSubresource().aspectMask(aspect(source)).layerCount(1);
                    }
                    vkCmdCopyImage(cmd, images[source].handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                          copies[i].handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
                    barriers.get(i).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                          .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                          .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                }
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                      0, null, null, barriers);
            }
        }

        @Override
        public void close() {
            if (color != null) { color.close(); }
            if (samples != null) { samples.close(); }
            vkDestroyRenderPass(device, overlay, null);
            for (var copy : copies) { if (copy != null) { copy.close(); } }
        }
    }

    /** Retire snapshot copies after the last submission that reads them has finished. */
    public void releaseSnapshot() {
        refractionDepth = null;
        if (snapshot != null) { snapshot.close(); snapshot = null; }
    }

    private void releaseAttachments() {
        releaseSnapshot();
        if (vertexSamples != null) { vertexSamples.close(); vertexSamples = null; }
        vkDestroyFramebuffer(device, canvasFramebuffer, null);
        canvasFramebuffer = 0;
        if (canvasDepth != null) { canvasDepth.close(); canvasDepth = null; }
        vkDestroyFramebuffer(device, lineFramebuffer, null);
        lineFramebuffer = 0;
        vkDestroyFramebuffer(device, fragmentFramebuffer, null);
        fragmentFramebuffer = 0;
        vkDestroyFramebuffer(device, plumeFramebuffer, null);
        plumeFramebuffer = 0;
        if (opacity != null) { opacity.close(); opacity = null; }
        plumes = false;
        vkDestroyFramebuffer(device, uiFramebuffer, null);
        vkDestroyFramebuffer(device, framebuffer, null);
        uiFramebuffer = framebuffer = 0;
        for (int i = 0; i < images.length; i++) {
            if (images[i] != null) { images[i].close(); images[i] = null; }
        }
    }

    @Override
    public void close() {
        releaseUnusedPipelines();
        releaseAttachments();
        vkDestroyRenderPass(device, canvasPass, null);
        canvasPass = 0;
        vkDestroyRenderPass(device, linePass, null);
        linePass = 0;
        vkDestroyRenderPass(device, fragmentPass, null);
        fragmentPass = 0;
        vkDestroyRenderPass(device, plumePass, null);
        plumePass = 0;
        vkDestroyRenderPass(device, uiPass, null);
        vkDestroyRenderPass(device, primedPass, null);
        vkDestroyRenderPass(device, pass, null);
        uiPass = pass = 0;
    }
}
