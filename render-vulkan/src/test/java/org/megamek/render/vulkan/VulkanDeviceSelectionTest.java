/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
import static org.lwjgl.vulkan.VK11.*;

import java.util.function.IntPredicate;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;

class VulkanDeviceSelectionTest {
    @Test
    void missingDriverReportsTheProblemAndKeepsTheNativeDiagnostic() {
        var error = assertThrows(IllegalStateException.class,
              () -> VulkanDevice.check(VK_ERROR_INCOMPATIBLE_DRIVER, "vkCreateInstance"));
        assertTrue(error.getMessage().contains("Vulkan driver"));
        assertTrue(error.getMessage().contains("vkCreateInstance"));
        assertTrue(error.getMessage().contains("VkResult " + VK_ERROR_INCOMPATIBLE_DRIVER));
    }

    @Test
    void softwareNeverDisplacesHardwareOnHybridSystems() {
        int intel = 0x8086, nvidia = 0x10DE;
        int integrated = VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, discrete = VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
        assertTrue(VulkanDevice.rank(discrete, nvidia, null) > VulkanDevice.rank(integrated, intel, null));
        IntPredicate powerSaving = vendor -> vendor != nvidia;
        assertTrue(VulkanDevice.rank(integrated, intel, powerSaving) > VulkanDevice.rank(discrete, nvidia, powerSaving));
        for (int type : new int[] { VK_PHYSICAL_DEVICE_TYPE_CPU, VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU,
              VK_PHYSICAL_DEVICE_TYPE_OTHER }) {
            assertTrue(VulkanDevice.rank(integrated, intel, null) > VulkanDevice.rank(type, 0, null));
            assertTrue(VulkanDevice.rank(discrete, nvidia, powerSaving) > VulkanDevice.rank(type, 0, powerSaving));
        }
    }

    @Test
    void storageBufferLimitsAreComparedAsUnsignedVulkanValues() {
        assertFalse(VulkanDevice.supportsStorageBuffers(0));
        assertFalse(VulkanDevice.supportsStorageBuffers(VulkanInstancePass.STORAGE_COUNT - 1));
        assertTrue(VulkanDevice.supportsStorageBuffers(VulkanInstancePass.STORAGE_COUNT));
        assertTrue(VulkanDevice.supportsStorageBuffers(-1));
    }

    @Test
    void packedSdrCanReplaceAnUnavailableEightBitBlitWithoutAnotherDisplayTransform() {
        int rgb = VK_FORMAT_A2R10G10B10_UNORM_PACK32, bgr = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
        try (var stack = MemoryStack.stackPush()) {
            var data = stack.calloc(4 * VkSurfaceFormatKHR.SIZEOF);
            for (int format : new int[] { VK_FORMAT_B8G8R8A8_SRGB, rgb, bgr, VK_FORMAT_B8G8R8A8_UNORM }) {
                data.putInt(format).putInt(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR);
            }
            var formats = new VkSurfaceFormatKHR.Buffer(data.flip());
            assertEquals(VK_FORMAT_B8G8R8A8_UNORM, VulkanSwapchain.chooseFormat(formats, f -> true));
            formats.limit(3);
            assertEquals(rgb, VulkanSwapchain.chooseFormat(formats, f -> true));
            assertEquals(bgr, VulkanSwapchain.chooseFormat(formats, f -> f != rgb));
            assertEquals(VK_FORMAT_UNDEFINED, VulkanSwapchain.chooseFormat(formats, f -> false));
            formats.limit(1);
            assertEquals(VK_FORMAT_UNDEFINED, VulkanSwapchain.chooseFormat(formats, f -> true));
        }
    }
}
