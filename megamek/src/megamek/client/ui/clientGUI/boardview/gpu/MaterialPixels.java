/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/** Eight-bit samples in file row order. Material maps keep their original channels until the packer combines them. */
record MaterialPixels(int width, int height, int channels, byte[] bytes) {
    MaterialPixels(int width, int height, byte[] rgba) { this(width, height, 4, rgba); }

    static MaterialPixels read(File file, int channels) {
        if (!file.isFile()) { throw new IllegalArgumentException("Missing required board material map: " + file); }
        try {
            byte[] encoded = Files.readAllBytes(file.toPath());
            GpuTextureCompression.used(file, encoded);
            return decode(encoded, channels);
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot read texture " + file, failure);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Cannot decode texture " + file, failure);
        }
    }

    /** Request zero channels for a data map or four for an RGBA texture. Never pin a heap array across decoding. */
    static MaterialPixels decode(byte[] encoded, int channels) {
        var input = MemoryUtil.memAlloc(encoded.length);
        try (var stack = MemoryStack.stackPush()) {
            var width = stack.mallocInt(1);
            var height = stack.mallocInt(1);
            var source = stack.mallocInt(1);
            var decoded = STBImage.stbi_load_from_memory(input.put(encoded).flip(), width, height, source, channels);
            if (decoded == null) {
                throw new IllegalArgumentException("Invalid texture: " + STBImage.stbi_failure_reason());
            }
            try {
                byte[] bytes = new byte[decoded.remaining()];
                decoded.get(0, bytes);
                return new MaterialPixels(width.get(0), height.get(0), channels == 0 ? source.get(0) : channels, bytes);
            } finally { STBImage.stbi_image_free(decoded); }
        } finally { MemoryUtil.memFree(input); }
    }

    int value(int pixel, int channel) {
        int at = pixel * channels;
        if (channel == GodotMaterial.ALPHA) {
            return channels == 1 || channels == 3 ? 255 : bytes[at + channels - 1] & 255;
        }
        // A one-channel file holds luminance. Two channels hold luminance and alpha.
        if (channels <= 2) { return bytes[at] & 255; }
        if (channel == GodotMaterial.GRAYSCALE) {
            return Math.round(((bytes[at] & 255) + (bytes[at + 1] & 255) + (bytes[at + 2] & 255)) / 3f);
        }
        return bytes[at + channel] & 255;
    }
}
