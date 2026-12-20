/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.Function;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import jakarta.annotation.Nullable;
import megamek.client.ui.clientGUI.boardview.BoardElectronicWarfare;
import megamek.client.ui.gdx.UiTheme;
import megamek.client.ui.widgets.Color;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanCellDrape;
import org.megamek.render.vulkan.VulkanTarget;

/** Electronic warfare fields draped over terrain. Only changes to the covered hexes rebuild geometry. */
final class VulkanElectronicWarfare {
    /** The table begins with own and enemy lines, then own and enemy pulse glows. */
    private static final int[] COLOURS = { Color.rgba8888(UiTheme.MINT), Color.rgba8888(UiTheme.CORAL),
          Color.rgba8888(GpuElectronicWarfare.OWN_PULSE), Color.rgba8888(GpuElectronicWarfare.ENEMY_PULSE) };
    private final VulkanCellDrape drape;
    private final Function<Coords, BoardTacticalGeometry.Surface> surfaces;
    private final GpuElectronicWarfare.State state = new GpuElectronicWarfare.State();
    private final float[] constants = new float[VulkanCellDrape.CONSTANTS];
    private final FloatArray triangles = new FloatArray();
    private BitSet covered = new BitSet();
    private int[] table = COLOURS;
    private boolean fields, hatch;

    VulkanElectronicWarfare(VulkanCellDrape drape, Function<Coords, BoardTacticalGeometry.Surface> surfaces) {
        this.drape = drape;
        this.surfaces = surfaces;
        // The drape outlives boards: drop the previous board's fields.
        drape.geometry(triangles.items, 0);
        drape.cells(new int[0]);
    }

    /** Follow the current scene, pointer and tactical overlay settings. */
    void update(BoardScene scene, @Nullable Coords hover, int hoveredUnit, BoardSource.UiPreferences.Overlays overlays) {
        fields = overlays.ecmFields();
        hatch = overlays.ecmHatch();
        var shown = GpuElectronicWarfare.State.shown(scene);
        boolean snapshotChanged = shown != state.shown();
        if (!state.update(shown, scene.selectedId(), hover, hoveredUnit)) { return; }
        if (snapshotChanged) { carriers(scene, shown); }
        int size = COLOURS.length + shown.hexes().size();
        if (table.length != size) { table = Arrays.copyOf(COLOURS, size); }
        state.texels(table, COLOURS.length);
        drape.cells(table);
    }

    /** Only the hexes a field covers draw, each its own half of a field's edge: drape just theirs. */
    private void carriers(BoardScene scene, BoardElectronicWarfare shown) {
        var next = new BitSet();
        for (int i = 0; i < shown.hexes().size(); i++) {
            if ((shown.hexes().get(i) & 63) != 0) { next.set(i); }
        }
        if (next.equals(covered)) { return; }
        covered = next;
        triangles.clear();
        for (int i = covered.nextSetBit(0); i >= 0; i = covered.nextSetBit(i + 1)) {
            int x = i / shown.height(), y = i % shown.height();
            carriers(scene, x, y);
        }
        drape.geometry(triangles.items, triangles.size);
    }

    /** Gather nearby tops and slopes reaching the hex's bounds. The shader clips them at the hex edge. */
    private void carriers(BoardScene scene, int x, int y) {
        float left = x * BoardGeometry.TILE_WIDTH * .75f;
        float top = (y + (x & 1) * .5f) * BoardGeometry.TILE_HEIGHT;
        float right = left + BoardGeometry.TILE_WIDTH, bottom = top + BoardGeometry.TILE_HEIGHT;
        int firstX = Math.max(0, (int) Math.floor(left / (BoardGeometry.TILE_WIDTH * .75f)) - 1);
        int lastX = Math.min(scene.width() - 1, (int) Math.floor(right / (BoardGeometry.TILE_WIDTH * .75f)));
        int firstY = Math.max(0, (int) Math.floor(top / BoardGeometry.TILE_HEIGHT) - 1);
        int lastY = Math.min(scene.height() - 1, (int) Math.floor(bottom / BoardGeometry.TILE_HEIGHT));
        float minX = left * BoardGeometry.hexScale(), maxX = right * BoardGeometry.hexScale();
        float minY = -bottom * BoardGeometry.hexScale(), maxY = -top * BoardGeometry.hexScale();
        for (int cx = firstX; cx <= lastX; cx++) {
            for (int cy = firstY; cy <= lastY; cy++) {
                var surface = surfaces.apply(new Coords(cx, cy));
                faces(surface.top(), x, y, minX, minY, maxX, maxY);
                faces(surface.slopes(), x, y, minX, minY, maxX, maxY);
            }
        }
    }

    private void faces(List<BoardSurface.Face> faces, int x, int y, float minX, float minY, float maxX, float maxY) {
        for (var face : faces) {
            if (!intersects(face, minX, minY, maxX, maxY)) { continue; }
            vertex(face.a(), x, y);
            vertex(face.b(), x, y);
            vertex(face.c(), x, y);
        }
    }

    private static boolean intersects(BoardSurface.Face face, float minX, float minY, float maxX, float maxY) {
        float area = (face.b().x - face.a().x) * (face.c().y - face.a().y)
              - (face.b().y - face.a().y) * (face.c().x - face.a().x);
        if (Math.abs(area) < .00001f) { return false; }
        return Math.max(face.a().x, Math.max(face.b().x, face.c().x)) >= minX
              && Math.min(face.a().x, Math.min(face.b().x, face.c().x)) <= maxX
              && Math.max(face.a().y, Math.max(face.b().y, face.c().y)) >= minY
              && Math.min(face.a().y, Math.min(face.b().y, face.c().y)) <= maxY;
    }

    private void vertex(Vector3 point, int x, int y) {
        triangles.add(point.x, point.y, point.z);
        triangles.add(x, y);
    }

    /** Advances the open field's pulse on the board's clock. */
    void advance(float seconds) {
        state.advance(seconds);
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera, boolean tactical) {
        if (drape.triangleCount() == 0) { return 0; }
        var shown = state.shown();
        VulkanTactical.coplanar(camera.camera, constants);
        constants[16] = shown.width();
        constants[17] = shown.height();
        constants[18] = BoardGeometry.TILE_WIDTH;
        constants[19] = BoardGeometry.TILE_HEIGHT;
        constants[20] = state.centreX();
        constants[21] = state.centreY();
        constants[22] = state.border();
        constants[23] = state.pulseTime();
        constants[24] = GpuElectronicWarfare.pulseDuration;
        constants[25] = shown.strength() / 128f;
        constants[26] = BoardGeometry.hexScale();
        constants[27] = GpuElectronicWarfare.pulseIntensity;
        int flags = (tactical ? 1 : 0) | (fields ? 2 : 0) | (hatch ? 4 : 0) | state.openKinds() << 4
              | (state.ownPulse() ? 256 : 0);
        constants[28] = Float.intBitsToFloat(flags);
        return drape.draw(cmd, target, constants, 1);
    }
}
