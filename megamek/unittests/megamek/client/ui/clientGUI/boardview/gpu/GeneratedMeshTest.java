/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.megamek.render.FloatArray;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

class GeneratedMeshTest {
    @Test
    void sharedPartIdsKeepSourceOrderForClearanceAndNodeOrderForPlacement() {
        var mesh = new GeneratedMesh();
        for (int i = 1; i <= 3; i++) {
            mesh.triangle("wall" + i, point(i, 0), point(i, 1), point(i, 2));
        }
        var source = mesh.data("kit", new RigidGlb.Data());
        var node = source.nodes.getFirst();
        node.translation = new Vector3();
        node.rotation = new Quaternion();
        node.scale = new Vector3(1, 1, 1);
        var first = node.parts[0];
        var second = source.nodes.get(1).parts[0];
        var third = source.meshes.get(2).parts;
        third[0] = new ModelMeshPart(first.meshPartId, third[0].indices);
        node.parts = new ModelNodePart[] { new ModelNodePart(second.meshPartId, first.materialId), first, first };

        var frame = new Matrix4().translate(10, 0, 0);
        var clearance = ConnectedKit.triangles(source, node, frame);
        assertEquals(List.of(11f, 11f, 11f, 12f, 12f, 12f, 13f, 13f, 13f),
              clearance.stream().map(point -> point.x).toList());

        var view = new RigidGlb.Data();
        view.borrowMeshes(source);
        var placed = new GeneratedMesh();
        placed.placed(view, node, frame);
        var vertices = placed.parts.get(first.materialId);
        assertEquals(15 * RigidGlb.STRIDE, vertices.size);
        int offset = 0;
        for (float x : new float[] { 12, 11, 13, 11, 13 }) {
            assertEquals(x, vertices.get(offset));
            offset += 3 * RigidGlb.STRIDE;
        }
    }

    @Test
    void movingClippedWallsPreservesMaterialOrderAndDistinctCuts() {
        var wall = new GeneratedMesh();
        wall.triangle("brick", point(1, 0), point(2, 0), point(1, 1));
        wall.triangle("cut", point(-1, 0), point(1, 0), point(-1, 2));
        wall.triangle("cut", point(-1, 3), point(1, 3), point(-1, 5));
        wall.triangle("outside", point(-1, 0), point(-2, 0), point(-1, 1));
        var target = new GeneratedMesh();
        target.triangle("cut", point(2, 0), point(3, 0), point(2, 1));
        wall.moveClippedInto(target, List.of((x, y) -> x));

        assertEquals(0, wall.parts.size());
        assertEquals(List.of("cut", "brick"), List.copyOf(target.parts.keySet()));
        var expected = new GeneratedMesh();
        expected.triangle("cut", point(2, 0), point(3, 0), point(2, 1));
        expected.triangle("cut", point(0, 0), point(1, 0), point(0, 1));
        expected.triangle("cut", point(0, 3), point(1, 3), point(0, 4));
        assertArrayEquals(expected.parts.get("cut").toArray(), target.parts.get("cut").toArray());
        assertEquals(3 * RigidGlb.STRIDE, target.parts.get("brick").size);
    }

    @Test
    void consumingTwoCutsKeepsTheSameStreamsAsCopyingEachStage() {
        var wall = new GeneratedMesh();
        for (int i = 0; i < 24; i++) {
            wall.triangle("inside", point(1, 0), point(2, 0), point(1, 1));
            wall.triangle("edge", point(-1, i), point(2, i), point(0, i + 1));
            wall.triangle("outside", point(-2, i), point(-1, i), point(-2, i + 1));
        }
        var inside = wall.parts.get("inside");
        List<GeneratedMesh.Keep> sector = List.of((x, y) -> x, (x, y) -> 30 - y);
        List<GeneratedMesh.Keep> ends = List.of((x, y) -> 8 - x - y, (x, y) -> 4 - x);
        var expected = wall.clipped(sector).clipped(ends);
        var first = wall.moveClipped(sector);
        var actual = first.moveClipped(ends);

        assertEquals(0, wall.parts.size());
        assertEquals(0, first.parts.size());
        assertSame(inside, actual.parts.get("inside"));
        assertEquals(List.of("inside", "edge"), List.copyOf(actual.parts.keySet()));
        expected.parts.forEach((name, data) -> assertArrayEquals(data.toArray(), actual.parts.get(name).toArray()));
    }

    private static float[] point(float x, float y) {
        var vertex = new float[RigidGlb.STRIDE];
        vertex[0] = x;
        vertex[1] = y;
        vertex[10] = x + y;
        return vertex;
    }

    @Test
    void weldPreservesCollidingSeamsAcrossArrayGrowthAndSourceReuse() {
        var vertices = new FloatArray(2);
        var weld = new GeneratedMesh.Welder(vertices, 2);
        // These two records have the same 31-based hash. The first must survive source reuse.
        float[] source = { 0f, 0f };
        assertEquals(0, weld.add(source, 0));
        source[0] = source[1] = -0f;
        assertEquals(1, weld.add(source, 0));
        vertices.add(0f, 0f);
        assertEquals(0, weld.weldLast());
        assertEquals(1, weld.add(source, 0));
        assertArrayEquals(new float[] { 0f, 0f, -0f, -0f }, vertices.toArray());

        // A new fragment sharing the same buffer must have independent indices.
        weld.clear();
        vertices.add(-0f, -0f);
        assertEquals(2, weld.weldLast());
        assertEquals(2, weld.add(source, 0));
        assertEquals(6, vertices.size);
    }

    @Test
    void growingWeldTablesStayIndependentOnAnInterleavedBuffer() {
        var vertices = new FloatArray();
        var first = new GeneratedMesh.Welder(vertices, 2);
        var second = new GeneratedMesh.Welder(vertices, 2);
        for (int i = 0; i < 4096; i++) {
            vertices.add(i, 1);
            assertEquals(2 * i, first.weldLast());
            vertices.add(i, 1);
            assertEquals(2 * i + 1, second.weldLast());
        }
        for (int i = 4095; i >= 0; i--) {
            assertEquals(2 * i, first.add(vertices.items, 4 * i + 2));
            assertEquals(2 * i + 1, second.add(vertices.items, 4 * i));
        }
        assertEquals(4096 * 4, vertices.size);
    }
}
