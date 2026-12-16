/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/** Refit solid plants to the drawn terrain. A cliff or road can push previously separate bodies together. */
final class BoardPlantColony {
    /** Read the bottom of a near mesh once per model. A narrow crystal fan can straddle its bounding circle. */
    static final class Roots {
        private final boolean coral;
        private final float top;
        private final List<Vector3> outline = new ArrayList<>();
        private float radiusSquared;

        Roots(String asset, BoundingBox bounds) {
            coral = asset.startsWith("mars/");
            top = bounds.min.z + bounds.getDepth() * (coral ? .06f : .04f);
        }

        void include(float[] vertices, int position, int stride) {
            for (int i = position; i < vertices.length; i += stride) {
                if (vertices[i + 2] > top) { continue; }
                float x = vertices[i], y = vertices[i + 1];
                if (coral) {
                    radiusSquared = Math.max(radiusSquared, x * x + y * y);
                } else {
                    var root = new Vector3(x, y, 0);
                    if (outline.stream().noneMatch(p -> p.epsilonEquals(root, .001f))) { outline.add(root); }
                }
            }
        }
    }

    private final BoardScene scene;
    private final BoardScene.Tile tile;
    private final Function<BoardScene.Tile, BoardSurface> support;
    private final List<BoardRoad> ways;
    private final List<BoardPlantFootprint> occupied = new ArrayList<>();
    private final Map<BoardPlantFootprint.Key, BoardPlantFootprint> shapes = new HashMap<>();
    private final float cx, cy, unit;

    BoardPlantColony(BoardScene scene, BoardScene.Tile tile, Function<BoardScene.Tile, BoardSurface> support) {
        this.scene = scene;
        this.tile = tile;
        this.support = support;
        cx = BoardGeometry.centerX(tile.coords());
        cy = BoardGeometry.centerY(tile.coords());
        unit = BoardGeometry.hexScale();
        ways = BoardRoad.nearbyWays(scene, tile);
    }

    static boolean rooted(String asset) { return asset.startsWith("mars/") || asset.startsWith("crystal/"); }

    private static float coralScale(BoardScene.Feature feature, BoundingBox bounds) {
        float depth = bounds.getDepth();
        return feature.height() * BoardGeometry.level() / (depth - depth * .06f);
    }

    /** Reserve a survivor's original space without moving it as other members disappear. */
    void retain(BoardScene.Feature feature, BoundingBox bounds, Matrix4 pose, float elevation) {
        float inset = feature.asset().startsWith("mars/")
              ? (bounds.min.z + bounds.getDepth() * .06f) * coralScale(feature, bounds) : 0;
        float z = pose.val[Matrix4.M23] - feature.elevation() * BoardGeometry.level() + inset
              - elevation * BoardGeometry.level();
        occupied.add(BoardPlantFootprint.of(feature, shapes).at((pose.val[Matrix4.M03] - cx) / unit,
              (pose.val[Matrix4.M13] - cy) / unit, z / unit));
    }

    boolean place(BoardScene.Feature feature, BoundingBox bounds, Roots roots, BoardSurface surface, Matrix4 pose) {
        boolean coral = roots != null && roots.coral;
        boolean crystal = roots != null && !roots.coral;
        float scale = coral ? coralScale(feature, bounds) : 0;
        float radius = coral ? (float) Math.sqrt(roots.radiusSquared) * scale
              * (float) Math.max(feature.stretch().x(), feature.stretch().y()) : BoardRelief.metres(BoardRelief.TREE_ROOM);
        float room = crystal ? 0 : coral && tile.road() != BoardRoad.Kind.NONE ? BoardRelief.metres(.8f) : radius;
        float inset = coral ? roots.top * scale : 0;
        float size = crystal ? BoardTreeCoverage.scale(feature, bounds.getDepth()) * unit : 0;
        double rotation = Math.toRadians(feature.rotation());
        float cosine = crystal ? (float) Math.cos(rotation) : 0;
        float sine = crystal ? (float) Math.sin(rotation) : 0;
        var shape = BoardPlantFootprint.of(feature, shapes);
        for (int attempt = 0; attempt <= 128; attempt++) {
            float x = cx + feature.x() * unit, y = cy + feature.y() * unit;
            if (attempt > 0) {
                float reach = 32 * unit * (float) Math.sqrt(attempt / 128f);
                double angle = rotation + attempt * 2.399963;
                x += reach * (float) Math.cos(angle);
                y += reach * (float) Math.sin(angle);
            }
            // Only the first attempt can use the original planting pit.
            var spot = attempt == 0 ? surface.relief.treeSpot(feature, x, y, room) : surface.relief.settle(x, y, room);
            x = spot[0];
            y = spot[1];
            float base = surface.height(x, y);
            if (crystal) {
                boolean supported = true;
                for (var root : roots.outline) {
                    float dx = root.x * size * (float) feature.stretch().x();
                    float dy = root.y * size * (float) feature.stretch().y();
                    float rx = x + cosine * dx - sine * dy, ry = y + sine * dx + cosine * dy;
                    if (surface.relief.clearance(rx, ry) < -.001f) { supported = false; break; }
                    base = Math.min(base, surface.height(rx, ry));
                }
                if (!supported) { continue; }
            } else if (coral) {
                // Sample the adjacent hex too. A single high point must not suspend a wide root above the slope.
                for (int sample = 0; sample < 8; sample++) {
                    double angle = sample * Math.PI / 4;
                    float rx = x + radius * (float) Math.cos(angle), ry = y + radius * (float) Math.sin(angle);
                    var receiving = BoardGeometry.tile(scene, rx, ry);
                    var ground = receiving == null || receiving == tile ? surface : support.apply(receiving);
                    base = Math.min(base, ground.height(rx, ry));
                }
                base -= inset;
            }
            float z = base + inset - tile.elevation() * BoardGeometry.level();
            var body = shape.at((x - cx) / unit, (y - cy) / unit, z / unit);
            if (!body.inside() || BoardRoad.distance(ways, x, y) < BoardRoad.SHOULDER + 2
                  || occupied.stream().anyMatch(body::overlaps)) { continue; }
            occupied.add(body);
            BoardPropPlacement.placeProp(pose, feature, x, y, base, bounds.getDepth(), bounds.min.z, scale, false);
            return true;
        }
        return false;
    }
}
