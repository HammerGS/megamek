/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.function.Function;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.OrientedBoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.common.board.Coords;

/**
 * The handle that turns the Select tool's selection about the vertical axis through its {@code pivot}: one object or
 * decal, or one whole group about its members' centre. One object's handle attaches to its local +X bottom edge and turns
 * with its box. A group's handle uses the collective world envelope. The circle stays a readable size on screen.
 * {@code from} is what a drag's turn adds to: the object's rotation, or 0 for a group, whose value is its turn.
 */
record GpuEditorRotation(Vector3 pivot, Vector3 base, Vector3 tip, float radius, boolean group, double from) {
    private static final float HANDLE_LENGTH = 28, HANDLE_RADIUS = 7;

    static GpuEditorRotation of(BoardEditorSession.Snapshot state, BoardScene scene, Camera camera, float layoutScale,
          Function<Coords, List<BoardEditorGeometry.ObjectShape>> objects) {
        if (state == null || state.tool() != megamek.client.ui.boardeditor.BoardEditorSession.Tool.SELECT
              || state.selection().isEmpty() || state.selection().size() > 1 && state.group().isEmpty()) { return null; }
        var box = new com.badlogic.gdx.math.collision.BoundingBox().inf();
        OrientedBoundingBox outline = null;
        Vector3 pivot = new Vector3();
        double from = 0;
        for (var item : state.selection()) {
            var tile = scene.tile(item.coords());
            var object = item.object().isEmpty() || tile == null ? null : tile.features().stream().map(BoardScene.Feature::decoration)
                  .filter(decoration -> decoration != null && decoration.id().equals(item.object())).findFirst().orElse(null);
            var drawn = object == null ? null
                  : objects.apply(item.coords()).stream().filter(value -> value.id().equals(item.object())).findFirst().orElse(null);
            // A route is laid by painting its hexes; it does not turn.
            if (drawn == null || megamek.common.board.RailRoute.isRoute(object)) { return null; }
            box.ext(drawn.bounds());
            outline = drawn.outline();
            pivot.add(drawn.anchor().x, drawn.anchor().y, 0);
            from = object.rotation();
        }
        boolean group = state.selection().size() > 1;
        Vector3 base, outward;
        if (group) {
            outward = new Vector3(camera.direction).crs(camera.up); outward.z = 0; outward.nor();
            Vector3 centre = box.getCenter(new Vector3());
            float reach = Math.abs(outward.x) * box.getWidth() / 2 + Math.abs(outward.y) * box.getHeight() / 2;
            base = new Vector3(centre.x, centre.y, box.min.z).mulAdd(outward, reach);
        } else {
            var local = outline.getBounds();
            base = local.getCenter(new Vector3()); base.x = local.max.x; base.z = local.min.z;
            base.mul(outline.getTransform());
            outward = new Vector3(Vector3.X).rot(outline.getTransform()).nor();
        }
        pivot.scl(1f / state.selection().size());
        pivot.z = base.z;
        // The pivot's depth stays fixed through a Z turn; sizing at the moving side made a perspective grip drift
        // off the pointer's arc. Use the shared camera scale instead of subtracting nearly identical projections.
        float unit = layoutScale * BoardCamera.worldUnitsPerPixel(camera, pivot);
        Vector3 tip = new Vector3(base).mulAdd(outward, HANDLE_LENGTH * unit);
        Vector3 screen = camera.project(new Vector3(tip), 0, 0, camera.viewportWidth, camera.viewportHeight);
        if (!(unit > 0) || !Float.isFinite(unit) || screen.z < 0 || screen.z > 1) { return null; }
        float radius = HANDLE_RADIUS * layoutScale * BoardCamera.worldUnitsPerPixel(camera, tip);
        pivot.z = tip.z;
        return new GpuEditorRotation(pivot, base, tip, radius,
              group, group ? 0 : from);
    }

    boolean hit(Camera camera, int width, int height, float scale, int x, int y) {
        var screen = camera.project(new Vector3(tip), 0, 0, width, height);
        return Vector2.dst(screen.x, height - screen.y, x, y) <= (HANDLE_RADIUS + 4) * scale;
    }

    double angle(Ray ray) {
        float distance = Math.abs(ray.direction.z) < .00001f ? -1 : (tip.z - ray.origin.z) / ray.direction.z;
        if (distance <= 0) { return Double.NaN; }
        Vector3 point = ray.getEndPoint(new Vector3(), distance);
        return Math.atan2(point.y - pivot.y, point.x - pivot.x);
    }

    void turn(BoardSource source, long generation, double degrees) {
        source.editorValue(new BoardEditorSession.Command(group ? BoardEditorSession.Action.GROUP_VALUE
              : BoardEditorSession.Action.OBJECT_VALUE, "rotation", Long.toString((long) degrees)), false, generation);
    }

    GpuEditorRotation rotated(double degrees) {
        float turn = (float) (degrees - from);
        Vector3 b = new Vector3(base).sub(pivot).rotate(Vector3.Z, turn).add(pivot);
        Vector3 t = new Vector3(tip).sub(pivot).rotate(Vector3.Z, turn).add(pivot);
        return new GpuEditorRotation(pivot, b, t, radius, group, from);
    }
}
