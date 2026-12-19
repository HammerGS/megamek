/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class VulkanBufferTest {
    @Test
    void onlyTheDirectoryAndFrameTailGrow() {
        int surface = 32 * 1024 * 1024;
        assertEquals(surface + 32, VulkanBuffer.capacity(surface + 20, surface));
        assertEquals(surface + 64, VulkanBuffer.capacity(surface + 64, surface));
        assertEquals(surface + 128, VulkanBuffer.capacity(surface + 80, surface));
    }

    @Test
    void ordinaryBuffersStillRoundToPowersOfTwo() {
        assertEquals(4, VulkanBuffer.capacity(0, 0));
        assertEquals(4, VulkanBuffer.capacity(1, 0));
        assertEquals(1024, VulkanBuffer.capacity(1024, 0));
        assertEquals(2048, VulkanBuffer.capacity(1025, 0));
    }

    @Test
    void returnExactSizeWhenRoundingWouldOverflow() {
        assertEquals(Integer.MAX_VALUE, VulkanBuffer.capacity(Integer.MAX_VALUE, 0));
        int prefix = Integer.MAX_VALUE - 200;
        assertEquals(prefix + 160, VulkanBuffer.capacity(prefix + 160, prefix));
    }
}
