/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.nio.ByteBuffer;

import org.megamek.render.vulkan.VulkanDevice;

/** The board-specific shaders are baked into the application package. */
final class VulkanSpirv {
    private VulkanSpirv() { }

    static ByteBuffer shader(String name) throws IOException {
        return VulkanDevice.readShader(VulkanSpirv.class, name);
    }
}
