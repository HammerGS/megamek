/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;

/** Material coordinates and wear for precast walls, bridge steel and elevator panels. */
final class TerrainPanels {
    private TerrainPanels() { }

    static final String BRIDGE_CONCRETE = "terrain/surfaces/" + BoardScene.Surface.CONCRETE.wallMaterial();
    static final String BRIDGE_STEEL = "structures/common/painted-steel";
    static final String RETAINING_CONCRETE = "structures/common/cast-concrete";

    /** The grime a Solaris lift's paint, steel and iron take where wear gathers (BoardElevator.Lift#wear). */
    private static final Color LIFT_GRIME = new Color(.5f, .41f, .32f, 1);

    /** One flat face of a precast wall; its concrete repeats every three metres along and up the wall. */
    static TerrainVertex[] precastPanel(BoardSurface.Face face) {
        return panel(face, BoardRelief.metres(3), p -> Color.WHITE);
    }

    static TerrainVertex[] steelPanel(BoardBridge.Facet face) {
        var triangle = new BoardSurface.Face(face.a(), face.b(), face.c(), BoardSurface.Finish.WALL);
        return panel(triangle, BoardRelief.metres(3), p -> face.colour());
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
        Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
        boolean lying = Math.abs(normal.z) > .7f;
        Vector3 along = lying && face.landEdge() >= 0 ? BoardGeometry.corner(new Coords(0, 0), 0, face.landEdge() + 1)
              .sub(BoardGeometry.corner(new Coords(0, 0), 0, face.landEdge())).nor() : new Vector3(1, 0, 0);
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
