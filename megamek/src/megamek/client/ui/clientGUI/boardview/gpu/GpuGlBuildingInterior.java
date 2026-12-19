/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.graphics.g3d.utils.shapebuilders.BoxShapeBuilder;
import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBuildingInterior.Storey;

/** Build OpenGL floor and support models only when that renderer requests an interior. */
final class GpuGlBuildingInterior {
    private static final float SPACING = 22;
    private static final float STRUT_WIDTH = 1.6f;
    private static final long ATTRIBUTES = VertexAttributes.Usage.Position | VertexAttributes.Usage.Normal;

    private GpuGlBuildingInterior() { }

    static Model build(Model shell, int levels) {
        float height = shell.calculateBoundingBox(new BoundingBox()).max.z;
        var triangles = GpuTerrain.triangles(shell);
        var roof = GpuBuildingInterior.plane(triangles, height, true);
        // Curved dome shells have no horizontal top cap. Their projected shell still bounds an explicit interior override.
        if (roof.isEmpty()) { roof = GpuBuildingInterior.triangles(GpuBuildingInterior.area(triangles)); }
        return build(roof, height, levels);
    }

    /** Extrude the clipped external footprint through the wall stack for the generated interior. */
    static Model build(List<Vector3> roof, float height, int levels) {
        if (roof.isEmpty() || height <= 0 || levels < 1) {
            throw new IllegalArgumentException("Building interior needs a footprint and positive height");
        }
        return buildStoreys(java.util.Collections.nCopies(levels, Storey.of(roof)), height / levels, levels);
    }

    /** Floors and supports stay within their own storey's shell, including setbacks above shorter neighbours. */
    static Model buildStoreys(List<Storey> footprints, float levelHeight, int floorCount) {
        ModelBuilder builder = new ModelBuilder();
        builder.begin();
        builder.node().id = "struts";
        Material strutMaterial = new Material("struts", ColorAttribute.createDiffuse(0.29f, 0.31f, 0.33f, 1));
        for (int level = 0; level < footprints.size(); level++) {
            var columns = columns(footprints.get(level).triangles());
            if (columns.isEmpty()) { continue; }
            MeshPartBuilder struts = builder.part("struts-" + level, GL20.GL_TRIANGLES, ATTRIBUTES, strutMaterial);
            for (Vector3 column : columns) {
                BoxShapeBuilder.build(struts, column.x, column.y, (level + .499f) * levelHeight,
                      STRUT_WIDTH, STRUT_WIDTH, levelHeight);
            }
        }
        builder.node().id = "floors";
        Material floorMaterial = new Material("floors", ColorAttribute.createDiffuse(0.58f, 0.56f, 0.52f, 1));
        for (int level = 0; level < floorCount; level++) {
            var storey = footprints.get(level);
            if (storey.triangles().isEmpty()) { continue; }
            // Separate parts let ModelBuilder split tall structures before a mesh exceeds its vertex limit.
            MeshPartBuilder floors = builder.part("floor-" + level, GL20.GL_TRIANGLES, ATTRIBUTES, floorMaterial);
            GpuBuildingInterior.floor(new GpuMeshWriter(floors), storey, level, levelHeight);
        }
        return builder.end();
    }

    /** Column positions across the storey; only their plan position matters. */
    private static List<Vector3> columns(List<Vector3> roof) {
        BoundingBox bounds = new BoundingBox().inf();
        roof.forEach(bounds::ext);
        List<Vector3> columns = new ArrayList<>();
        int across = Math.max(1, (int) (bounds.getWidth() / SPACING));
        int along = Math.max(1, (int) (bounds.getHeight() / SPACING));
        for (int x = 0; x < across; x++) {
            for (int y = 0; y < along; y++) {
                addColumn(columns, roof, bounds.min.x + bounds.getWidth() * (x + 0.5f) / across,
                      bounds.min.y + bounds.getHeight() * (y + 0.5f) / along);
            }
        }
        // Small or disconnected wings can miss the grid. Give uncovered roof sections a nearby support.
        for (int index = 0; index < roof.size(); index += 3) {
            Vector3 center = new Vector3(roof.get(index)).add(roof.get(index + 1)).add(roof.get(index + 2)).scl(1f / 3);
            if (columns.stream().noneMatch(column -> (column.x - center.x) * (column.x - center.x)
                  + (column.y - center.y) * (column.y - center.y) < SPACING * SPACING)) {
                addColumn(columns, roof, center.x, center.y);
            }
        }
        return columns;
    }

    private static void addColumn(List<Vector3> columns, List<Vector3> roof, float x, float y) {
        float half = STRUT_WIDTH / 2;
        // Checking the footprint keeps columns out of courtyards, gaps and concave outside corners.
        if (inside(roof, x, y) && inside(roof, x - half, y - half) && inside(roof, x + half, y - half)
              && inside(roof, x - half, y + half) && inside(roof, x + half, y + half)) {
            columns.add(new Vector3(x, y, 0));
        }
    }

    private static boolean inside(List<Vector3> roof, float x, float y) {
        for (int index = 0; index < roof.size(); index += 3) {
            Vector3 a = roof.get(index), b = roof.get(index + 1), c = roof.get(index + 2);
            if (Intersector.isPointInTriangle(x, y, a.x, a.y, b.x, b.y, c.x, c.y)) {
                return true;
            }
        }
        return false;
    }
}
