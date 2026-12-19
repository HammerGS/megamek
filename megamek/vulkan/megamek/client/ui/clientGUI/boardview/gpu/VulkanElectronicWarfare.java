/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.BitSet;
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

/**
 * The board's E(C)CM in Vulkan: {@link GpuElectronicWarfare}'s state and shaders (VulkanShaders bakes them), draped
 * over the same terrain carriers ({@link GpuHexSurface#carriers}) of every hex a field covers. The window's drape
 * draws it; this board's marks own its triangles, rebuilt only when the covered hexes change.
 */
final class VulkanElectronicWarfare {
    /** The table's head, as GpuElectronicWarfare's uniforms: own and enemy lines, then own and enemy pulse glows. */
    private static final int[] COLOURS = { Color.rgba8888(UiTheme.MINT), Color.rgba8888(UiTheme.CORAL),
          Color.rgba8888(GpuElectronicWarfare.OWN_PULSE), Color.rgba8888(GpuElectronicWarfare.ENEMY_PULSE) };
    private final VulkanCellDrape drape;
    private final Function<Coords, BoardTacticalGeometry.Surface> surfaces;
    private final GpuElectronicWarfare.State state = new GpuElectronicWarfare.State();
    private final float[] constants = new float[VulkanCellDrape.CONSTANTS];
    private final FloatArray triangles = new FloatArray();
    private BitSet covered = new BitSet();
    private boolean fields, hatch;

    VulkanElectronicWarfare(VulkanCellDrape drape, Function<Coords, BoardTacticalGeometry.Surface> surfaces) {
        this.drape = drape;
        this.surfaces = surfaces;
        // The drape outlives boards: drop the previous board's fields.
        drape.geometry(triangles.items, 0);
        drape.cells(new int[0]);
    }

    /** As GpuTactical#update and #render: the scene's snapshot, the pointer and the Overlays' Fields and Jamming. */
    void update(BoardScene scene, @Nullable Coords hover, int hoveredUnit, BoardSource.UiPreferences.Overlays overlays) {
        fields = overlays.ecmFields();
        hatch = overlays.ecmHatch();
        var shown = GpuElectronicWarfare.State.shown(scene);
        boolean snapshotChanged = shown != state.shown();
        if (!state.update(shown, scene.selectedId(), hover, hoveredUnit)) { return; }
        if (snapshotChanged) { carriers(scene, shown); }
        int[] texels = state.texels();
        int[] table = Arrays.copyOf(COLOURS, COLOURS.length + texels.length);
        System.arraycopy(texels, 0, table, COLOURS.length, texels.length);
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
            GpuHexSurface.carriers(scene, x, y, surfaces, face -> {
                vertex(face.a(), x, y);
                vertex(face.b(), x, y);
                vertex(face.c(), x, y);
            });
        }
        drape.geometry(triangles.items, triangles.size);
    }

    private void vertex(Vector3 point, int x, int y) {
        triangles.add(point.x, point.y, point.z);
        triangles.add(x, y);
    }

    /** Advances the open field's pulse on the board's clock, as the OpenGL board does per frame. */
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
        // The deployment fill (bit 3) is OpenGL's lobby overlay only.
        int flags = (tactical ? 1 : 0) | (fields ? 2 : 0) | (hatch ? 4 : 0) | state.openKinds() << 4
              | (state.ownPulse() ? 256 : 0);
        constants[28] = Float.intBitsToFloat(flags);
        return drape.draw(cmd, target, constants, 1);
    }
}
