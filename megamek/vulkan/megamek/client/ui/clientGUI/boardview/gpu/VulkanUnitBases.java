/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.scenes.scene2d.ui.Skin;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanShapes;

/**
 * The Tactical View's unit bases and badges in Vulkan, from {@link GpuUnitBases}: the same specs, ovals, geometry and
 * placements. As OpenGL draws them, the bases lie under the units, which cover them, and the badges over everything
 * on the board: here the bases are world triangles on the ground and the badges are projected into the HUD's batch,
 * with the skin's own textures, before its labels and panels.
 */
final class VulkanUnitBases {
    private final GpuUnitBases bases;
    private final VulkanShapes ground;
    private final Color colour = new Color();
    private final Vector3 corner = new Vector3();
    private final float[] triangle = new float[21];
    private final float[] quad = new float[20];

    VulkanUnitBases(Skin skin, VulkanShapes ground) {
        this.bases = GpuUnitBases.geometryOnly(skin);
        this.ground = ground;
        ground.clear();
    }

    /** Keep the status and casualty badges tied to the pose which was actually drawn. */
    void update(BoardScene scene, GpuBattleStatus.Snapshot status, Map<BoardScene.Unit, UnitFootprint.Pose> poses,
          int actor, int focus, int hoveredUnit, Coords hovered, BoardCamera camera, float seconds, boolean statusBadges,
          List<MeepleCasualties.Casualty> casualties) {
        bases.update(scene, status, poses, actor, focus, hoveredUnit, hovered,
              UnitScreenScale.hexPixels(camera.camera.zoom, 1), seconds, statusBadges, casualties);
        ground.clear();
        for (var placed : bases.placed()) {
            if (placed.visible(camera.camera)) { emit(placed, placed.base(), null, camera.camera); }
        }
    }

    /** The bases' triangles, drawn under the units in the marks' pass. */
    VulkanShapes ground() {
        return ground;
    }

    /** The badges and crosses over the board, in the HUD's pixel batch ({@code camera}'s viewport, y up). */
    void drawBadges(Batch batch, Camera camera) {
        for (var placed : bases.placed()) {
            if (placed.visible(camera)) { emit(placed, placed.badges(), batch, camera); }
        }
    }

    /**
     * Places one geometry as OpenGL's model instance does: scaled from apothems, each group turned about its unit and
     * moved to the pose; the parts' colours carry their opacities. Into the world triangles without a batch, else
     * projected into it.
     */
    private void emit(GpuUnitBases.Shown placed, GpuUnitBases.Geometry geometry, Batch batch, Camera camera) {
        float apothem = BoardGeometry.height() / 2;
        Vector3 at = placed.position();
        int lastRgb = -1;
        float red = 0, green = 0, blue = 0;
        for (var group : geometry.groups()) {
            float turn = placed.turn(group.id());
            float cos = MathUtils.cosDeg(turn), sin = MathUtils.sinDeg(turn);
            for (var part : group.parts()) {
                float alpha = placed.alpha(part.material()) * placed.opacity();
                if (alpha <= 0) { continue; }
                float[] vertices = part.vertices();
                short[] indices = part.indices();
                for (int index = 0; index < indices.length; index += 3) {
                    for (int k = 0; k < 3; k++) {
                        int v = indices[index + k] * GpuUnitBases.VERTEX;
                        float x = vertices[v], y = vertices[v + 1];
                        corner.set(at.x + apothem * (x * cos - y * sin), at.y + apothem * (x * sin + y * cos), at.z);
                        Color.abgr8888ToColor(colour, vertices[v + 2]);
                        if (batch == null) {
                            int t = k * 7;
                            triangle[t] = corner.x;
                            triangle[t + 1] = corner.y;
                            triangle[t + 2] = corner.z;
                            // A band shares one RGB even where its alpha changes across the glow.
                            int rgb = Float.floatToRawIntBits(vertices[v + 2]) & 0xFFFFFF;
                            if (rgb != lastRgb) {
                                lastRgb = rgb;
                                red = GpuColor.linear(colour.r);
                                green = GpuColor.linear(colour.g);
                                blue = GpuColor.linear(colour.b);
                            }
                            triangle[t + 3] = red;
                            triangle[t + 4] = green;
                            triangle[t + 5] = blue;
                            triangle[t + 6] = colour.a * alpha;
                        } else {
                            camera.project(corner, 0, 0, camera.viewportWidth, camera.viewportHeight);
                            int q = k * 5;
                            quad[q] = corner.x;
                            quad[q + 1] = corner.y;
                            quad[q + 2] = Color.toFloatBits(colour.r, colour.g, colour.b, colour.a * alpha);
                            quad[q + 3] = vertices[v + 3];
                            quad[q + 4] = vertices[v + 4];
                        }
                    }
                    if (batch == null) {
                        ground.shaded(triangle, 0);
                    } else {
                        // The batch draws quads: the triangle's last corner twice.
                        System.arraycopy(quad, 10, quad, 15, 5);
                        batch.draw(part.texture(), quad, 0, 20);
                    }
                }
            }
        }
    }
}
