/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.FloatBuffer;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

class VulkanSpriteChangesTest {
    @Test
    void distantEditsSkipUnchangedBlocksAndAccumulateForEachCommandSlot() {
        var pending = new VulkanSprites.VertexChanges();
        var first = new VulkanSprites.VertexChanges();
        var second = new VulkanSprites.VertexChanges();
        var source = new float[4096];
        Arrays.fill(source, 1);
        var a = FloatBuffer.allocate(source.length);
        var b = FloatBuffer.allocate(source.length);
        first.upload(a, source, 0, source.length);
        second.upload(b, source, 0, source.length);

        source[20] = 2;
        source[4000] = 3;
        source[1500] = 9; // Unpublished change in the gap must not reach either buffer.
        pending.mark(20, 40);
        pending.mark(4000, 4020);
        first.include(pending);
        second.include(pending);
        first.upload(a, source, source.length, source.length);
        assertEquals(2, a.get(20));
        assertEquals(1, a.get(1500));
        assertEquals(3, a.get(4000));

        source[2000] = 4;
        second.mark(2000, 2020);
        second.upload(b, source, source.length, source.length);
        assertEquals(2, b.get(20));
        assertEquals(1, b.get(1500));
        assertEquals(4, b.get(2000));
        assertEquals(3, b.get(4000));
    }

    @Test
    void shrinkingClipsPendingWritesAndGrowingPublishesTheNewTail() {
        var pending = new VulkanSprites.VertexChanges();
        var source = new float[2048];
        var buffer = FloatBuffer.allocate(source.length);
        Arrays.fill(source, 1);
        pending.upload(buffer, source, 0, 2020);
        pending.mark(240, 280);
        pending.mark(2000, 2020);
        Arrays.fill(source, 2);
        pending.upload(buffer, source, 2020, 260);
        assertEquals(1, buffer.get(239));
        assertEquals(2, buffer.get(259));
        assertEquals(1, buffer.get(260));
        assertEquals(1, buffer.get(2000));
        pending.upload(buffer, source, 260, 2020);
        assertEquals(2, buffer.get(2000));
        assertEquals(0, buffer.get(2020));
        Arrays.fill(source, 3);
        pending.upload(buffer, source, 2020, 2020);
        assertEquals(2, buffer.get(2000));
    }
}
