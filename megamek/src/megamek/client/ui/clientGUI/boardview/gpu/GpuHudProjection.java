/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.widgets.Rectangle;
import megamek.client.ui.widgets.Vector2;
import megamek.common.board.Coords;

/** The HUD sees the positions of the units actually drawn, in stage units (y up) and in board space. */
final class GpuHudProjection {
    private static final float UNIT_RECT_WIDTH = .55f;
    private final BoardScene scene;
    private final BoardCamera camera;
    private final long revision;
    private final float stage, hexPixels;
    private Map<Integer, Rectangle> rects = new HashMap<>();
    private Map<Integer, Vector2> heads = new HashMap<>();
    private Map<Integer, Vector2> positions = new HashMap<>();
    private GpuHud.HudView shown;
    private GpuFireOrders.Snapshot orders;

    GpuHudProjection(BoardScene scene, BoardCamera camera, float stageWidth, float scale) {
        this.scene = scene;
        this.camera = camera;
        revision = camera.revision();
        stage = stageWidth / camera.camera.viewportWidth;
        hexPixels = UnitScreenScale.hexPixels(camera.camera.zoom, scale);
    }

    /** A renderer that retains its poses can also retain their projected rectangles until the viewport changes. */
    boolean matches(BoardScene scene, BoardCamera camera, float stageWidth, float scale) {
        return this.scene == scene && this.camera == camera && revision == camera.revision()
              && stage == stageWidth / camera.camera.viewportWidth
              && hexPixels == UnitScreenScale.hexPixels(camera.camera.zoom, scale);
    }

    /** Add the centre part only. The minimap also needs positions behind the camera. */
    void unit(BoardScene.Unit unit, Vector3 position, Vector3 anchor) {
        int id = unit.id();
        positions.put(id, new Vector2(position.x, position.y));
        Vector2 head = GpuNameplates.project(camera.camera, anchor);
        Vector2 ground = GpuNameplates.project(camera.camera, position);
        if (head == null || ground == null) { return; }
        heads.put(id, head.scl(stage));
        ground.scl(stage);
        if (camera.tactical()) {
            // The base's oval can be centred off the unit's position when its hexes are.
            var oval = GpuUnitBases.oval(scene, unit);
            Vector2 center = GpuNameplates.project(camera.camera, position.cpy().add(oval.x(), oval.y(), 0));
            if (center == null) { return; }
            float pixels = hexPixels / BoardGeometry.width();
            float across = 2 * oval.halfWidth() * pixels;
            float up = 2 * oval.halfHeight() * pixels;
            center.scl(stage);
            rects.put(id, new Rectangle(center.x - across / 2, center.y - up / 2, across, up));
        } else {
            float width = hexPixels * UNIT_RECT_WIDTH;
            rects.put(id, new Rectangle(Math.min(ground.x, head.x) - width / 2, Math.min(ground.y, head.y),
                  Math.abs(head.x - ground.x) + width, Math.abs(head.y - ground.y)));
        }
    }

    /** Finish the unit maps once. Hover, playback and fire orders may change independently of the poses. */
    GpuHud.HudView view(boolean busy, Coords hovered, int hoveredUnit, GpuFireOrders.Snapshot fire) {
        if (shown != null && orders == fire && shown.playbackBusy() == busy
              && shown.hoveredUnit() == hoveredUnit && Objects.equals(shown.hovered(), hovered)) {
            return shown;
        }
        var targets = shown != null && orders == fire ? shown.targetHeads() : targets(fire);
        shown = new GpuHud.HudView(camera.tactical(), busy, rects, heads, positions, hovered, hoveredUnit, targets);
        rects = shown.unitRects();
        heads = shown.unitHeads();
        positions = shown.unitPositions();
        orders = fire;
        return shown;
    }

    /** Non-unit fire targets hang from their hex centre on the plane of the hex annotations. */
    private Map<TargetKey, Vector2> targets(GpuFireOrders.Snapshot fire) {
        if (scene == null) { return Map.of(); }
        Map<TargetKey, Vector2> targets = new HashMap<>();
        fire.hexes().forEach((target, hex) -> {
            if (scene.tile(hex) == null) { return; }
            Vector2 head = GpuNameplates.project(camera.camera, new Vector3(BoardGeometry.centerX(hex),
                  BoardGeometry.centerY(hex), BoardTacticalGeometry.floatingZ(scene, hex)));
            if (head != null) { targets.put(target, head.scl(stage)); }
        });
        return targets;
    }
}
