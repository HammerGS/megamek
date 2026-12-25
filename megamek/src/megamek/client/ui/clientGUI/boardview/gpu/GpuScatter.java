/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** Place instanced stones and bushes and emit the small grass clumps baked into the terrain. */
final class GpuScatter {
    static final String GRANITE = "terrain/surfaces/scatter-stone";
    private static final String DRY_GRASS = "vegetation/dry-grass";

    private GpuScatter() { }

    static BoardRelief.Stone stone(BoardSurface surface, List<BoardSurface.Face> terrain,
          BoardScene.Feature feature) {
        var tile = surface.tile;
        if (!BoardScatter.allowed(tile)) { return null; }
        boolean slab = feature.asset().equals("scatter-slab");
        float scale = BoardGeometry.hexScale();
        float radius = 3.25f * feature.scale() * scale;
        float height = feature.height() * BoardGeometry.level() * (slab ? .4f : 1);
        var spot = surface.relief.settle(BoardGeometry.centerX(tile.coords()) + feature.x() * scale,
              BoardGeometry.centerY(tile.coords()) + feature.y() * scale, radius);
        // Sink the rounded underside into the top. The highest point keeps the feature's authored elevation.
        float burial = .56f * height;
        // Sample the terrain beneath the whole cluster. The top of another stone is not a foundation.
        float ground = BoardSurface.sampleHeight(terrain, spot[0], spot[1], Float.NaN);
        if (!Float.isFinite(ground)) { return null; }
        if (Math.abs(ground - BoardGeometry.groundZ(tile)) > burial * .5f) {
            float bottom = ground - burial;
            for (int i = 0; i < 4; i++) {
                float x = spot[0] + (i == 0 ? radius : i == 1 ? -radius : 0);
                float y = spot[1] + (i == 2 ? radius : i == 3 ? -radius : 0);
                if (!(BoardSurface.sampleHeight(terrain, x, y, Float.NaN) >= bottom)) { return null; }
            }
        }
        var base = new Vector3(spot[0], spot[1], ground - burial);
        height += burial;
        if (!surface.relief.visibleScatter(base, height) || surface.relief.obstructed(base, radius, height)) {
            return null;
        }
        return new BoardRelief.Stone(base.x, base.y, base.z, (float) Math.toRadians(feature.rotation()),
              radius, height, Math.round(feature.rotation()), slab);
    }

    static final String SANDSTONE = "arid-stone";

    static boolean arid(int family) {
        return family == BoardScene.Surface.DESERT.ordinal() || family == BoardScene.Surface.SAND.ordinal();
    }

    /** A loose fragment shows mineral grain, without the ledges and ground cover of a whole cliff. */
    static String stoneMaterial(BoardScene.Surface family) {
        if (arid(family.ordinal())) { return "terrain/surfaces/" + SANDSTONE; }
        return switch (family) {
            case LUNAR, FUNGUS, MARS, VOLCANO -> "terrain/surfaces/" + family.wallMaterial();
            default -> GRANITE;
        };
    }

    static float diameter(BoardScene.Feature feature) {
        return (float) Math.hypot(8 * feature.scale() * BoardGeometry.hexScale(),
              feature.height() * BoardGeometry.level());
    }

    static Matrix4 bush(BoardScene.Tile tile, BoardSurface surface, BoardScene.Feature feature) {
        if (!BoardScatter.allowed(tile)) { return null; }
        var bush = BoardScatter.plant(tile.surface());
        float scale = BoardScatter.bushScale(bush.shape(), feature.scale());
        float[] spot = surface.relief.settle(BoardGeometry.centerX(tile.coords()) + feature.x() * BoardGeometry.hexScale(),
              BoardGeometry.centerY(tile.coords()) + feature.y() * BoardGeometry.hexScale(), BoardScatter.BUSH_RADIUS * scale);
        float x = spot[0], y = spot[1], z = surface.height(x, y) - .02f * scale;
        if (!visible(surface, bush, x, y, z, scale, scale)) { return null; }
        return new Matrix4().setToTranslation(x, y, z).rotate(Vector3.Z, feature.rotation()).scale(scale, scale, scale);
    }

    private static boolean visible(BoardSurface surface, BoardScatter.Piece piece, float x, float y, float z,
          float scale, float heightScale) {
        var base = new Vector3(x, y, z + piece.bottom() * heightScale);
        float height = (piece.shape().height() - piece.bottom()) * heightScale;
        return surface.relief.visibleScatter(base, height)
              && !surface.relief.obstructed(base, piece.radius() * scale, height);
    }

    interface Triangles {
        void triangle(String material, TerrainVertex a, TerrainVertex b, TerrainVertex c);
    }

    static void grass(Triangles mesh, BoardScene.Tile tile, BoardSurface surface, BoardScene.Feature feature) {
        if (!BoardScatter.allowed(tile)) { return; }
        var grass = BoardScatter.grass();
        float[] spot = surface.relief.settle(BoardGeometry.centerX(tile.coords()) + feature.x() * BoardGeometry.hexScale(),
              BoardGeometry.centerY(tile.coords()) + feature.y() * BoardGeometry.hexScale(), BoardRelief.metres(.3f));
        float x = spot[0], y = spot[1], ground = surface.height(x, y);
        float scale = feature.scale() * BoardGeometry.hexScale(), height = feature.height() * BoardGeometry.level();
        if (!visible(surface, grass, x, y, ground, scale, height)) { return; }
        Matrix4 transform = new Matrix4().setToTranslation(x, y, ground)
              .rotate(Vector3.Z, feature.rotation()).scale(scale, scale, height);
        float shade = .88f + .24f * feature.rotation() / 360;
        Color color = GpuColor.linear(.88f, .71f, .24f).mul(shade, shade, shade, 1);
        for (var polygon : grass.shape().polygons()) {
            triangle(mesh, polygon, transform, color, grass.shape().height());
        }
    }

    private static void triangle(Triangles mesh, BoardShape.Polygon polygon, Matrix4 transform, Color color, float height) {
        Vector3[] points = polygon.points();
        Vector3 a = points[0].cpy().mul(transform), b = points[1].cpy().mul(transform), c = points[2].cpy().mul(transform);
        Vector3 normal = new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).nor();
        // Each dry blade spans its own material layer in object space.
        boolean alongY = Math.abs(polygon.normal().x) > Math.abs(polygon.normal().y);
        float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
        for (Vector3 point : points) {
            float u = alongY ? point.y : point.x;
            low = Math.min(low, u);
            high = Math.max(high, u);
        }
        float span = Math.max(.0001f, high - low);
        mesh.triangle(DRY_GRASS, vertex(a, points[0], normal, color, alongY, low, span, height),
              vertex(b, points[1], normal, color, alongY, low, span, height),
              vertex(c, points[2], normal, color, alongY, low, span, height));
    }

    private static TerrainVertex vertex(Vector3 point, Vector3 local, Vector3 normal, Color color, boolean alongY,
          float low, float span, float height) {
        float u = ((alongY ? local.y : local.x) - low) / span;
        return new TerrainVertex(point, normal, Math.clamp(u, 0, 1), Math.clamp(local.z / height, 0, 1), color);
    }
}
