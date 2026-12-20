/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;

import org.junit.jupiter.api.Test;

class UiSceneTest {
    @Test
    void editingSharedVerticesDetachesAndAdvancesOnlyTheEditedMesh() {
        var data = new float[] { 0, 1, 2, 3 };
        var fixed = new UiScene.Mesh(2).sharedVertices(data);
        var edited = new UiScene.Mesh(2).sharedVertices(data);
        int previous = edited.version();
        edited.vertices(new float[] { 4, 5, 6, 7, 8 }, 1, 4);
        assertNotEquals(previous, edited.version());
        assertSame(data, fixed.vertexData());
        assertNotSame(data, edited.vertexData());
        assertArrayEquals(new float[] { 0, 1, 2, 3 }, data);
        assertArrayEquals(new float[] { 5, 6, 7, 8 }, edited.vertexData());
    }

    @Test
    void shrinkingGeometryKeepsCapacityAndDrawsOnlyTheActiveRange() {
        var mesh = new UiScene.Mesh(3, 2);
        var vertices = new float[50];
        mesh.vertices(vertices);
        var storage = mesh.vertexData();
        mesh.vertices(vertices, 10, 20);
        assertSame(storage, mesh.vertexData());
        assertEquals(4, mesh.count());
        assertEquals(20, mesh.vertexFloats());
        assertThrows(IllegalArgumentException.class, () -> mesh.vertices(vertices, 0, 13));
        assertEquals(4, mesh.count());
        var order = new short[] { 0, 1, 2, 2, 3, 0 };
        mesh.indices(order);
        assertEquals(6, mesh.count());
        var indices = mesh.indexData();
        mesh.indices(order, 3, 3);
        assertSame(indices, mesh.indexData());
        assertEquals(2, indices[0]);
        assertEquals(3, mesh.indexCount());
        assertEquals(3, mesh.count());
        mesh.indices(order, 0, 0);
        assertEquals(0, mesh.count());
        mesh.dispose();
        assertEquals(0, mesh.count());
    }

    @Test
    void missingShaderMetadataIdentifiesThePackagedResource() {
        var error = assertThrows(UncheckedIOException.class, () -> UiScene.program(UiSceneTest.class, "missing"));
        assertTrue(error.getCause().getMessage().contains("spv/missing.layout"));
    }
}
