/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.system.MemoryUtil.memAlloc;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.vulkan.VK11.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32C;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Pointer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;

/**
 * One optional driver cache per device. Share the handle across pipeline creation calls. Save only after
 * the builders have stopped, outside the render loop. Close before destroying the device.
 */
public final class VulkanPipelineCache implements AutoCloseable {
    private final VkDevice device;
    private final CacheFile file;
    private final boolean loaded;
    private long handle;

    public VulkanPipelineCache(VulkanDevice gpu, Path directory) {
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            var props = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(gpu.physical(), props);
            file = new CacheFile(directory, props.vendorID(), props.deviceID(), props.driverVersion(),
                  Pointer.POINTER_SIZE, props.pipelineCacheUUID());
        }
        int size = file.size();
        if (size != 0) {
            var bytes = memAlloc(size);
            try {
                if (file.read(bytes)) { handle = create(bytes); }
            } finally {
                memFree(bytes);
            }
        }
        loaded = handle != 0;
        if (!loaded) { handle = create(null); }
    }

    private long create(ByteBuffer initial) {
        try (var stack = MemoryStack.stackPush()) {
            var info = VkPipelineCacheCreateInfo.calloc(stack).sType$Default().pInitialData(initial);
            var result = stack.mallocLong(1);
            return vkCreatePipelineCache(device, info, null, result) == VK_SUCCESS ? result.get(0) : 0;
        }
    }

    /** Zero is a legal pipeline creation argument when the driver cannot allocate a cache. */
    public long handle() { return handle; }

    /** A validated blob was supplied to a successful create call. The driver may still compile individual pipelines. */
    public boolean loaded() { return loaded; }

    /** Keep the previous disk entry if the driver returns partial data or an atomic write is unavailable. */
    public boolean save() {
        if (handle == 0) { return false; }
        try (var stack = MemoryStack.stackPush()) {
            var size = stack.mallocPointer(1);
            if (vkGetPipelineCacheData(device, handle, size, null) != VK_SUCCESS
                  || !CacheFile.allowed(size.get(0))) { return false; }
            var bytes = memAlloc((int) size.get(0));
            try {
                if (vkGetPipelineCacheData(device, handle, size, bytes) != VK_SUCCESS) { return false; }
                return file.write(bytes.limit((int) size.get(0)));
            } finally {
                memFree(bytes);
            }
        }
    }

    @Override
    public void close() {
        if (handle != 0) {
            vkDestroyPipelineCache(device, handle, null);
            handle = 0;
        }
    }

    /** The file prefix precedes the untouched Vulkan blob. Never hand the prefix to the driver. */
    static final class CacheFile {
        private static final int MAGIC = 0x434B564D; // MVKC
        private static final int VERSION = 1;
        private static final int PREFIX = 5 * Integer.BYTES;
        private static final int HEADER = 4 * Integer.BYTES + VK_UUID_SIZE;
        private static final int MAX_BYTES = 64 << 20;

        private final Path path;
        private final int driver;
        private final ByteBuffer header;

        CacheFile(Path directory, int vendor, int device, int driver, int pointerBytes, ByteBuffer uuid) {
            path = directory.toAbsolutePath().resolve("pipeline-%08x-%08x-%d.bin".formatted(vendor, device, pointerBytes));
            this.driver = driver;
            // VkPipelineCacheHeaderVersionOne is little-endian, including on big-endian hosts.
            header = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
                  .putInt(HEADER).putInt(VK_PIPELINE_CACHE_HEADER_VERSION_ONE)
                  .putInt(vendor).putInt(device).put(uuid.duplicate()).flip();
        }

        static boolean allowed(long bytes) { return bytes >= HEADER && bytes <= MAX_BYTES; }

        int size() {
            try {
                long bytes = Files.size(path) - PREFIX;
                return allowed(bytes) ? (int) bytes : 0;
            } catch (IOException | SecurityException ignored) {
                return 0;
            }
        }

        private ByteBuffer prefix(ByteBuffer blob) {
            var crc = new CRC32C();
            crc.update(blob.duplicate());
            return ByteBuffer.allocate(PREFIX).order(ByteOrder.LITTLE_ENDIAN)
                  .putInt(MAGIC).putInt(VERSION).putInt(driver).putInt(blob.remaining()).putInt((int) crc.getValue()).flip();
        }

        private boolean compatible(ByteBuffer blob) {
            return allowed(blob.remaining()) && header.equals(blob.slice(blob.position(), HEADER));
        }

        boolean read(ByteBuffer blob) {
            try (var input = FileChannel.open(path, StandardOpenOption.READ)) {
                // Another process may have replaced the file since the size query.
                if (!allowed(blob.remaining()) || input.size() != (long) PREFIX + blob.remaining()) { return false; }
                var stored = ByteBuffer.allocate(PREFIX);
                var buffers = new ByteBuffer[] { stored, blob };
                while (blob.hasRemaining()) {
                    if (input.read(buffers) <= 0) { return false; }
                }
                return compatible(blob.flip()) && stored.flip().equals(prefix(blob));
            } catch (IOException | SecurityException ignored) {
                return false;
            }
        }

        boolean write(ByteBuffer blob) {
            if (!compatible(blob)) { return false; }
            try {
                var directory = Files.createDirectories(path.getParent());
                var temp = Files.createTempFile(directory, "pipeline-", ".tmp");
                try {
                    try (var out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                        var buffers = new ByteBuffer[] { prefix(blob), blob };
                        while (blob.hasRemaining()) {
                            if (out.write(buffers) <= 0) { return false; }
                        }
                        out.force(true);
                    }
                    Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    return true;
                } finally {
                    Files.deleteIfExists(temp);
                }
            } catch (IOException | SecurityException ignored) {
                return false;
            }
        }
    }
}
