/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** Authored rough variants: one placement supplies the visible model, picking and unit support. */
public final class BoardRough {
    private BoardRough() { }

    // Capture does not load geometry. Terrain workers share complete immutable CPU shapes, without GPU resources.
    private static final BoardKit<Map<String, BoardShape>> KIT = new BoardKit<>(BoardRough::load);

    private static Map<String, BoardShape> load() {
        Map<String, BoardShape> result = new HashMap<>();
        for (String name : List.of("dragon-tooth", "felled-trunk", "charred-stump", "fallen-stump", "sawn-stump", "sawn-log")) {
            String asset = "rough/" + name;
            result.put(asset, BoardShape.loadModel(asset));
        }
        return Map.copyOf(result);
    }

    record Placement(String asset, Matrix4 transform) { }

    static void reload() { KIT.reload(); }

    static List<Placement> place(BoardSurface surface) {
        List<BoardScene.Feature> features = surface.tile.features().stream()
              .filter(feature -> feature.kind() == BoardScene.FeatureKind.ROUGH).toList();
        if (features.isEmpty()) { return List.of(); }
        List<Placement> placements = new ArrayList<>();
        BoardRelief.Ground ground = surface.relief.ground(surface.faces.stream()
              .filter(face -> face.finish() != BoardSurface.Finish.OUTCROP
                    && face.finish() != BoardSurface.Finish.DRESSING && face.finish() != BoardSurface.Finish.ICE).toList());
        for (BoardScene.Feature feature : features) {
            BoardShape shape = KIT.get().get(feature.asset());
            float x = BoardGeometry.centerX(surface.tile.coords()) + feature.x() * BoardGeometry.hexScale();
            float y = BoardGeometry.centerY(surface.tile.coords()) + feature.y() * BoardGeometry.hexScale();
            // Height 0 keeps the model's own proportions: timber at its real size.
            float scale = feature.scale() * BoardGeometry.hexScale();
            float height = feature.height() > 0 ? feature.height() * BoardGeometry.level() : shape.height() * scale;
            Matrix4 transform = new Matrix4().setToTranslation(x, y, 0).rotate(Vector3.Z, feature.rotation())
                  .scale(scale, scale, height / shape.height());
            Map<Vector3, Vector3> points = new HashMap<>();
            float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
            for (BoardShape.Polygon polygon : shape.polygons()) {
                for (Vector3 point : polygon.points()) {
                    if (points.containsKey(point)) { continue; }
                    Vector3 placed = new Vector3(point).mul(transform);
                    points.put(point, placed);
                    float support = ground.height(placed.x, placed.y);
                    low = Math.min(low, support);
                    high = Math.max(high, support);
                }
            }
            // Retain the captured rows and route clearance. Omit a solid spanning a cliff or a receding edge;
            // elsewhere bury its base in the downhill ground so neither concrete nor timber floats.
            if (!Float.isFinite(low) || high - low > height * .8f) { continue; }
            // A stacked log rests its elevation above that: levels at the model's own proportions, as its height 0 keeps.
            float base = low - .025f * BoardGeometry.level()
                  + feature.elevation() * BoardGeometry.MODEL_LEVEL_HEIGHT * BoardGeometry.hexScale();
            transform.val[Matrix4.M23] = base;
            points.values().forEach(point -> point.z += base);
            for (BoardShape.Polygon polygon : shape.polygons()) {
                Vector3[] p = polygon.points();
                surface.faces.add(new BoardSurface.Face(points.get(p[0]), points.get(p[1]), points.get(p[2]),
                      BoardSurface.Finish.ROUGH));
            }
            placements.add(new Placement(feature.asset(), transform));
        }
        return List.copyOf(placements);
    }
}
