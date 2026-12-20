/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.Color;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/**
 * A corner of a terrain face before either renderer packs it. Positions and normals borrow the surface geometry.
 * Clipping and blending create fresh corners where they interpolate or retag a face.
 */
final class TerrainVertex {
    final Vector3 position;
    final Vector3 normal;
    final Vector2 uv;
    final Color color;

    TerrainVertex(Vector3 position, Vector3 normal, float u, float v, Color color) {
        this.position = position;
        this.normal = normal;
        uv = new Vector2(u, v);
        this.color = color;
    }

    TerrainVertex interpolate(TerrainVertex other, float amount) {
        var point = new TerrainVertex(position.cpy().lerp(other.position, amount),
              normal.cpy().lerp(other.normal, amount), uv.x, uv.y, color.cpy().lerp(other.color, amount));
        point.uv.lerp(other.uv, amount);
        return point;
    }
}
