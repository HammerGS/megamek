/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.lwjgl.vulkan.AMDDeviceCoherentMemory.VK_MEMORY_PROPERTY_DEVICE_COHERENT_BIT_AMD;
import static org.lwjgl.vulkan.VK11.*;

import org.junit.jupiter.api.Test;

class VulkanMemoryTypeTest {
    @Test
    void cachedReadbackMustStillBeCoherentAndAllowedForThisBuffer() {
        int host = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        int cached = VK_MEMORY_PROPERTY_HOST_CACHED_BIT;
        int[] types = { host, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | cached,
              host | cached | VK_MEMORY_PROPERTY_DEVICE_COHERENT_BIT_AMD, host | cached };
        assertEquals(3, VulkanDevice.chooseMemoryType(types, 0b1111, host, cached));
        assertEquals(0, VulkanDevice.chooseMemoryType(types, 0b0111, host, cached));
        assertEquals(0, VulkanDevice.chooseMemoryType(types, 0b1111, host, 0));
        assertThrows(IllegalStateException.class, () -> VulkanDevice.chooseMemoryType(types, 0b0110, host, cached));
    }
}
