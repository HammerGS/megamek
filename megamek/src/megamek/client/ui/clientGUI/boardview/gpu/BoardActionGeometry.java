/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;

import java.util.Set;

import jakarta.annotation.Nullable;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.Triangle;
import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/** Firing arcs and physical neighbours on the presented board. Distances are in hex radii. */
final class BoardActionGeometry {
    /** One Tactical View pixel at the reference zoom (38 pixels span 1.25 radii). */
    static final float PIXEL = 1.25f / 38;
    private static final float WEDGE_INNER = .8f;
    private static final float WEDGE_OUTER = 2.2f;
    private static final int WEDGE_SEGMENTS = 28;
    private static final Color FRONT = alpha(Color.WHITE, .3f);
    private static final Color WEDGE = alpha(GpuBoardMarks.MINT, .22f);
    private static final Color NEIGHBOUR = alpha(Color.WHITE, .22f);
    private static final Color TACTICAL_NEIGHBOUR = alpha(Color.WHITE, .35f);

    private BoardActionGeometry() { }

    static void draw(BoardScene scene, BoardSurface.Cache surfaces, GpuFireOrders.Snapshot fire,
          GpuPhysicalOptions.Snapshot physical, boolean tactical, Triangle sink) {
        if (fire.active()) {
            if (fire.frontArc() != null) {
                outline(scene, surfaces, sink, fire.frontArc().hexes(), .03f, false, FRONT);
            }
            if (fire.solution() != null && fire.solution().wedge() != null) {
                wedge(scene, surfaces, sink, fire.solution().wedge());
            }
        }
        if (!physical.active()) { return; }
        BoardScene.Unit attacker = unit(scene, physical.actorId());
        if (attacker == null) { return; }
        for (int direction = 0; direction < 6; direction++) {
            BoardScene.Tile tile = scene.tile(attacker.location().coords().translated(direction));
            if (tile == null) { continue; }
            if (tactical) {
                ring(scene, surfaces, sink, tile, 1.5f * PIXEL, .08f - .75f * PIXEL, 0, TACTICAL_NEIGHBOUR);
            } else {
                ring(scene, surfaces, sink, tile, .03f, .1f, .02f, NEIGHBOUR);
            }
        }
    }

    /** For a unit with multiple scene parts, use the first as the overlay's origin. */
    @Nullable
    static BoardScene.Unit unit(BoardScene scene, int id) {
        for (var unit : scene.units()) {
            if (unit.id() == id) { return unit; }
        }
        return null;
    }

    /** A flat weapon arc measured clockwise from the mount's facing. */
    private static void wedge(BoardScene scene, BoardSurface.Cache surfaces, Triangle sink,
          GpuFireOrders.WeaponArc arc) {
        BoardScene.Tile tile = scene.tile(arc.origin());
        if (tile == null) { return; }
        Vector3 center = GpuMoveRoute.on(scene, surfaces, tile, BoardGeometry.center(arc.origin(), 0), .08f);
        // A wrapped interval crosses north. Equal endpoints cover the full circle.
        int degrees = arc.end() > arc.start() ? arc.end() - arc.start() : arc.end() + 360 - arc.start();
        float from = (arc.facing() * 60 + arc.start()) * MathUtils.degreesToRadians;
        float sweep = degrees * MathUtils.degreesToRadians / WEDGE_SEGMENTS;
        float radius = BoardGeometry.width() / 2;
        for (int step = 0; step < WEDGE_SEGMENTS; step++) {
            float a = from + step * sweep;
            float b = a + sweep;
            sink.quad(polar(center, a, WEDGE_INNER, radius), polar(center, a, WEDGE_OUTER, radius),
                  polar(center, b, WEDGE_OUTER, radius), polar(center, b, WEDGE_INNER, radius), WEDGE, WEDGE.a);
        }
    }

    private static Vector3 polar(Vector3 center, float angle, float distance, float radius) {
        return new Vector3(center).add(MathUtils.sin(angle) * distance * radius,
              MathUtils.cos(angle) * distance * radius, 0);
    }

    /** A hex ring of the given width, inset from the hex edge. */
    static void ring(BoardScene scene, BoardSurface.Cache surfaces, Triangle sink, BoardScene.Tile tile,
          float width, float inset, float dy, Color color) {
        ring(scene, surfaces, sink, tile, width, inset, dy, color, Float.NaN);
    }

    static void ring(BoardScene scene, BoardSurface.Cache surfaces, Triangle sink, BoardScene.Tile tile,
          float width, float inset, float dy, Color color, float plane) {
        Vector3[] outer = corners(scene, surfaces, tile, 1 - inset, dy, plane);
        Vector3[] inner = corners(scene, surfaces, tile, 1 - inset - width, dy, plane);
        for (int corner = 0; corner < 6; corner++) {
            int next = (corner + 1) % 6;
            sink.quad(outer[corner], outer[next], inner[next], inner[corner], color, color.a);
        }
    }

    /** Draw only the sides whose neighbour falls outside the set. */
    static void outline(BoardScene scene, BoardSurface.Cache surfaces, Triangle sink, Set<Coords> set,
          float halfWidth, boolean dashed, Color color) {
        for (Coords coords : set) {
            BoardScene.Tile tile = scene.tile(coords);
            if (tile == null) { continue; }
            for (int direction = 0; direction < 6; direction++) {
                if (!set.contains(coords.translated(direction))) {
                    side(scene, surfaces, sink, tile, direction, halfWidth, dashed, color);
                }
            }
        }
    }

    /** One inset side, solid or three dashes of 20% every 34%. Sample just the two endpoints. */
    static void side(BoardScene scene, BoardSurface.Cache surfaces, Triangle sink, BoardScene.Tile tile,
          int direction, float halfWidth, boolean dashed, Color color) {
        int edge = Math.floorMod(1 - direction, 6);
        Vector3 center = BoardGeometry.center(tile.coords(), 0);
        Vector3 a = corner(scene, surfaces, tile, center, edge, .97f, .035f, Float.NaN);
        Vector3 b = corner(scene, surfaces, tile, center, (edge + 1) % 6, .97f, .035f, Float.NaN);
        if (!dashed) {
            segment(sink, a, b, halfWidth, color);
            return;
        }
        for (float t = 0; t < 1; t += .34f) {
            segment(sink, a.cpy().lerp(b, t), a.cpy().lerp(b, Math.min(1, t + .2f)), halfWidth, color);
        }
    }

    /** Vertical floor changes use crossed ribbons so every camera bearing can see them. */
    static void segment(Triangle sink, Vector3 a, Vector3 b, float halfWidth, Color color) {
        float dx = b.x - a.x;
        float dy = b.y - a.y;
        float length = (float) Math.hypot(dx, dy);
        float width = halfWidth * (BoardGeometry.width() / 2);
        if (length < .001f) {
            if (Math.abs(a.z - b.z) >= .001f) {
                sink.quad(a.cpy().add(width, 0, 0), a.cpy().add(-width, 0, 0),
                      b.cpy().add(-width, 0, 0), b.cpy().add(width, 0, 0), color, color.a);
                sink.quad(a.cpy().add(0, width, 0), a.cpy().add(0, -width, 0),
                      b.cpy().add(0, -width, 0), b.cpy().add(0, width, 0), color, color.a);
            }
            return;
        }
        float scale = width / length;
        float x = -dy * scale;
        float y = dx * scale;
        sink.quad(new Vector3(a.x + x, a.y + y, a.z), new Vector3(a.x - x, a.y - y, a.z),
              new Vector3(b.x - x, b.y - y, b.z), new Vector3(b.x + x, b.y + y, b.z), color, color.a);
    }

    /** Scale corners about the hex centre, draped over terrain or raised onto a fixed plane. */
    static Vector3[] corners(BoardScene scene, BoardSurface.Cache surfaces, BoardScene.Tile tile,
          float fraction, float dy, float plane) {
        Vector3 center = BoardGeometry.center(tile.coords(), 0);
        Vector3[] corners = new Vector3[6];
        for (int i = 0; i < 6; i++) {
            corners[i] = corner(scene, surfaces, tile, center, i, fraction, dy, plane);
        }
        return corners;
    }

    private static Vector3 corner(BoardScene scene, BoardSurface.Cache surfaces, BoardScene.Tile tile,
          Vector3 center, int corner, float fraction, float dy, float plane) {
        Vector3 point = BoardGeometry.inset(BoardGeometry.corner(tile.coords(), 0, corner), center, 1 - fraction);
        if (Float.isFinite(plane)) {
            point.z = plane + dy * (BoardGeometry.width() / 2);
            return point;
        }
        return GpuMoveRoute.on(scene, surfaces, tile, point, dy);
    }
}
