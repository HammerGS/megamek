/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import org.megamek.render.vulkan.VulkanDevice;

/** The board-specific shaders are baked into the application package. */
final class VulkanSpirv {
    // Keep only stages used by this client. An authoring reload can replace the baked resources.
    private static final Map<String, ByteBuffer> STAGES = new HashMap<>();

    private VulkanSpirv() { }

    static synchronized void reload() { STAGES.clear(); }

    static synchronized ByteBuffer shader(String name) throws IOException {
        var bytes = STAGES.get(name);
        if (bytes == null) {
            bytes = VulkanDevice.readShader(VulkanSpirv.class, name);
            STAGES.put(name, bytes);
        }
        // Each caller can advance its own position. Native shader modules still die with pipeline creation.
        return bytes.asReadOnlyBuffer().order(bytes.order());
    }
}
