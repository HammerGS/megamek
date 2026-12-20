/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import megamek.client.ui.clientGUI.boardview.BoardRangeBorder;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanCellDrape;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;

/** Tactical commands for one installed board. The client owns the choice of visible hexes and contours. */
final class VulkanTactical {
    /** Depth-test annotations above their own hex slopes while allowing hills in front to occlude them. */
    static final float PLANE_SEE_THROUGH_LEVELS = 2;
    private static final float COPLANAR_DEPTH_FAR = 1f - .000001f;
    private static final float DEPLOYMENT_TINT_ALPHA = .18f;
    private final VulkanScene.Picking ground;
    private final VulkanShapes batch;
    private final float[] biased = new float[VulkanCellDrape.CONSTANTS];
    private final VulkanHexGrid grid;
    private final VulkanCellDrape dashes;
    private final FloatArray ribbons = new FloatArray();
    private final IntArray patterns = new IntArray();
    private final Map<BoardTactical.Outline, Integer> styles = new HashMap<>();
    private float scroll;
    private BoardTactical captured;
    private Coords restriction;
    private boolean plotting;
    private int commonStart, commonEnd, planes;
    private int previous;
    private float red, green, blue;

    VulkanTactical(VulkanShapes batch, VulkanScene.Picking ground, VulkanCellDrape dashes, VulkanCellDrape grid) {
        this.ground = ground;
        this.batch = batch;
        this.dashes = dashes;
        this.grid = new VulkanHexGrid(grid);
    }

    void advance(float elapsed) {
        // A common multiple of the deployment (5+3) and visual range (2+2) patterns.
        scroll = (scroll + BoardTacticalGeometry.OUTLINE_SCROLL_SPEED * elapsed) % 8;
    }

    void update(BoardScene scene, Coords hover, boolean planning, boolean tactical, GpuBattleStatus.Arc arc,
          boolean shading) {
        if (tactical && scene != null) { grid.update(scene, arc, shading); }
        var next = scene == null ? BoardTactical.EMPTY : scene.tactical();
        Coords highlighted = !planning && hover != null && scene != null && scene.tile(hover) != null
              && scene.tile(hover).impassable() ? hover : null;
        if (captured != null && planning == plotting && Objects.equals(restriction, highlighted)
              && (captured == next || captured.fills().equals(next.fills()) && captured.walls().equals(next.walls())
              && captured.flatWalls().equals(next.flatWalls()))) {
            captured = next;
            return;
        }
        captured = next;
        restriction = highlighted;
        plotting = planning;
        batch.clear();
        ribbons.clear();
        patterns.clear();
        styles.clear();
        commonStart = commonEnd = planes = 0;
        if (scene == null) {
            dashes.geometry(ribbons.items, 0);
            return;
        }
        var zone = BoardDeploymentGeometry.zoneFills(scene);
        var perimeter = BoardDeploymentGeometry.perimeter(scene, zone);
        var edges = new ArrayList<>(next.walls());
        edges.addAll(BoardDeploymentGeometry.walls(scene, perimeter));
        var walls = BoardRangeBorder.join(edges);
        var clipper = new BoardTacticalGeometry.Clipper();

        // Surround the shared range with the two wall styles. A camera switch changes only the draw range.
        fills(scene, next.flatWalls(), clipper, false);
        fills(scene, perimeter, clipper, false);
        walls(scene, walls, false, true, clipper);
        commonStart = batch.triangleCount();
        zone.forEach((coords, fill) -> tint(coords, fill.argb()));
        fills(scene, next.fills(), clipper, false);
        // A lying border's band is among the fills. Its outline lies on the ground in both views.
        walls(scene, walls, true, true, clipper);
        commonEnd = batch.triangleCount();
        walls(scene, walls, false, false, clipper);
        dashes.geometry(ribbons.items, ribbons.size);
        dashes.cells(patterns.toArray());

        // These markings share a flat annotation plane across each hex, including sloped ground.
        planes = batch.triangleCount();
        fills(scene, next.fills(), clipper, true);
        BoardTacticalGeometry.connectPlanes(scene, next.fills(), this::triangle);
        fills(scene, BoardImpassable.fills(scene, highlighted, planning), clipper, true);
    }

    private void walls(BoardScene scene, List<BoardTactical.Wall> list, boolean lying, boolean flat,
          BoardTacticalGeometry.Clipper clipper) {
        for (var wall : list) {
            if (wall.border().lying() != lying) { continue; }
            int style = wall.outline() == null ? -1 : styles.computeIfAbsent(wall.outline(), this::pattern);
            int key = style * 3 + (lying ? 0 : flat ? 2 : 1);
            BoardTacticalGeometry.wall(scene, wall, flat, this::triangle,
                  (edge, ribbon) -> {
                      if (style < 0) { triangle(ribbon); }
                      else {
                          dash(edge, ribbon.a(), key);
                          dash(edge, ribbon.b(), key);
                          dash(edge, ribbon.c(), key);
                      }
                  }, ground.surfaces()::get, clipper);
        }
    }

    private int pattern(BoardTactical.Outline ink) {
        var pair = ink.stroke().getDashArray();
        if (pair == null) { return -1; }
        int style = patterns.size / 3;
        patterns.add(ink.argb(), Float.floatToRawIntBits(pair[0]), Float.floatToRawIntBits(pair[0] + pair[1]));
        return style;
    }

    private void dash(BoardTactical.Wall wall, Vector3 point, int key) {
        ribbons.add(point.x, point.y, point.z);
        ribbons.add(BoardTacticalGeometry.dashCoordinate(wall, point), key);
    }

    private void fills(BoardScene scene, List<BoardTactical.Fill> list, BoardTacticalGeometry.Clipper clipper,
          boolean flat) {
        for (int i = 0; i < list.size(); i++) {
            var fill = list.get(i);
            if (BoardDeploymentGeometry.isZone(fill) || (fill.planeAnchor() != null) != flat) { continue; }
            BoardTacticalGeometry.drape(scene, fill, i, this::triangle, ground.surfaces()::get, clipper);
        }
    }

    /** Whole-hex ownership includes cliff faces outside the hex footprint and the installed bridge deck. */
    private void tint(Coords coords, int argb) {
        var surface = ground.surfaces().get(coords);
        float alpha = (argb >>> 24) / 255f * DEPLOYMENT_TINT_ALPHA;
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

    /**
     * The view in {@code biased}'s first 16 floats, with its depth moved into the shared coplanar range: reversed depth
     * maps it to [1 - far, 1], so overlays draped on the terrain win against it while scene depth stays untouched.
     */
    static void coplanar(float[] view, float[] biased) {
        System.arraycopy(view, 0, biased, 0, 16);
        float far = COPLANAR_DEPTH_FAR;
        for (int i = 2; i < 16; i += 4) { biased[i] = view[i] * far + view[i + 1] * (1 - far); }
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera, boolean tactical) {
        if (captured == null) { return 0; }
        int calls = 0;
        if (batch.triangleCount() != 0) {
            try (var pass = batch.begin(cmd, target)) { calls = draw(pass, camera, tactical); }
        }
        if (dashes.triangleCount() != 0) {
            coplanar(camera.camera, biased);
            biased[16] = scroll;
            biased[17] = Float.intBitsToFloat(tactical ? 2 : 1);
            calls += dashes.draw(cmd, target, biased, 1);
        }
        if (tactical) { calls += grid.draw(cmd, target, camera); }
        return calls;
    }

    private int draw(VulkanShapes.Pass pass, VulkanCamera camera, boolean tactical) {
        if (batch.triangleCount() == 0) { return 0; }
        coplanar(camera.camera, biased);
        int start = tactical ? 0 : commonStart;
        int end = tactical ? commonEnd : planes;
        int calls = pass.range(batch, biased, start, end - start);
        if (batch.triangleCount() > planes) {
            biased[14] += camera.annotationLift;
            calls += pass.range(batch, biased, planes, batch.triangleCount() - planes);
        }
        return calls;
    }
}
