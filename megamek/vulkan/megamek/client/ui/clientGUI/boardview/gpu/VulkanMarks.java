/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.IdentityHashMap;
import java.util.Map;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;

/** The window owns the batch. Only the current presentation supplies its poses and target information. */
final class VulkanMarks implements GpuBoardMarks.Triangle {
    private final VulkanShapes bands;
    private final VulkanDeployment deployment;
    private final GpuBoardMarks marks = new GpuBoardMarks();
    private final Map<BoardScene.Unit, UnitFootprint.Pose> footprints = new IdentityHashMap<>();
    private long drawn = -1;
    private boolean tactical;
    private Color last;
    private float red, green, blue;

    VulkanMarks(VulkanShapes bands, VulkanScene.Picking ground) {
        this.bands = bands;
        deployment = new VulkanDeployment(ground);
    }

    void update(BoardSource.Frame presented, GpuHudState hud, int hovered, BoardScene current) {
        deployment.update(bands, current);
        // Tokens use world rings in both views until tactical units have their own bases.
        marks.update(presented, hud, false, hovered);
    }

    void clearPoses() {
        footprints.clear();
        drawn = -1;
    }

    void pose(BoardScene.Unit unit, UnitPlacement travel, Vector2 shift) {
        var pose = new UnitFootprint.Pose(travel.placement(), travel.position(), travel.facing());
        if (shift != null) { pose.position().sub(shift.x, shift.y, 0); }
        footprints.put(unit, pose);
    }

    /** Camera motion and spinning sensor icons leave the positions of the rings unchanged. */
    int draw(VkCommandBuffer cmd, VulkanTarget target, float[] view, boolean top) {
        int calls = deployment.draw(cmd, target, view, top);
        if (marks.empty()) { return calls; }
        if (drawn != marks.revision() || top != tactical) {
            bands.clear();
            last = null;
            if (!top) { marks.draw(true, footprints::get, this); }
            bands.endHidden();
            marks.draw(false, footprints::get, this);
            drawn = marks.revision();
            tactical = top;
        }
        return calls + bands.draw(cmd, target, view);
    }

    @Override
    public void triangle(Vector3 a, Vector3 b, Vector3 c, Color color, float opacity) {
        if (last != color) {
            red = GpuColor.linear(color.r);
            green = GpuColor.linear(color.g);
            blue = GpuColor.linear(color.b);
            last = color;
        }
        bands.triangle(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, red, green, blue, opacity);
    }
}
