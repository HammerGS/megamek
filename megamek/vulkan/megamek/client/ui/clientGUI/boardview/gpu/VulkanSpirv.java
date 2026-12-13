/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;


import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Read the board shaders baked for this build. No working-directory lookup or runtime compiler. */
final class VulkanSpirv {
    private VulkanSpirv() { }

    static ByteBuffer shader(String name) throws IOException {
        String path = "spv/" + name + ".spv";
        try (var source = VulkanSpirv.class.getResourceAsStream(path)) {
            if (source == null) { throw new IOException("Missing Vulkan shader " + path); }
            byte[] bytes = source.readAllBytes();
            var code = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder()).put(bytes).flip();
            if (bytes.length < 5 * Integer.BYTES || bytes.length % Integer.BYTES != 0 || code.getInt(0) != 0x07230203) {
                throw new IOException("Invalid SPIR-V header in " + path);
            }
            return code;
        }
    }
}
