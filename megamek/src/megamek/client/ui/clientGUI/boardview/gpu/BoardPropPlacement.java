/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/** World transforms for scenery, detached limbs and their local lights. */
final class BoardPropPlacement {
    private BoardPropPlacement() { }

    /** Fit measured models to their rules height. The remaining props are already in board units. */
    static float sourceHeight(BoardScene.Feature feature, BoundingBox bounds) {
        boolean fit = feature.kind() == BoardScene.FeatureKind.TREE || BoardFungus.asset(feature.asset())
              || feature.kind() == BoardScene.FeatureKind.METAL || feature.kind() == BoardScene.FeatureKind.BUILDING
              || feature.asset().startsWith("buildings/") || BoardFeatures.mobileGear(feature.asset());
        return fit ? bounds.getDepth() : 1;
    }

    /** A quarter turn lays the limb's local +X end on the ground. Avoid BoundingBox.mul's shared scratch vector. */
    static void placeLimb(Matrix4 transform, BoardScene.Feature feature, float x, float y, float base, BoundingBox bounds) {
        float scale = feature.scale() * BoardGeometry.tuning().unitScale() * BoardGeometry.hexScale();
        transform.setToTranslation(x, y, base).rotate(Vector3.Z, feature.rotation())
              .rotate(Vector3.Y, 90).scale(scale, scale, scale);
        var center = bounds.getCenter(new Vector3()).mul(transform);
        transform.val[Matrix4.M03] += x - center.x;
        transform.val[Matrix4.M13] += y - center.y;
        transform.val[Matrix4.M23] += bounds.max.x * scale + .12f * BoardGeometry.hexScale();
    }

    /** World placement on a sampled support. Kit storeys keep their authored height and trees fit their near mesh. */
    static void placeProp(Matrix4 transform, BoardScene.Feature feature, float px, float py, float base,
          float sourceHeight, float minZ, float coralScale, boolean assembled) {
        boolean coral = feature.asset().startsWith("mars/");
        boolean metal = feature.kind() == BoardScene.FeatureKind.METAL;
        float verticalScale = coral ? coralScale
              : BoardIndustrial.supports(feature) ? feature.modelScale() * BoardGeometry.level() / BoardGeometry.MODEL_LEVEL_HEIGHT
              : assembled ? BoardGeometry.level() / BoardGeometry.MODEL_LEVEL_HEIGHT
              : feature.height() * BoardGeometry.level() / sourceHeight;
        // Authored colonies and understory retain their proportions when fitted to the foliage height.
        float horizontalScale = feature.kind() == BoardScene.FeatureKind.TREE
              ? BoardTreeCoverage.scale(feature, sourceHeight) * BoardGeometry.hexScale()
              : BoardFungus.asset(feature.asset()) || coral || feature.asset().startsWith("vegetation/foliage-")
                    ? verticalScale : feature.modelScale() * BoardGeometry.hexScale();
        transform.setToTranslation(px, py, base + feature.elevation() * BoardGeometry.level()
                    - (metal ? minZ * verticalScale + .02f * BoardGeometry.level() : 0))
              .rotate(Vector3.Z, feature.rotation())
              .scale(horizontalScale * (float) feature.stretch().x(), horizontalScale * (float) feature.stretch().y(),
                    verticalScale * (float) feature.stretch().z());
    }

    static List<GpuLavaLighting.Source> placedLights(List<RigidGlb.NightLight> lights, Matrix4 transform, int tile) {
        float scale = GpuAuthoredBuilding.lightScale(transform);
        return lights.stream().map(light -> new GpuLavaLighting.Source(tile,
              new Vector3(light.position()).mul(transform), light.power(), light.color(), light.size() * scale,
              light.end() == null ? null : new Vector3(light.end()).mul(transform), 0)).toList();
    }
}
