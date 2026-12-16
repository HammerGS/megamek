/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Font;
import java.util.Arrays;
import java.util.Map;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** The plotted route stays visible through models and terrain, without changing board depth or pick IDs. */
final class VulkanMovePath {
    private final VulkanUi.Layer layer;
    private BoardSurface.Cache surfaces;
    private final float[] projection = new float[16];
    private VulkanScene.Picking installed;
    private BoardScene scene;
    private GpuMovePlan.Snapshot move;
    private GpuMoveRoute path;
    private BoardCamera camera;
    private Map<GpuMovePlan.Band, Integer> colors;
    private int revision, width, height;
    private float scale;

    VulkanMovePath(VulkanUi.Layer layer) {
        this.layer = layer;
    }

    GpuMoveRoute.Ghost ghost() { return path == null ? null : path.ghost(); }

    void clear() {
        if (move == null) { return; }
        layer.clear();
        surfaces = null;
        installed = null;
        scene = null;
        move = null;
        path = null;
    }

    void update(GlyphAtlas atlas, Font regular, BoardCamera camera, BoardSource.Frame frame, int hovered,
          Map<GpuMovePlan.Band, Integer> colors, int width, int height, float scale, VulkanScene.Picking ground) {
        var next = frame.panels().move();
        if (frame.scene() == null || !GpuMovePlan.drawsRoute(next)
              || next.route().isEmpty() && (hovered != Entity.NONE || next.hover().isEmpty())) {
            clear();
            return;
        }
        boolean rebuild = installed != ground || revision != BoardGeometry.revision() || move != next
              || !GpuBoardMarks.sameDrawing(scene, frame.scene());
        if (!rebuild && width == this.width && height == this.height && scale == this.scale
              && colors.equals(this.colors)
              && Arrays.equals(projection, camera.camera.combined.val)) { return; }
        if (rebuild) {
            if (installed != ground) {
                installed = ground;
                surfaces = new BoardSurface.Cache();
                surfaces.installed(ground.surfaces()::get);
            }
            revision = BoardGeometry.revision();
            move = next;
            scene = frame.scene();
            path = null;
            for (var unit : scene.units()) {
                if (unit.id() == move.entityId()) {
                    path = GpuMoveRoute.build(scene, surfaces, move, unit, hovered);
                    break;
                }
            }
        }
        System.arraycopy(camera.camera.combined.val, 0, projection, 0, projection.length);
        this.camera = camera;
        this.colors = colors;
        this.width = width;
        this.height = height;
        this.scale = scale;
        layer.clear();
        if (path != null) { draw(atlas, regular); }
    }

    private void draw(GlyphAtlas atlas, Font regular) {
        var dot = atlas.layout(regular.deriveFont(24f), "\u25cf");
        for (var leg : path.legs()) {
            int color = color(leg.band());
            for (var stroke : leg.strokes()) {
                float radius = radius(stroke.from());
                if (leg.jump()) {
                    disc(dot, project(stroke.from()), Math.max(2 * scale, 2 * radius * GpuMoveRoute.JUMP_DOT), color);
                } else {
                    line(project(stroke.from()), project(stroke.to()),
                          Math.max(1.6f * scale, 2 * radius * GpuMoveRoute.DASH_WIDTH), color);
                }
            }
        }
        for (var leg : path.legs()) {
            disc(dot, project(leg.to()), Math.max(4 * scale, 2 * radius(leg.to()) * GpuMoveRoute.STEP_DOT),
                  color(leg.band()));
        }
        if (!path.legs().isEmpty()) {
            ring(path.destination().coords(), path.center(), .05f, .02f, color(path.band()));
        }
        var arrow = path.arrow();
        var tip = project(arrow.tip());
        float stroke = Math.max(2 * scale, .1f * radius(arrow.tip()));
        int white = path.legs().isEmpty() || path.strength() == 1 ? 0xffffffff : 0x80ffffff;
        line(project(arrow.left()), tip, stroke, white);
        line(project(arrow.right()), tip, stroke, white);
        if (path.legs().isEmpty()) { return; }
        for (var pin : path.pins()) {
            ring(pin.tile().coords(), pin.center(), .06f, .2f, 0xf2ffffff);
        }
    }

    private int color(GpuMovePlan.Band band) {
        return (colors.get(band) & 0x00ffffff) | (Math.round(255 * path.strength()) << 24);
    }

    private float radius(Vector3 at) {
        return BoardGeometry.width() / (2 * BoardCamera.worldUnitsPerPixel(camera.camera, at));
    }

    private Vector2 project(Vector3 world) {
        var point = BoardCamera.project(camera.camera, world);
        if (point != null) { point.y = height - point.y; }
        return point;
    }

    private void ring(Coords coords, Vector3 center, float thickness, float inset, int color) {
        float stroke = Math.max(1.5f * scale, thickness * radius(center));
        var anchor = BoardGeometry.center(coords, 0);
        Vector2 previous = null;
        for (int i = 0; i <= 6; i++) {
            var point = BoardGeometry.inset(BoardGeometry.corner(coords, 0, i), anchor, inset + thickness / 2);
            point.z = center.z + .02f * (BoardGeometry.width() / 2);
            Vector2 next = project(point);
            line(previous, next, stroke, color);
            previous = next;
        }
    }

    private void line(Vector2 a, Vector2 b, float stroke, int color) {
        if (a == null || b == null) { return; }
        layer.line(a.x, a.y, b.x, b.y, stroke + 1.5f * scale, (color >>> 25) << 24);
        layer.line(a.x, a.y, b.x, b.y, stroke, color);
    }

    /** Reuse the atlas's filled circle, centering its ink independently of the font's baseline. */
    private void disc(GlyphAtlas.Run dot, Vector2 at, float diameter, int color) {
        if (at == null) { return; }
        dot.draw(0, 0, 1, color, (x, y, w, h, u0, v0, u1, v1, ink) -> {
            float size = diameter * 1.45f;
            layer.quad(at.x - size / 2, at.y - size / 2, size, size, u0, v0, u1, v1, ink);
        });
    }
}
