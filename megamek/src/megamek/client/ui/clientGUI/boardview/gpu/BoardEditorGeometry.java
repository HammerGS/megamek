/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.OrientedBoundingBox;
import megamek.common.board.Coords;

/** Object bounds, placement changes and picking results shared by editor views. */
final class BoardEditorGeometry {
    private BoardEditorGeometry() { }

    /**
     * A drawn object: its broad-phase world bounds and oriented outline, its anchor's level and world point, its placement (drags included),
     * whether this zoom shows it, and whether it is a decal's paint.
     */
    record ObjectShape(String id, BoundingBox bounds, OrientedBoundingBox outline, float anchorLevel, Vector3 anchor,
          megamek.common.board.BoardDecoration.Placement placement, boolean shown, boolean decal) { }

    record Placement(Coords coords, BoardScene.Feature feature) { }

    record DecorationHit(Coords coords, String id, float distance, float anchorZ) { }

    record SectionHit(String object, String component) { }

    /** A Select click's hit and the Layers component of what is drawn there. */
    record Pick(BoardGeometry.Hit hit, String component) { }

    /**
     * The placements of the objects on the tiles that differ, by identity, between the tiles a chunk last showed and
     * the next ones: the new placement, or null for an object that left them. The map source keeps unchanged tile
     * objects, so an edit reads only the tiles it changed. Without earlier tiles every tile counts as changed.
     */
    static Map<String, Placement> changedPlacements(List<BoardScene.Tile> shown, List<BoardScene.Tile> next) {
        boolean all = shown == null || shown.size() != next.size();
        Map<String, Placement> result = new HashMap<>();
        for (int index = 0; index < next.size(); index++) {
            var tile = next.get(index);
            if (all || shown.get(index) != tile) {
                if (!all) {
                    for (var feature : shown.get(index).features()) {
                        if (feature.decoration() != null) { result.putIfAbsent(feature.decoration().id(), null); }
                    }
                }
                for (var feature : tile.features()) {
                    if (feature.decoration() != null) {
                        Coords owner = feature.kind() == BoardScene.FeatureKind.BUILDING && GpuAuthoredBuilding.supports(feature)
                              ? tile.cover().reference().anchor() : tile.coords();
                        result.put(feature.decoration().id(), new Placement(owner, feature));
                    }
                }
            }
        }
        return result;
    }
}
