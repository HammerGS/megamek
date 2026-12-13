/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.clientGUI.boardview.BoardRangeBorder;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;

/** Retained deployment geometry for one installed board. The client has already decided which hexes to mark. */
final class VulkanDeployment {
    private final VulkanScene.Picking ground;
    private final float[] biased = new float[16];
    private List<BoardTactical.Fill> captured = List.of();
    private Map<Coords, BoardTactical.Fill> zone = Map.of();
    private VulkanShapes batch;
    private int tintStart, tintEnd;
    private int previous;
    private float red, green, blue;

    VulkanDeployment(VulkanScene.Picking ground) {
        this.ground = ground;
    }

    void update(VulkanShapes owner, BoardScene scene) {
        List<BoardTactical.Fill> fills = scene == null ? List.of() : scene.tactical().fills();
        if (fills == captured) { return; }
        captured = fills;
        // Ruler and targeting updates can replace the tactical snapshot without changing a single legal hex.
        var next = fills.isEmpty() ? Map.<Coords, BoardTactical.Fill>of() : BoardDeploymentGeometry.zoneFills(scene);
        if (zone.equals(next)) { return; }
        zone = next;
        if (zone.isEmpty()) {
            batch.clear();
            return;
        }
        batch = owner.retainedTriangles();
        batch.clear();
        var perimeter = BoardDeploymentGeometry.perimeter(scene, zone);
        var walls = BoardRangeBorder.join(BoardDeploymentGeometry.walls(scene, perimeter));
        var clipper = new BoardTacticalGeometry.Clipper();
        var surfaces = ground.surfaces();

        // Place the common tint between the two perimeter styles. Both projections use a single contiguous
        // draw from the same upload, including when the view switches while a deployment remains active.
        for (int i = 0; i < perimeter.size(); i++) {
            BoardTacticalGeometry.drape(scene, perimeter.get(i), i, this::triangle, surfaces::get, clipper);
        }
        for (var wall : walls) {
            BoardTacticalGeometry.wall(scene, wall, true, ignored -> { },
                  (edge, ribbon) -> triangle(ribbon), surfaces::get, clipper);
        }
        tintStart = batch.triangleCount();
        zone.forEach((coords, fill) -> tint(coords, fill.argb()));
        tintEnd = batch.triangleCount();
        for (var wall : walls) {
            BoardTacticalGeometry.wall(scene, wall, false, this::triangle,
                  (edge, ribbon) -> triangle(ribbon), surfaces::get, clipper);
        }
    }

    /** Whole-hex ownership includes cliff faces outside the hex footprint and the installed bridge deck. */
    private void tint(Coords coords, int argb) {
        var surface = ground.surfaces().get(coords);
        float alpha = (argb >>> 24) / 255f * GpuHexMasks.DEPLOYMENT_TINT_ALPHA;
        for (var faces : List.of(surface.faces(), surface.water(), surface.walls())) {
            for (var face : faces) { triangle(face.a(), face.b(), face.c(), argb, alpha); }
        }
        var bridge = ground.bridges().get(coords);
        if (bridge != null) {
            for (var face : bridge.facets()) { triangle(face.a(), face.b(), face.c(), argb, alpha); }
        }
    }

    private void triangle(BoardTacticalGeometry.Triangle face) {
        triangle(face.a(), face.b(), face.c(), face.argb(), (face.argb() >>> 24) / 255f);
    }

    private void triangle(Vector3 a, Vector3 b, Vector3 c, int argb, float alpha) {
        if (argb != previous) {
            previous = argb;
            red = GpuColor.linear((argb >>> 16 & 255) / 255f);
            green = GpuColor.linear((argb >>> 8 & 255) / 255f);
            blue = GpuColor.linear((argb & 255) / 255f);
        }
        batch.triangle(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, red, green, blue, alpha);
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, float[] view, boolean tactical) {
        if (zone.isEmpty()) { return 0; }
        // Reversed depth maps the shared coplanar range to [1 - far, 1]. Keep XY and the board depth untouched.
        System.arraycopy(view, 0, biased, 0, 16);
        float far = GpuTactical.COPLANAR_DEPTH_FAR;
        for (int i = 2; i < 16; i += 4) { biased[i] = view[i] * far + view[i + 1] * (1 - far); }
        int start = tactical ? 0 : tintStart;
        int end = tactical ? tintEnd : batch.triangleCount();
        return batch.drawRange(cmd, target, biased, start, end - start);
    }
}
