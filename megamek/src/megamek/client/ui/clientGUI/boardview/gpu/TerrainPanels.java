/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;

/** Material coordinates and wear for precast walls, bridge steel and elevator panels. */
final class TerrainPanels {
    private TerrainPanels() { }

    static final String BRIDGE_STEEL = "structures/common/painted-steel";
    static final String RETAINING_CONCRETE = "structures/common/cast-concrete";

    /** A face lies rather than stands where its normal rises above this. */
    private static final float LYING = .7f;

    /** The grime a Solaris lift's paint, steel and iron take where wear gathers (BoardElevator.Lift#wear). */
    private static final Color LIFT_GRIME = new Color(.5f, .41f, .32f, 1);

    /** One flat face of a precast wall; its concrete repeats every three metres along and up the wall. */
    static TerrainVertex[] precastPanel(BoardSurface.Face face) {
        return panel(face, BoardRelief.metres(3), p -> Color.WHITE);
    }

    /** A bridge facet drawn with its own finish ({@link BoardBridge.Finish}). */
    static TerrainVertex[] bridgePanel(BoardBridge.Facet face) {
        var finish = face.finish();
        var grain = finish.grain();
        var corners = panel(new BoardSurface.Face(face.a(), face.b(), face.c(), BoardSurface.Finish.WALL),
              grain == null ? Vector3.X : new Vector3(grain.y, -grain.x, 0), BoardRelief.metres(finish.metres()), p -> finish.colour());
        if (grain != null && Math.abs(face.normal().z) <= LYING) {
            for (var corner : corners) { corner.uv.set(corner.uv.y, corner.uv.x); }
        }
        return corners;
    }

    /**
     * Pour the upright supports like the concrete banks. Split the draw face at the waterline before the renderer
     * clamps height above the foot to zero. Otherwise a submerged foundation stretches the splash band down to the bed.
     */
    static void bridgeSupport(BoardScene.Tile tile, BoardBridge.Facet face, Consumer<List<TerrainVertex>> triangle) {
        var normal = face.normal();
        var data = TerrainSculpt.shadeColor(BoardRelief.Kind.CLIFF, 1, .5f, .5f, (float) Math.atan2(normal.y, normal.x));
        float base = BoardGeometry.surfaceZ(tile), top = BoardBridge.deckZ(tile), metre = BoardRelief.metres(1);
        var corners = List.of(face.a(), face.b(), face.c()).stream().map(p -> new TerrainVertex(p, normal,
              (p.z - base) / metre, Math.max(0, top - p.z) / metre, data)).toList();
        if (tile.liquid().present()) {
            var dry = new ArrayList<List<TerrainVertex>>(1);
            var wet = GpuWaterCover.splitCovered(corners, new Vector3(0, 0, base), 0, 0, 1, dry);
            if (!dry.isEmpty()) {
                GpuWaterCover.fan(dry.getFirst(), triangle);
                GpuWaterCover.fan(wet, triangle);
                return;
            }
        }
        triangle.accept(corners);
    }

    static TerrainVertex[] liftPanel(BoardElevator.Lift lift, BoardElevator.Part part, BoardSurface.Face face) {
        return panel(face, BoardRelief.metres(part.metres),
              p -> part.worn ? Color.WHITE.cpy().lerp(LIFT_GRIME, lift.wear(p)) : Color.WHITE);
    }

    /**
     * A face of precast or plated work, its material mapped by the face's axis at {@code repeat} world units, each corner
     * tinted by {@code tint}. A lying face on a hex edge ({@code landEdge}), as a band along a platform's rim, runs its
     * material along that edge.
     */
    private static TerrainVertex[] panel(BoardSurface.Face face, float repeat,
          java.util.function.Function<Vector3, Color> tint) {
        return panel(face, face.landEdge() < 0 ? Vector3.X : BoardGeometry.corner(new Coords(0, 0), 0, face.landEdge() + 1)
              .sub(BoardGeometry.corner(new Coords(0, 0), 0, face.landEdge())).nor(), repeat, tint);
    }

    /** As above, a lying face's material running {@code along}. */
    private static TerrainVertex[] panel(BoardSurface.Face face, Vector3 along, float repeat,
          java.util.function.Function<Vector3, Color> tint) {
        Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
        boolean lying = Math.abs(normal.z) > LYING;
        TerrainVertex[] corners = new TerrainVertex[3];
        Vector3[] points = { face.a(), face.b(), face.c() };
        for (int i = 0; i < 3; i++) {
            Vector3 p = points[i];
            float u = lying ? p.x * along.x + p.y * along.y : Math.abs(normal.y) > Math.abs(normal.x) ? p.x : p.y;
            float v = lying ? p.y * along.x - p.x * along.y : -p.z;
            corners[i] = new TerrainVertex(p, normal, u / repeat, v / repeat, tint.apply(p));
        }
        return corners;
    }
}
