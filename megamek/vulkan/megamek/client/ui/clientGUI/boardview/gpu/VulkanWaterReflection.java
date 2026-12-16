/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Rectangle;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanTarget;

/**
 * A small, wider view of the opaque scene for reflected rays that leave the display.
 * The water projects into the original capture, so pans within its margin need no extra draws.
 */
final class VulkanWaterReflection implements AutoCloseable {
    private static final float HEIGHT_SCALE = 2.4f;
    private final BoundingBox landscape;
    private final Rectangle pixels = new Rectangle();
    private final BoardProjectionCamera crop = new BoardProjectionCamera();
    private final Vector3 center = new Vector3();
    private int poses;
    private BoardAtmosphere.Settings weather;
    final VulkanCamera view = new VulkanCamera();
    VulkanTarget target;

    VulkanWaterReflection(VulkanScene.Revision revision) {
        landscape = new BoundingBox(revision.box());
        for (var roof : revision.roofs().values()) { landscape.ext(roof); }
        for (var group : revision.groups()) {
            if (group.box.isValid()) { landscape.ext(group.box); }
        }
    }

    private boolean framed(BoardProjectionCamera camera, VulkanCamera frame, VulkanTarget scene, BoundingBox bounds) {
        // Leave the overlap used to blend between views at the screen edge.
        frame.project(camera, bounds, scene.width(), scene.height(), 36, pixels);
        return pixels.x > 0 && pixels.y > 0 && pixels.x + pixels.width < scene.width()
              && pixels.y + pixels.height < scene.height();
    }

    boolean update(VkCommandBuffer cmd, VulkanTarget scene, BoardCamera board, VulkanCamera frame,
          BoardAtmosphere.Settings settings, VulkanUnits units, VulkanMaterials materials) {
        var camera = board.camera;
        var casters = units.visibleCasters();
        float top = landscape.max.z;
        if (casters != null) { top = Math.max(top, casters.max.z); }
        top += BoardRelief.metres(1);

        // A unit moving entirely inside the main image needs no second draw or cache invalidation.
        boolean outside = casters != null && !framed(camera, frame, scene, casters);
        if (!outside && framed(camera, frame, scene, landscape)) {
            materials.waterReflection(null, null, top);
            return false;
        }

        int revision = outside ? units.poseRevision() : -1;
        var focus = board.firstPerson() ? camera.position : board.focus;
        float span = camera.viewportHeight * camera.zoom;
        if (target != null && poses == revision && weather == settings && crop.perspective == camera.perspective
              && (!camera.perspective || crop.fieldOfView == camera.fieldOfView)
              && Math.abs(crop.viewportHeight - span) < .18f * span
              && Math.abs(crop.viewportWidth - camera.viewportWidth * camera.zoom) < .18f * span
              && center.dst2(focus) < .025f * span * span
              && crop.direction.dot(camera.direction) > .998f && crop.up.dot(camera.up) > .998f) {
            materials.waterReflection(target, view.camera, top);
            return false;
        }
        if (target == null) {
            target = scene.scaled(512, 384);
        } else {
            // Wait for the previous water draw, including an earlier submission on this queue.
            try (var stack = MemoryStack.stackPush()) { target.filterLayout(stack, cmd, false); }
        }
        poses = revision;
        weather = settings;
        crop.perspective = camera.perspective;
        crop.fieldOfView = camera.fieldOfView;
        center.set(focus);
        crop.direction.set(camera.direction);
        crop.up.set(camera.up);
        crop.viewportWidth = camera.viewportWidth * camera.zoom;
        crop.viewportHeight = span;

        // Keep the eye and depth projection. Allocate most of the extra area above the top edge,
        // where a reflected ray normally exits. Side margins catch waves and oblique views.
        float[] matrix = crop.combined.set(camera.combined).val;
        for (int col = 0; col < 16; col += 4) {
            matrix[col] /= 1.7f;
            matrix[col + 1] = (matrix[col + 1] - matrix[col + 3]) / HEIGHT_SCALE;
        }
        if (!camera.perspective) {
            // Keep static silhouettes on the same texel grid across translation-only recaptures.
            matrix[12] = Math.round(matrix[12] * target.width() * .5f) * (2f / target.width());
            matrix[13] = Math.round(matrix[13] * target.height() * .5f) * (2f / target.height());
        }
        crop.invProjectionView.set(crop.combined).inv();
        BoardProjectionCamera.updateFrustum(crop);
        GpuIndirectInstances.sidePlanes(crop, view.planes);
        System.arraycopy(frame.camera, 0, view.camera, 0, view.camera.length);
        for (int col = 0; col < 16; col += 4) {
            view.camera[col] = matrix[col];
            view.camera[col + 1] = matrix[col + 1];
        }
        materials.waterReflection(target, view.camera, top);
        return true;
    }

    boolean drawsUnits() { return poses != -1; }

    float minimumRadius() {
        return crop.perspective ? 0 : .5f * crop.viewportHeight * HEIGHT_SCALE / target.height();
    }

    void finish(VkCommandBuffer cmd) {
        target.end(cmd);
        try (var stack = MemoryStack.stackPush()) { target.filterLayout(stack, cmd, true); }
    }

    @Override
    public void close() {
        if (target != null) { target.close(); }
    }
}
