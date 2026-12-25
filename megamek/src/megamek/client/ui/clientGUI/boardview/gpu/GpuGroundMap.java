/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** World-aligned cover map and surface families used for grass, tundra and snow. */
final class GpuGroundMap {
    /** Texels per side, independent of board size. */
    static final int SIZE = 1024;
    /** The finest texel, in metres. */
    private static final float FINEST = .125f;
    /** The map is at least this many times as wide as the view it is drawn for, and at most {@link #WIDEST} times. */
    private static final float MARGIN = 1.5f, WIDEST = 3.2f;

    static final int GRASS = 1 << BoardScene.Surface.GRASS.ordinal(), SNOW = 1 << BoardScene.Surface.SNOW.ordinal();
    static final int EARTH = GRASS | SNOW | 1 << BoardScene.Surface.DIRT.ordinal() | 1 << BoardScene.Surface.SAND.ordinal()
          | 1 << BoardScene.Surface.ROCK.ordinal() | 1 << BoardScene.Surface.DESERT.ordinal()
          | 1 << BoardScene.Surface.TROPICAL.ordinal();

    /** The origin and texel are in world units. */
    static final class Window {
        float originX, originY, texel;

        float side() { return SIZE * texel; }

        /** Returns true when the caller must refill the entire map, including after a reset. */
        boolean fit(float minX, float minY, float maxX, float maxY, boolean reset) {
            float extent = Math.max(maxX - minX, maxY - minY), side = side(), finest = BoardRelief.metres(FINEST);
            if (!reset && texel > 0 && minX >= originX && maxX <= originX + side && minY >= originY
                  && maxY <= originY + side && (side <= extent * WIDEST || texel <= finest)) { return false; }
            texel = finest;
            while (SIZE * texel < extent * MARGIN) { texel *= 2; }
            side = side();
            // Texel centres stay where they are in the world when the map moves.
            originX = (float) Math.floor(((minX + maxX) / 2 - side / 2) / texel) * texel;
            originY = (float) Math.floor(((minY + maxY) / 2 - side / 2) / texel) * texel;
            return true;
        }
    }
}
