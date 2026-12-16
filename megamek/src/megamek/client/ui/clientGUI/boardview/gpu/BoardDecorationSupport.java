/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import megamek.common.board.BoardDecoration;

/** Resolve the supporting surface of a board decoration before applying its own elevation. */
final class BoardDecorationSupport {
    private BoardDecorationSupport() { }

    @FunctionalInterface
    interface ModelHeight {
        /** Highest supporting model surface in world units, or negative infinity when absent. */
        float height(String receiver, float x, float y);
    }

    static BoardScene.Tile receiving(BoardScene scene, BoardScene.Tile tile, BoardDecoration object, float x, float y) {
        // A held drag keeps its original owner until release, but already stands on its destination surface.
        var footprint = BoardGeometry.tile(scene, x, y);
        // Terrain-owned deck controls and rail stops stay on their owner's generated overhang.
        boolean ownerDeck = BoardFeatures.terrainOwned(object) && object.placement().receiver() != null
              && object.placement().receiver().terrain().equals("bridge");
        return ownerDeck || footprint == null ? tile : footprint;
    }

    /**
     * Apply {@link BoardDecoration.Placement#level} at the anchor. Where the requested surface is absent, try
     * the receiving hex centre, then the deck plane for a standing bridge, then the sampled ground. Rail riders
     * stand on the track at {@link BoardRail#railTop}. A guideway carries objects on its beam's carrier plane.
     */
    static float height(BoardScene scene, BoardScene.Feature feature, float groundHeight,
          List<BoardSurface.Face> ground, BoardBridge.Shape bridge, ModelHeight models, float x, float y,
          BoardScene.Tile owner) {
        float level = BoardGeometry.level(), scale = BoardGeometry.hexScale();
        float railTop = owner == null ? 0 : BoardRail.railTop(scene, owner, feature,
              (x - BoardGeometry.centerX(owner.coords())) / scale, (y - BoardGeometry.centerY(owner.coords())) / scale) * scale;
        return railTop + (float) (feature.decoration().placement().level(groundHeight / level, receiver -> {
            // Maglev cars wrap the beam and stand at the height of its route.
            if (receiver.equals("bridge") && BoardBridge.guideway(owner)) {
                return BoardRail.level(owner, BoardBridge.guidewayRoute(owner));
            }
            float height = supportHeight(receiver, ground, bridge, models, x, y);
            if (!Float.isFinite(height)) {
                height = supportHeight(receiver, ground, bridge, models,
                      BoardGeometry.centerX(owner.coords()), BoardGeometry.centerY(owner.coords()));
            }
            if (!Float.isFinite(height) && receiver.equals("bridge") && BoardBridge.standing(owner) != null) {
                height = BoardBridge.deckZ(owner);
            }
            return (Float.isFinite(height) ? height : groundHeight) / level;
        }) * level);
    }

    /**
     * The highest surface of a bridge deck, ice sheet, roof, industrial top or fuel tank at (x, y), or negative infinity
     * where it has none.
     */
    private static float supportHeight(String receiver, List<BoardSurface.Face> ground, BoardBridge.Shape bridge,
          ModelHeight models, float x, float y) {
        float height = Float.NEGATIVE_INFINITY;
        if (receiver.equals("bridge")) {
            height = BoardBridge.top(bridge, x, y);
        } else if (receiver.equals("ice")) {
            for (var face : ground) {
                if (face.finish() == BoardSurface.Finish.ICE) { height = Math.max(height, face.height(x, y)); }
            }
        } else {
            return models.height(receiver, x, y);
        }
        return height;
    }
}
