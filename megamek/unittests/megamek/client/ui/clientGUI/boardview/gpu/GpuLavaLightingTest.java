/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

/** The Vulkan effect mask must cover the entire reach of each point and beam. */
class GpuLavaLightingTest {
    private static final int SAMPLES = 17;

    @Test
    void distantSourcesEnlargeCellsWithoutClippingTheBeamOrItsEndpoints() {
        float width = BoardGeometry.width();
        var start = new Vector3(-900 * width, 500 * width, 0);
        var end = new Vector3(450 * width, -700 * width, 0);
        var beam = new GpuLavaLighting.Source(-1, start, 1, new Vector3(1, 1, 1), width, end, 1);
        var grid = GpuLavaLighting.Grid.covering(List.of(beam), 127);
        assertTrue(grid.columns() <= 128 && grid.rows() <= 128);
        var seen = new boolean[grid.columns() * grid.rows()];
        grid.overlapped(beam, cell -> seen[cell] = true);
        for (int i = 0; i <= 512; i++) {
            var p = start.cpy().lerp(end, i / 512f);
            int col = (int) ((p.x - grid.originX()) / grid.cell());
            int row = (int) ((p.y - grid.originY()) / grid.cell());
            assertTrue(seen[row * grid.columns() + col]);
        }
    }

    @Test
    void cellsListEveryEmitterTheirSquareReachesAndSegmentsAllAlongTheirLength() {
        float hex = BoardGeometry.width(), size = hex * .35f;
        var start = new Vector3(0, 0, 10);
        var end = new Vector3(9.4f * hex, 3.3f * hex, 14);
        var beam = new GpuLavaLighting.Source(-1, start, .45f, new Vector3(2, .1f, .05f), size, end, .65f);
        var point = new GpuLavaLighting.Source(-1, new Vector3(4 * hex, -2 * hex, 5), .8f, new Vector3(1, 1, 1), size);
        var grid = GpuLavaLighting.Grid.covering(List.of(beam, point), 127);
        var beams = new boolean[grid.columns() * grid.rows()];
        var points = new boolean[beams.length];
        grid.overlapped(beam, cell -> beams[cell] = true);
        grid.overlapped(point, cell -> points[cell] = true);
        int columns = grid.columns(), rows = grid.rows();
        float originX = grid.originX(), originY = grid.originY(), cell = grid.cell();
        float reach = 2 * size, spacing = cell / (SAMPLES - 1);
        int beamCells = 0;
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                int index = row * columns + column;
                boolean listsBeam = beams[index], listsPoint = points[index];
                float left = originX + column * cell, bottom = originY + row * cell;
                float toBeam = sampled(left, bottom, cell, start.x, start.y, end.x, end.y);
                float toPoint = sampled(left, bottom, cell, point.position().x, point.position().y,
                      point.position().x, point.position().y);
                assertTrue(listsBeam || toBeam > reach, "A cell the beam reaches lists it");
                assertTrue(listsPoint || toPoint > reach, "A cell the point reaches lists it");
                // Sampling overestimates the distance to the square by at most half a sample diagonal.
                assertTrue(!listsBeam || toBeam <= reach * 1.001f + spacing, "Only cells the beam reaches list it");
                assertTrue(!listsPoint || toPoint <= reach * 1.001f + spacing, "Only cells the point reaches list it");
                if (listsBeam) { beamCells++; }
            }
        }
        // The beam crosses ten hexes: its capsule covers far more cells than the two at its ends.
        assertTrue(beamCells >= 20, "The beam is listed all along its length: " + beamCells + " cells");
    }

    /** The least distance on the board plane from a sampled cell square to a segment. */
    private static float sampled(float left, float bottom, float cell, float x, float y, float endX, float endY) {
        float nearest = Float.MAX_VALUE;
        for (int i = 0; i < SAMPLES; i++) {
            for (int j = 0; j < SAMPLES; j++) {
                float px = left + cell * i / (SAMPLES - 1), py = bottom + cell * j / (SAMPLES - 1);
                float alongX = endX - x, alongY = endY - y, length2 = alongX * alongX + alongY * alongY;
                float t = length2 == 0 ? 0
                      : Math.max(0, Math.min(1, ((px - x) * alongX + (py - y) * alongY) / length2));
                float dx = px - x - t * alongX, dy = py - y - t * alongY;
                nearest = Math.min(nearest, (float) Math.sqrt(dx * dx + dy * dy));
            }
        }
        return nearest;
    }
}
