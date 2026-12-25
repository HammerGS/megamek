/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.common.board.Coords;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/**
 * Classic terrain uses a plain column for each hex at its
 * level, topped by its Classic tileset art with the cliff-top rim along each drop and walled in its material down to
 * its lower neighbours or the board's floor. Only connected road and rail inclines cut the flat top, using the shared
 * route profiles with vertical sides. Generated bridges retain their own shapes; natural bridges keep a normal hex cap
 * over their hollow passage. Liquid retains its hex outline above a recessed bed. Drawing, tactical overlays and picking
 * all consume this same column geometry, independently of the Enhanced terrain's sculpted banks and cliffs.
 */
final class GpuTilesetTerrain {

    /** The old board's material walls: their art repeats every 96 units at hex scale 1. */
    static final float WALL_REPEAT = 96;
    /** Liquid moves this far above the surface, in hex-scale units. */
    static final float LIQUID_LIFT = .05f;
    /**
     * The falls hang clear of the wall in hex-scale units with their art repeating every 48
     * units down and 24 along at hex scale 1, the lip and the foot turning in four steps each.
     */
    private static final float FALL_CLEARANCE = .06f, FALL_REPEAT = 48, FALL_SPAN = 24;
    private static final int FALL_SEGMENTS = 4;
    static final int FALL_ROWS = 2 * (FALL_SEGMENTS + 1);

    private GpuTilesetTerrain() { }

    /** A natural cap carries dry terrain, never the water or legacy bridge sprite beneath it. */
    static BoardScene.Pixels naturalBridgeArt(BoardScene scene, BoardScene.Tile tile, BoardBridge.Deck deck) {
        if (deck == null || !deck.natural()) { return null; }
        for (int d = 0; d < 6; d++) {
            var bank = scene.neighbor(tile, d);
            if (BoardBridge.abutment(tile, bank, d) && !bank.liquid().present() && bank.surface() == deck.surface()
                  && bank.tileset() != null) {
                return bank.tileset();
            }
        }
        return null;
    }

    /** Tactical columns retain the authored pit artwork at its game level, without the sculpted view's recess. */
    private static float surfaceZ(BoardScene.Tile tile) {
        return tile.ultraSublevel() ? tile.elevation() * BoardGeometry.level() : BoardGeometry.surfaceZ(tile);
    }

    private static float solidZ(BoardScene.Tile tile) {
        return tile.liquid().present() && !tile.frozen() ? BoardGeometry.groundZ(tile) : surfaceZ(tile);
    }

    /** Only rendered routes and their paint receivers need a prepared road surface. */
    static boolean infrastructure(BoardScene scene, BoardScene.Tile tile) {
        return tile.wayExits() != 0 || BoardBridge.feature(tile) != null
              || tile.features().stream().anyMatch(BoardRail::route)
              || !BoardRoad.nearby(scene, tile).isEmpty() || BoardSurface.ramps(scene, tile) != 0
              || !BoardBridge.approaches(scene, tile).isEmpty();
    }

    /** The nominal column and its actual route cuts are shared by artwork, tactical overlays and picking. */
    static BoardTacticalGeometry.Surface column(BoardScene scene, BoardScene.Tile tile, float floor,
          BoardSurface source, Map<Coords, BoardSurface> sources) {
        if (tile.liquid().present()) { return plainColumn(scene, tile, floor); }
        if (source == null || !source.columns()) { source = BoardSurface.columns(scene, tile, TerrainLod.FULL); }
        var top = List.copyOf(source.groundFaces());
        return new BoardTacticalGeometry.Surface(top, List.of(), top, List.of(),
              List.copyOf(source.walls(scene, floor, sources)), List.of());
    }

    static BoardTacticalGeometry.Surface column(BoardScene scene, BoardScene.Tile tile, float floor) {
        return column(scene, tile, floor, null, Map.of());
    }

    /** Liquid also retains its complete hex footprint; depth is represented by a plain recessed bed. */
    private static BoardTacticalGeometry.Surface plainColumn(BoardScene scene, BoardScene.Tile tile, float floor) {
        float top = surfaceZ(tile), solidTop = solidZ(tile);
        Vector3 center = BoardGeometry.center(tile.coords(), 0);
        center.z = top;
        Vector3[] corners = new Vector3[6];
        for (int edge = 0; edge < 6; edge++) {
            corners[edge] = BoardGeometry.corner(tile.coords(), 0, edge);
            corners[edge].z = top;
        }
        List<BoardSurface.Face> tops = new ArrayList<>(), walls = new ArrayList<>();
        List<BoardSurface.Side> falls = new ArrayList<>();
        for (int edge = 0; edge < 6; edge++) {
            int next = (edge + 1) % 6, direction = BoardGeometry.edgeDirection(edge);
            var neighbor = scene.neighbor(tile, direction);
            Vector3 a = corners[edge], b = corners[next];
            triangle(tops, center, a, b, tile.frozen() && tile.water() ? BoardSurface.Finish.ICE : BoardSurface.Finish.TOP);
            wall(walls, tile, direction, a, b, solidTop, neighbor == null ? floor : solidZ(neighbor));
            if (open(tile, neighbor) && neighbor != null && !tile.frozen() && neighbor.elevation() < tile.elevation()) {
                float across = surfaceZ(neighbor);
                falls.add(new BoardSurface.Side(new Vector3(a), new Vector3(b), across, across, edge));
            }
        }
        boolean openWater = tile.liquid().present() && !tile.frozen();
        List<BoardSurface.Face> water = openWater ? List.copyOf(tops) : List.of();
        List<BoardSurface.Face> solid = tops;
        if (openWater) {
            solid = new ArrayList<>();
            for (var face : tops) {
                solid.add(new BoardSurface.Face(new Vector3(face.a().x, face.a().y, solidTop),
                      new Vector3(face.b().x, face.b().y, solidTop), new Vector3(face.c().x, face.c().y, solidTop),
                      BoardSurface.Finish.BED));
            }
        }
        return new BoardTacticalGeometry.Surface(List.copyOf(tops), List.of(), List.copyOf(solid),
              water, List.copyOf(walls), List.copyOf(falls));
    }
    /** Whether a liquid runs on across an edge: into the open liquid it joins, or off the board. */
    private static boolean open(BoardScene.Tile tile, BoardScene.Tile neighbor) {
        return neighbor == null || !neighbor.frozen() && tile.joins(neighbor);
    }

    /**
     * One stretch of an edge, from the column's height there down to what lies across it: an earth wall up to an
     * incline, a rock outcrop beyond, split as the rim splits them.
     */
    private static void wall(List<BoardSurface.Face> walls, BoardScene.Tile tile, int direction, Vector3 from, Vector3 to,
          float top, float bottom) {
        Vector3 a = new Vector3(from.x, from.y, top), b = new Vector3(to.x, to.y, top);
        wall(walls, tile, direction, a, b, bottom);
    }

    private static void wall(List<BoardSurface.Face> walls, BoardScene.Tile tile, int direction, Vector3 a, Vector3 b,
          float bottom) {
        float top = Math.max(a.z, b.z);
        if (bottom >= top) { return; }
        if (a.z < bottom) { a = new Vector3(a).lerp(b, (bottom - a.z) / (b.z - a.z)); }
        else if (b.z < bottom) { b = new Vector3(b).lerp(a, (bottom - b.z) / (a.z - b.z)); }
        boolean rock = BoardRim.high(tile, direction, Math.round((top - bottom) / BoardGeometry.level()));
        quad(walls, a, new Vector3(a.x, a.y, bottom), new Vector3(b.x, b.y, bottom), b,
              rock ? BoardSurface.Finish.OUTCROP : BoardSurface.Finish.WALL);
    }

    /** Grassland shows its dirt on an incline's side and its rock on a cliff's; other ground keeps its own material. */
    static String side(BoardScene.Surface surface, BoardSurface.Finish finish) {
        return surface == BoardScene.Surface.GRASS && finish != BoardSurface.Finish.OUTCROP
              ? BoardScene.Surface.DIRT.classicWall : surface.classicWall;
    }

    private static void quad(List<BoardSurface.Face> faces, Vector3 a, Vector3 b, Vector3 c, Vector3 d,
          BoardSurface.Finish finish) {
        triangle(faces, a, b, c, finish);
        triangle(faces, a, c, d, finish);
    }

    private static void triangle(List<BoardSurface.Face> faces, Vector3 a, Vector3 b, Vector3 c, BoardSurface.Finish finish) {
        if (new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).len2() > 1e-6f) {
            faces.add(new BoardSurface.Face(a, b, c, finish));
        }
    }

    record FallRow(Vector3 a, Vector3 b, Vector3 normal, float u, float v) { }

    /** The Classic sheet rounds the lip, hangs clear of the wall and spreads at the foot. UVs follow world height. */
    static List<FallRow> fall(BoardScene.Tile tile, BoardSurface.Side side) {
        float scale = BoardGeometry.hexScale(), lift = LIQUID_LIFT * scale, clearance = FALL_CLEARANCE * scale;
        float top = side.a().z + lift, low = side.lowA() + lift;
        float foot = Math.min(.5f * BoardSurface.fallLip(top, low), top - clearance - low);
        Vector3 outward = new Vector3(side.a()).add(side.b()).scl(.5f).sub(BoardGeometry.center(tile.coords(), 0));
        outward.z = 0;
        outward.nor();
        // Each step of the profile, from the edge: over the lip a quarter turn down, then a quarter turn out at the foot.
        float along = side.a().dst(side.b()) / (FALL_SPAN * scale), repeat = FALL_REPEAT * scale;
        var rows = new ArrayList<FallRow>(FALL_ROWS);
        for (int i = 0; i <= FALL_SEGMENTS; i++) {
            Vector3 normal = arc(outward, MathUtils.HALF_PI * i / FALL_SEGMENTS);
            var step = new Vector3(normal).scl(clearance).add(0, 0, top - clearance);
            rows.add(row(side, step, normal, along, repeat));
        }
        for (int i = FALL_SEGMENTS; i >= 0; i--) {
            Vector3 normal = arc(outward, MathUtils.HALF_PI * i / FALL_SEGMENTS);
            var step = new Vector3(outward).scl(clearance + foot).mulAdd(normal, -foot).add(0, 0, low + foot);
            rows.add(row(side, step, normal, along, repeat));
        }
        return rows;
    }

    /** A fall's normal a quarter turn from up (zero) to outward. */
    private static Vector3 arc(Vector3 outward, float angle) {
        return new Vector3(outward).scl(MathUtils.sin(angle)).add(0, 0, MathUtils.cos(angle));
    }

    private static FallRow row(BoardSurface.Side side, Vector3 step, Vector3 normal, float along, float repeat) {
        var a = new Vector3(side.a().x + step.x, side.a().y + step.y, step.z);
        var b = new Vector3(side.b().x + step.x, side.b().y + step.y, step.z);
        return new FallRow(a, b, normal, along, step.z / repeat);
    }
}
