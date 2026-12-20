/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanInstancePass.Slice;

/**
 * Indexed geometry with fixed topology, fixed-capacity runs and placements, and a compacted command stream.
 * Compatible draw ranges share the arena and a single cull. Upload once per revision. The owner
 * must retire the last draw before overwriting the visibility ranges or closing this batch.
 */
public final class VulkanIndexedBatch implements AutoCloseable {
    private static final int USAGE = VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
          | VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
    static final int MESH_USAGE = USAGE | VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
    private static final int VERTEX_FLOATS = 16;
    private static final int VERTEX_BYTES = VERTEX_FLOATS * Float.BYTES;
    private static final int MAX_UPDATE_BYTES = 64 << 10;

    /** Copy across small holes to avoid another staging copy command for a handful of instances. */
    private static final int MIN_GAP_WORDS = 4096 / Float.BYTES;

    private final VulkanBuffer arena;
    private final VulkanBuffer meshData;
    private final VulkanGeometry.Cache retained;
    private final VulkanInstancePass visibility;
    private final VulkanWireframe wire;
    private final long[] pages;
    private long descriptor, wireDescriptor;
    private final Layout layout;
    private final int count, boundVectors, vertexCount, indexCount;
    private final int[] firstInstances, offsets;
    private final int writableRuns, singles;
    private ByteBuffer scratch;
    private FloatBuffer updates;

    private record Layout(int indices, int meshBytes, int source, int runs, int groups, int spheres, int commands, int edges,
          int visible, int size) { }

    private static Layout layout(VulkanDevice gpu, float[] vertices, int[] indices, float[] instances, int[] jobs,
          int[] parts, float[] bounds, int[] commands, VulkanWireframe wire, VulkanGeometry geometry) {
        int vertexCount = geometry == null ? vertices.length / VERTEX_FLOATS : geometry.vertices();
        if (wire != null) { wire.checkBounds(vertexCount, commands.length / InstancePass.COMMAND_WORDS); }
        int align = Math.max(16, Math.toIntExact(gpu.storageAlignment()));
        int indexOffset = geometry == null ? Math.multiplyExact(vertexCount, VERTEX_BYTES) : geometry.indexOffset();
        int meshBytes = after(indexOffset, geometry == null ? indices.length : geometry.indices(), align);
        // A retained mesh has no instance or command data. Transient batches keep a single allocation.
        int source = geometry == null ? meshBytes : 0;
        int runs = after(source, instances.length, align);
        int groups = after(runs, jobs.length, align);
        int spheres = after(groups, parts.length, align);
        int commandOffset = after(spheres, bounds.length, align);
        int edges = after(commandOffset, commands.length, align);
        int visibleOffset = wire == null ? edges : after(edges, wire.draws() * InstancePass.COMMAND_WORDS, align);
        int size = after(visibleOffset, instances.length, align);
        return new Layout(indexOffset, meshBytes, source, runs, groups, spheres, commandOffset, edges, visibleOffset, size);
    }

    /**
     * Only disjoint, draw-ordered runs can be updated in place. Alternative meshes can follow the primary
     * draws, sharing one job and its output. Cull only one alternative for a given job before consuming it.
     */
    private static boolean ordered(int[] jobs, int[] parts, int count, int capacity) {
        int runs = jobs.length / InstancePass.JOB_WORDS;
        if (runs > count || jobs.length != runs * InstancePass.JOB_WORDS
              || parts.length != count * InstancePass.PART_WORDS) {
            return false;
        }
        for (int i = runs; i < count; i++) {
            int part = i * InstancePass.PART_WORDS;
            int run = parts[part];
            if (run < 0 || run >= runs || parts[part + 1] != 1
                  || parts[part + 3] != jobs[run * InstancePass.JOB_WORDS]) { return false; }
        }
        for (int i = runs - 1; i >= 0; i--) {
            int part = i * InstancePass.PART_WORDS, job = i * InstancePass.JOB_WORDS;
            int first = parts[part + 3];
            if (parts[part] != i || parts[part + 1] != 1 || first < 0 || jobs[job] != first
                  || jobs[job + 1] != first || jobs[job + 2] < 0 || jobs[job + 2] > capacity - first) {
                return false;
            }
            capacity = first;
        }
        return true;
    }

    private interface Region {
        void copy(int first, int words);
    }

    /**
     * For ordered jobs, count and optionally upload only the occupied spans. Compute reads each run's live
     * prefix. When growing it, callers must supply all newly visible records. Capacity never changes.
     */
    private static int initialWords(int[] jobs, Region region) {
        int start = 0, end = 0, words = 0;
        for (int i = 0; i < jobs.length; i += InstancePass.JOB_WORDS) {
            if (jobs[i + 2] == 0) { continue; }
            int first = jobs[i] * InstancePass.INSTANCE_FLOATS;
            if (end == 0) {
                start = first;
            } else if (first - end >= MIN_GAP_WORDS) {
                if (region != null) { region.copy(start, end - start); }
                words += end - start;
                start = first;
            }
            end = first + jobs[i + 2] * InstancePass.INSTANCE_FLOATS;
        }
        if (region != null && end > start) { region.copy(start, end - start); }
        return words + end - start;
    }

    /** Staging bytes, excluding the output instances generated by compute. */
    public static int uploadBytes(VulkanDevice gpu, float[] vertices, int[] indices, float[] instances, int[] jobs,
          int[] parts, float[] bounds, int[] commands) {
        return uploadBytes(gpu, vertices, indices, instances, jobs, parts, bounds, commands, null);
    }

    public static int uploadBytes(VulkanDevice gpu, float[] vertices, int[] indices, float[] instances, int[] jobs,
          int[] parts, float[] bounds, int[] commands, VulkanWireframe wire) {
        return uploadBytes(gpu, vertices, indices, instances, jobs, parts, bounds, commands, wire, null, null);
    }

    /** A retained batch may reserve its replacement here, before the caller sizes the upload buffer. */
    public static int uploadBytes(VulkanDevice gpu, float[] vertices, int[] indices, float[] instances, int[] jobs,
          int[] parts, float[] bounds, int[] commands, VulkanWireframe wire, VulkanGeometry geometry,
          VulkanGeometry.Cache retained) {
        var layout = layout(gpu, vertices, indices, instances, jobs, parts, bounds, commands, wire, geometry);
        int saved = retained == null ? 0 : retained.reserve(gpu, layout.meshBytes, geometry);
        // Buffer copies skip the padding between independently aligned destinations.
        int placements = ordered(jobs, parts, commands.length / InstancePass.COMMAND_WORDS,
              instances.length / InstancePass.INSTANCE_FLOATS) ? initialWords(jobs, null) : instances.length;
        int words = vertices.length + indices.length + placements + jobs.length + parts.length + bounds.length;
        return words * Integer.BYTES + (layout.visible - layout.commands) - saved;
    }

    /** Commands and part records follow InstancePass. Part W is the first output instance. */
    public VulkanIndexedBatch(VulkanDevice gpu, VulkanInstancePass visibility, VulkanUploads uploads,
          float[] vertices, int[] indices, float[] instances, int[] jobs, int[] parts, float[] bounds,
          int[] commands, boolean explicitOffsets) {
        this(gpu, visibility, uploads, vertices, indices, instances, jobs, parts, bounds, commands, explicitOffsets, null);
    }

    public VulkanIndexedBatch(VulkanDevice gpu, VulkanInstancePass visibility, VulkanUploads uploads,
          float[] vertices, int[] indices, float[] instances, int[] jobs, int[] parts, float[] bounds,
          int[] commands, boolean explicitOffsets, VulkanWireframe wire) {
        this(gpu, visibility, uploads, vertices, indices, instances, jobs, parts, bounds, commands, explicitOffsets,
              wire, null, null);
    }

    /** A retained arena outlives the batch. Descriptors still belong to this visibility pass. */
    public VulkanIndexedBatch(VulkanDevice gpu, VulkanInstancePass visibility, VulkanUploads uploads,
          float[] vertices, int[] indices, float[] instances, int[] jobs, int[] parts, float[] bounds,
          int[] commands, boolean explicitOffsets, VulkanWireframe wire, VulkanGeometry geometry,
          VulkanGeometry.Cache retained) {
        if ((geometry == null) != (retained == null)) { throw new IllegalArgumentException("Missing geometry or cache"); }
        this.retained = retained;
        this.visibility = visibility;
        this.wire = wire;
        pages = wire == null ? null : new long[wire.pages()];
        count = commands.length / InstancePass.COMMAND_WORDS;
        if (count * InstancePass.COMMAND_WORDS != commands.length || count * InstancePass.PART_WORDS != parts.length
              || vertices.length % VERTEX_FLOATS != 0 || instances.length % InstancePass.INSTANCE_FLOATS != 0
              || (count != 0 && bounds.length == 0) || bounds.length % 4 != 0) {
            throw new IllegalArgumentException("Invalid indexed batch");
        }
        vertexCount = geometry == null ? vertices.length / VERTEX_FLOATS : geometry.vertices();
        indexCount = geometry == null ? indices.length : geometry.indices();
        boundVectors = bounds.length / 4;
        firstInstances = new int[count + 1];
        firstInstances[count] = instances.length / InstancePass.INSTANCE_FLOATS;
        offsets = explicitOffsets || !gpu.indirectFirstInstance() ? firstInstances : null;
        layout = layout(gpu, vertices, indices, instances, jobs, parts, bounds, commands, wire, geometry);
        // Empty static scenes can still draw independent dynamic batches and a background.
        if (count == 0) {
            if (layout.size != 0 || layout.meshBytes != 0) { throw new IllegalArgumentException("Unused geometry in empty batch"); }
            writableRuns = singles = 0;
            arena = meshData = null;
            return;
        }
        arena = new VulkanBuffer(gpu, layout.size, USAGE, false);
        try {
            meshData = retained == null ? arena : retained.acquire(gpu, layout.meshBytes, geometry);
            int[] indirect = Arrays.copyOf(commands, (layout.visible - layout.commands) / 4);
            writableRuns = ordered(jobs, parts, count, firstInstances[count]) ? jobs.length / InstancePass.JOB_WORDS : 0;
            for (int i = count - 1; i >= 0; i--) {
                int first = parts[i * InstancePass.PART_WORDS + 3];
                firstInstances[i] = first;
                int at = i * InstancePass.COMMAND_WORDS;
                int instance = offsets == null ? first : 0;
                indirect[at + 4] = instance;
                if (wire != null && i < wire.draws()) {
                    // DrawIndirect reads four words. Keep the indexed stride so the same cull writes its count.
                    int edge = (layout.edges - layout.commands) / 4 + at;
                    indirect[edge] = commands[at];
                    indirect[edge + 2] = commands[at + 2];
                    indirect[edge + 3] = instance;
                }
            }
            // A job with one live instance can grow. Only pack draws with at most one reserved record.
            int prefix = 0;
            while (prefix < writableRuns && runLimit(prefix) - firstInstances[prefix] <= 1) { prefix++; }
            singles = prefix;
            descriptor = bindings(layout.commands, count, instances.length, jobs.length, bounds.length);
            if (wire != null && wire.draws() > 0) {
                wireDescriptor = bindings(layout.edges, wire.draws(), instances.length, jobs.length, bounds.length);
                for (int i = 0; i < pages.length; i++) {
                    pages[i] = visibility.vertices(new Slice(meshData.handle(), (long) wire.base(i) * VERTEX_BYTES,
                          (long) wire.vertices(i) * VERTEX_BYTES));
                }
            }
            if (retained == null) {
                upload(uploads, 0, vertices);
                upload(uploads, layout.indices, indices);
            } else {
                retained.upload(geometry, uploads, vertices, indices);
            }
            if (writableRuns > 0) {
                initialWords(jobs, (start, words) -> uploads.copyTo(arena, layout.source + start * Float.BYTES, words,
                      (dst, first, n) -> dst.asFloatBuffer().put(instances, start + first, n)));
            } else {
                upload(uploads, layout.source, instances);
            }
            upload(uploads, layout.runs, jobs);
            upload(uploads, layout.groups, parts);
            upload(uploads, layout.spheres, bounds);
            upload(uploads, layout.commands, indirect);
        } catch (RuntimeException | Error failure) {
            try {
                uploads.await();
            } finally {
                close();
            }
            throw failure;
        }
    }

    private void upload(VulkanUploads uploads, int offset, float[] data) {
        uploads.copyTo(arena, offset, data.length, (dst, first, count) -> dst.asFloatBuffer().put(data, first, count));
    }

    private void upload(VulkanUploads uploads, int offset, int[] data) {
        uploads.copyTo(arena, offset, data.length, (dst, first, count) -> dst.asIntBuffer().put(data, first, count));
    }

    private long bindings(int offset, int draws, int floats, int jobs, int bounds) {
        return visibility.bindings(slice(layout.source, floats), slice(layout.visible, floats),
              slice(layout.runs, jobs), slice(offset, draws * InstancePass.COMMAND_WORDS),
              slice(layout.groups, count * InstancePass.PART_WORDS), slice(layout.spheres, bounds));
    }

    private static int after(int offset, int words, int alignment) {
        return Math.toIntExact((offset + words * 4L + alignment - 1) & -alignment);
    }

    private Slice slice(int offset, int words) {
        return new Slice(arena.handle(), offset, (long) words * Integer.BYTES);
    }

    // vkCmdUpdateBuffer copies the data at record time. Share one native window across all updates and frame slots.
    private void reserveUpdates(int bytes) {
        int capacity = Math.min(MAX_UPDATE_BYTES, bytes);
        if (scratch != null && scratch.capacity() >= capacity) { return; }
        var next = MemoryUtil.memAlloc(capacity);
        if (scratch != null) { MemoryUtil.memFree(scratch); }
        scratch = next;
        updates = scratch.asFloatBuffer();
    }

    /**
     * Replace complete 16-float vertices starting at an absolute vertex index. Record outside a render pass,
     * before any shadow or camera draw that needs this pose. This update handles its own barriers. Keep the
     * original culling bounds conservative for the deformation or update them separately.
     */
    public void updateVertices(VkCommandBuffer cmd, int firstVertex, float[] vertices) {
        if (vertices.length % VERTEX_FLOATS != 0) { throw new IllegalArgumentException("Expected complete vertices"); }
        Objects.checkFromIndexSize(firstVertex, vertices.length / VERTEX_FLOATS, vertexCount);
        if (vertices.length == 0) { return; }
        if (retained != null) { retained.verticesChanged(firstVertex, vertices.length / VERTEX_FLOATS); }
        int start = firstVertex * VERTEX_BYTES, bytes = vertices.length * Float.BYTES;
        reserveUpdates(bytes);
        // Filled and shadow passes fetch attributes. Wireframe indexes the same bytes through a vertex shader SSBO.
        int stages = VK_PIPELINE_STAGE_VERTEX_INPUT_BIT, reads = VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT;
        if (wireDescriptor != 0) {
            stages |= VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;
            reads |= VK_ACCESS_SHADER_READ_BIT;
        }
        updateBarrier(cmd, meshData, start, bytes, VK_PIPELINE_STAGE_TRANSFER_BIT | stages, VK_ACCESS_TRANSFER_WRITE_BIT | reads,
              VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        updateFloats(cmd, meshData, start, vertices, 0, vertices.length);
        updateBarrier(cmd, meshData, start, bytes, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT, stages, reads);
    }

    /** Order writes after initial uploads, culling and any direct draws of the unculled source stream. */
    public void beginUpdates(VkCommandBuffer cmd) {
        if (count == 0) { return; }
        reserveUpdates(Math.max(layout.runs - layout.source, layout.commands - layout.spheres));
        updateBarrier(cmd, arena, layout.source, layout.commands - layout.source,
              VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_VERTEX_INPUT_BIT,
              VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT,
              VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
    }

    // Alternative meshes follow the writable jobs and reuse their records.
    private int runLimit(int draw) {
        return firstInstances[draw + 1 == writableRuns ? count : draw + 1];
    }

    private long sourceOffset(int first) {
        return layout.source + (long) first * InstancePass.INSTANCE_FLOATS * Float.BYTES;
    }

    /**
     * Replace disjoint source instances without changing any run counts. All alternative meshes sharing
     * those records see the new placement. Record between beginUpdates and endUpdates, before culling.
     */
    public void updateInstances(VkCommandBuffer cmd, int firstInstance, float[] records) {
        if (records.length % InstancePass.INSTANCE_FLOATS != 0) {
            throw new IllegalArgumentException("Expected complete instances");
        }
        updateInstances(cmd, firstInstance, records, 0, records.length / InstancePass.INSTANCE_FLOATS);
    }

    /** Copy a window of complete instances from a reusable CPU run. Both offsets are in instances. */
    public void updateInstances(VkCommandBuffer cmd, int firstInstance, float[] records, int firstRecord, int instances) {
        Objects.checkFromIndexSize(firstRecord, instances, records.length / InstancePass.INSTANCE_FLOATS);
        Objects.checkFromIndexSize(firstInstance, instances, firstInstances[count]);
        updateFloats(cmd, arena, sourceOffset(firstInstance), records,
              firstRecord * InstancePass.INSTANCE_FLOATS, instances * InstancePass.INSTANCE_FLOATS);
    }

    /**
     * Update one disjoint draw once per pass. Offset and the new total count are in instances.
     * Unwritten instances retain their previous values. A growing run must include its entire new tail.
     */
    public void patchRun(VkCommandBuffer cmd, int draw, int offset, int instances, float[] records, int floats) {
        Objects.checkIndex(draw, writableRuns);
        int first = firstInstances[draw];
        int limit = runLimit(draw);
        Objects.checkFromIndexSize(first, instances, limit);
        Objects.checkFromIndexSize(0, floats, records.length);
        Objects.checkFromIndexSize(offset, floats / InstancePass.INSTANCE_FLOATS, instances);
        if (floats % InstancePass.INSTANCE_FLOATS != 0) {
            throw new IllegalArgumentException("Incomplete instance update for draw " + draw);
        }
        updateFloats(cmd, arena, sourceOffset(first + offset), records, 0, floats);
        // The fixed source, destination and mask remain intact, including when clearing a run.
        long countOffset = layout.runs + ((long) draw * InstancePass.JOB_WORDS + 2) * Integer.BYTES;
        vkCmdUpdateBuffer(cmd, arena.handle(), countOffset, scratch.clear().putInt(instances).flip());
    }

    /** Replace a disjoint range of culling spheres or level masks between beginUpdates and endUpdates. */
    public void updateBounds(VkCommandBuffer cmd, int firstVector, float[] values) {
        if (values.length == 0 || values.length % 4 != 0) {
            throw new IllegalArgumentException("Expected complete culling vectors");
        }
        Objects.checkFromIndexSize(firstVector, values.length / 4, boundVectors);
        updateFloats(cmd, arena, layout.spheres + (long) firstVector * 4 * Float.BYTES, values, 0, values.length);
    }

    private void updateFloats(VkCommandBuffer cmd, VulkanBuffer buffer, long start, float[] values,
          int source, int floats) {
        for (int at = 0; at < floats; ) {
            int n = Math.min(floats - at, updates.capacity());
            updates.clear().put(values, source + at, n).flip();
            vkCmdUpdateBuffer(cmd, buffer.handle(), start + (long) at * Float.BYTES, updates);
            at += n;
        }
    }

    /** Publish the input stream to the next cull and to draws using the source instance directly. */
    public void endUpdates(VkCommandBuffer cmd) {
        if (count == 0) { return; }
        updateBarrier(cmd, arena, layout.source, layout.commands - layout.source,
              VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
              VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_VERTEX_INPUT_BIT,
              VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT);
    }

    static void updateBarrier(VkCommandBuffer cmd, VulkanBuffer buffer, int offset, int bytes, int from, int sourceAccess,
          int to, int destinationAccess) {
        try (var stack = MemoryStack.stackPush()) {
            var barrier = VkBufferMemoryBarrier.calloc(1, stack).sType$Default()
                  .srcAccessMask(sourceAccess).dstAccessMask(destinationAccess)
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .buffer(buffer.handle()).offset(offset).size(bytes);
            vkCmdPipelineBarrier(cmd, from, to, 0, null, barrier, null);
        }
    }

    /** Record all independent culls, then one VulkanInstancePass.beforeDraw outside the render pass. */
    public void cull(VkCommandBuffer cmd, float[] planes, float radius) {
        cull(cmd, planes, radius, 0, 0, 0);
    }

    /** Cull only the first draws. Command counts are written relative to the start of the bound stream. */
    public void cullPrefix(VkCommandBuffer cmd, float[] planes, float radius, int draws, int currentMask) {
        Objects.checkFromIndexSize(0, draws, count);
        cull(cmd, descriptor, planes, radius, 0, draws, currentMask, 0, 0, -1, null);
    }

    /** Use a zero previous mask when settled. During a dissolve, began uses the same clock as the mesh pass. */
    public void cull(VkCommandBuffer cmd, float[] planes, float radius, int currentMask, int previousMask, float began) {
        cull(cmd, planes, radius, currentMask, previousMask, began, null);
    }

    /** Supply the wind parameters for visible instances with a sway tag. Null keeps the rest pose. */
    public void cull(VkCommandBuffer cmd, float[] planes, float radius, int currentMask, int previousMask, float began,
          float[] wind) {
        cull(cmd, descriptor, planes, radius, 0, count, currentMask, previousMask, began, -1, wind);
    }

    /** Compact one interval in place. Camera and light lists can coexist without a second arena. */
    public void cullRange(VkCommandBuffer cmd, float[] planes, int first, int draws, int currentMask,
          int previousMask, float began, float[] wind) {
        Objects.checkFromIndexSize(first, draws, count);
        cull(cmd, descriptor, planes, 0, first, draws, currentMask, previousMask, began, -1, wind);
    }

    public void cullWireframe(VkCommandBuffer cmd, float[] planes, int mask) {
        if (wire != null && wire.draws() == 0) { return; }
        if (wireDescriptor == 0) { throw new IllegalStateException("No wireframe stream"); }
        cull(cmd, wireDescriptor, planes, 0, 0, wire.draws(), mask, 0, 0, -1, null);
    }

    /** Select levels independently within a draw using the table uploaded by updateBounds. */
    public void cullGroups(VkCommandBuffer cmd, float[] planes, int firstLevel, boolean wireframe) {
        cullGroups(cmd, planes, firstLevel, wireframe, null);
    }

    public void cullGroups(VkCommandBuffer cmd, float[] planes, int firstLevel, boolean wireframe, float[] wind) {
        cullGroups(cmd, planes, firstLevel, wireframe, wind, count);
    }

    /** Grouped camera runs end before any independently culled light ranges. */
    public void cullGroups(VkCommandBuffer cmd, float[] planes, int firstLevel, boolean wireframe, float[] wind,
          int draws) {
        Objects.checkFromIndexSize(0, draws, count);
        Objects.checkIndex(firstLevel, boundVectors);
        if (wireframe && wireDescriptor == 0) { throw new IllegalStateException("No wireframe stream"); }
        cull(cmd, wireframe ? wireDescriptor : descriptor, planes, 0, 0,
              wireframe ? wire.draws() : draws, -1, 0, 0, firstLevel, wind);
    }

    private void cull(VkCommandBuffer cmd, long set, float[] planes, float radius, int first, int draws,
          int current, int previous, float began, int levelBase, float[] wind) {
        int prefix = Math.clamp(singles - first, 0, draws);
        visibility.cull(cmd, set, planes, radius, first, draws, current, previous, began, levelBase, wind, first, prefix);
    }

    /** Each page reads the existing vertex data with the original index stream as a uint attribute. */
    public int wireframe(VkCommandBuffer cmd, VulkanMeshPass mesh, int width, int height, float[] camera,
          int first, int end) {
        if (!mesh.wireframe() || wire == null) { throw new IllegalArgumentException("Expected wireframe pass"); }
        Objects.checkFromToIndex(first, end, wire.draws());
        int calls = 0;
        for (int i = 0; i < pages.length; i++) {
            int start = Math.max(first, wire.first(i));
            int stop = Math.min(end, wire.end(i));
            if (start >= stop) { continue; }
            mesh.bind(cmd, width, height, camera, pages[i]);
            calls += mesh.draw(cmd, arena.handle(), meshData.handle(), layout.indices, layout.visible, layout.edges, start, stop, offsets);
        }
        return calls;
    }

    /** Bind this batch once for a series of overlay draws. Finish with {@link VulkanTarget#end}. */
    public void beginOverlay(VkCommandBuffer cmd, VulkanTarget target, VulkanMeshPass mesh) {
        mesh.beginOverlay(cmd, target, meshData.handle(), layout.indices);
    }

    /** Draw a retained range of the bound overlay batch with its own push constants. */
    public void drawOverlay(VkCommandBuffer cmd, VulkanMeshPass mesh, int first, int length, int baseVertex,
          float[] parameters) {
        Objects.checkFromIndexSize(first, length, indexCount);
        Objects.checkIndex(baseVertex, vertexCount);
        mesh.drawOverlay(cmd, first, length, baseVertex, parameters);
    }

    /**
     * Draw an indexed range once with its source instance, independent of the last cull.
     * Bind the indexed mesh pipeline first. Uploads, endUpdates and updateVertices publish to vertex input.
     */
    public void drawSource(VkCommandBuffer cmd, int firstIndex, int indexCount, int firstInstance, int baseVertex) {
        Objects.checkFromIndexSize(firstIndex, indexCount, this.indexCount);
        Objects.checkIndex(firstInstance, firstInstances[count]);
        Objects.checkIndex(baseVertex, vertexCount);
        if (indexCount == 0) { return; }
        long source = sourceOffset(firstInstance);
        long buffer = meshData.handle();
        try (var stack = MemoryStack.stackPush()) {
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(buffer, arena.handle()), stack.longs(0, source));
            vkCmdBindIndexBuffer(cmd, buffer, layout.indices, VK_INDEX_TYPE_UINT32);
            vkCmdDrawIndexed(cmd, indexCount, 1, firstIndex, baseVertex, 0);
        }
    }

    public int draw(VkCommandBuffer cmd, VulkanMeshPass mesh) {
        return draw(cmd, mesh, 0, count);
    }

    /** Replay contiguous spans of an indirect range, sharing the existing visibility and instance records. */
    public int drawSelected(VkCommandBuffer cmd, VulkanMeshPass mesh, int first, int length, BitSet selected, boolean include) {
        int end = first + length, calls = 0;
        while (first < end) {
            int start = include ? selected.nextSetBit(first) : selected.nextClearBit(first);
            if (start < 0 || start >= end) { break; }
            int stop = include ? selected.nextClearBit(start) : selected.nextSetBit(start);
            first = stop < 0 ? end : Math.min(stop, end);
            calls += draw(cmd, mesh, start, first - start);
        }
        return calls;
    }

    public int draw(VkCommandBuffer cmd, VulkanMeshPass mesh, int first, int length) {
        if (mesh.wireframe()) { throw new IllegalArgumentException("Expected indexed pass"); }
        Objects.checkFromIndexSize(first, length, count);
        if (length == 0) { return 0; }
        return mesh.draw(cmd, arena.handle(), meshData.handle(), layout.indices, layout.visible, layout.commands, first,
              first + length, offsets);
    }

    @Override
    public void close() {
        if (pages != null) {
            for (int i = 0; i < pages.length; i++) {
                if (pages[i] != 0) { visibility.release(pages[i]); }
                pages[i] = 0;
            }
        }
        if (wireDescriptor != 0) {
            visibility.release(wireDescriptor);
            wireDescriptor = 0;
        }
        if (descriptor != 0) {
            visibility.release(descriptor);
            descriptor = 0;
        }
        if (scratch != null) {
            MemoryUtil.memFree(scratch);
            scratch = null;
            updates = null;
        }
        if (retained != null && meshData != null) { retained.release(); }
        if (arena != null) { arena.close(); }
    }
}
