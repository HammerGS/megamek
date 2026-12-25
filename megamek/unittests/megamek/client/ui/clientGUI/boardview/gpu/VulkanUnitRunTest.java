/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.megamek.render.InstancePass.INSTANCE_FLOATS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import org.junit.jupiter.api.Test;
import org.megamek.render.vulkan.VulkanIndexedBatch;

class VulkanUnitRunTest {
    @Test
    void anAnimatedRunKeepsItsCountAndUploadsOnlyTheChangedSpan() {
        var page = new VulkanUnitPage(null);
        page.batch = mock(VulkanIndexedBatch.class);
        new VulkanUnitRun(page, 7, 0, 0, 3, 1);
        var run = new VulkanUnitRun(page, 10, 0, 0, 3, 1);
        assertEquals(-1, run.firstChange());
        run.used = 8;
        run.write(null, run.firstChange());
        verify(page.batch).patchRun(null, 1, 0, 8, run.records, 8 * INSTANCE_FLOATS);

        run.records[2 * INSTANCE_FLOATS + 11] = .5f;
        run.records[5 * INSTANCE_FLOATS + 2] = 42;
        int change = run.firstChange();
        assertEquals(2, change);
        assertTrue(run.shadowChanged(change));
        run.write(null, change);
        verify(page.batch).updateInstances(null, 9, run.records, 2, 4);
        assertEquals(-1, run.firstChange());

        run.records[3 * INSTANCE_FLOATS + 15] = 22;
        change = run.firstChange();
        assertEquals(3, change);
        assertFalse(run.shadowChanged(change), "An owner change alone leaves the caster intact");
        assertTrue(run.sliceChanged(new int[] { 22 }, 1));
        run.write(null, change);
        verify(page.batch).updateInstances(null, 10, run.records, 3, 1);
        assertEquals(-1, run.firstChange());
        verifyNoMoreInteractions(page.batch);
    }

    @Test
    void invisibleRecordsStayDormantUntilTheirRunGrows() {
        var page = new VulkanUnitPage(null);
        page.batch = mock(VulkanIndexedBatch.class);
        var run = new VulkanUnitRun(page, 8, 0, 0, 3, 1);
        run.used = 2;
        run.write(null, run.firstChange());
        verify(page.batch).patchRun(null, 0, 0, 2, run.records, 2 * INSTANCE_FLOATS);

        run.records[6 * INSTANCE_FLOATS + 2] = 18;
        assertEquals(-1, run.firstChange());
        run.used = 7;
        assertTrue(run.shadowChanged(run.firstChange()));
        run.write(null, run.firstChange());
        verify(page.batch).patchRun(null, 0, 0, 7, run.records, 7 * INSTANCE_FLOATS);
        assertEquals(-1, run.firstChange());

        run.used = 0;
        run.write(null, run.firstChange());
        verify(page.batch).patchRun(null, 0, 0, 0, run.records, 0);
        assertEquals(-1, run.firstChange());
        verifyNoMoreInteractions(page.batch);
    }
}
