/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Rectangle;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.collision.BoundingBox;

/** Disjoint padded source rectangles for one water and ice overlay. Reused across frames. */
final class VulkanWaterRegions {
    final Rectangle bounds = new Rectangle();
    final Rectangle[] copies = new Rectangle[16];
    private final Rectangle projected = new Rectangle();
    int count;

    VulkanWaterRegions() {
        for (int i = 0; i < copies.length; i++) { copies[i] = new Rectangle(); }
    }

    void reset() {
        count = 0;
        bounds.setBounds(0, 0, 0, 0);
    }

    boolean include(BoundingBox[] boxes, VulkanCamera camera, Camera view, int width, int height, int radius) {
        boolean visible = false;
        for (var box : boxes) {
            if (!view.frustum.boundsInFrustum(box)) { continue; }
            camera.project(view, box, width, height, radius, projected);
            if (projected.isEmpty()) { continue; }
            visible = true;
            add(projected);
            if (count == 1 && bounds.width == width && bounds.height == height) { break; }
        }
        return visible;
    }

    private void add(Rectangle area) {
        if (count == 0) { bounds.setBounds(area); }
        else { bounds.add(area); }
        // Overlapping copy destinations are invalid. A growing union can also reach an earlier rectangle.
        for (int i = 0; i < count;) {
            if (copies[i].contains(area)) { return; }
            if (!copies[i].intersects(area)) {
                i++;
                continue;
            }
            area.add(copies[i]);
            copies[i].setBounds(copies[--count]);
            i = 0;
        }
        // Bound the transfer list even on maps with hundreds of isolated ponds.
        if (count == copies.length) {
            copies[0].setBounds(bounds);
            count = 1;
        } else {
            copies[count++].setBounds(area);
        }
    }

    int pixels() {
        int total = 0;
        for (int i = 0; i < count; i++) { total += copies[i].width * copies[i].height; }
        return total;
    }
}
