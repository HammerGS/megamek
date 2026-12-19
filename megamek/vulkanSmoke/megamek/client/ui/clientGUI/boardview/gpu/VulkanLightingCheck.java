/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;

import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;

/** A bare board with separated light pools. Only change the observer between frames, without rebuilding terrain. */
final class VulkanLightingCheck {
    private static final Coords CRUST = new Coords(1, 4);
    private static final Coords FIRE = new Coords(6, 4);
    private static final Coords WATER = new Coords(6, 3);
    private static final Coords ICE = new Coords(6, 5);
    private static final BoardFieldOfView.Hex BLOCKED = new BoardFieldOfView.Hex(BoardFieldOfView.Visibility.BLOCKED, 0);
    private static final BoardFieldOfView.Hex SENSOR = new BoardFieldOfView.Hex(BoardFieldOfView.Visibility.SENSOR, 0);

    private VulkanLightingCheck() { }

    static BoardScene field() {
        var board = Board.createEmptyBoard(9, 9);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) { board.setHex(x, y, new Hex(0, "pavement:1", "")); }
        }
        board.setHex(CRUST, new Hex(0, "magma:1", ""));
        board.setHex(FIRE, new Hex(0, "pavement:1;fire:1", ""));
        board.setHex(WATER, new Hex(0, "water:4", ""));
        board.setHex(ICE, new Hex(0, "water:2;ice:1", ""));
        return GpuEditorTerrainPreviews.scene(board);
    }

    static void verify(VulkanBoardSession view, VulkanBuffer readback) {
        var board = view.board();
        var scene = board.scene();
        var effects = board.combat(null);
        var switches = board.switches();
        board.atmosphere(new BoardAtmosphere.Settings(0, 0, 0, 2, 0, 0));
        try {
            // No presentation mask or smoke is drawn here. Measure only spill on the neighbouring surfaces.
            board.switches(switches.with(BoardSwitch.DETAILED_SKY, 1));
            var all = sample(view, readback);
            var clear = sample(view, readback, scene, BLOCKED, SENSOR);
            var fire = sample(view, readback, scene, SENSOR, BoardFieldOfView.Hex.VISIBLE);
            var crust = sample(view, readback, scene, BoardFieldOfView.Hex.VISIBLE, BLOCKED);
            int firelight = visible(clear, fire, scene, FIRE);
            int glow = visible(clear, crust, scene, CRUST);
            int lake = changed(clear, fire, scene, WATER);
            if (lake < 100) { throw new AssertionError("Missing local light on deep water: " + lake); }
            if (firelight < 100 || glow < 100 || !board.units(scene, new UnitPlayback())
                  || !Arrays.equals(all, sample(view, readback))) {
                throw new AssertionError("Local light visibility or restoration: fire " + firelight + ", crust " + glow);
            }
            System.out.printf("Verified fire and crust spill on %d and %d adjacent pixels, %d on water, LOS and restoration%n",
                  firelight, glow, lake);
            // A lit bed can be seen through thin ice at any quality. Only High adds local light to the sheet.
            board.switches(switches.with(BoardSwitch.DETAILED_SKY, 0));
            var low = sample(view, readback);
            var dark = sample(view, readback, scene, BLOCKED, SENSOR);
            int ice = changed(all, low, scene, ICE);
            if (ice < 100 || changed(clear, dark, scene, ICE) != 0) {
                throw new AssertionError("Unexpected local illumination of the ice sheet: " + ice);
            }
            System.out.printf("Verified %d ice pixels lit only at high quality%n", ice);
        } finally {
            board.switches(switches);
            board.units(scene, new UnitPlayback());
            board.combat(effects);
        }
    }

    private static int changed(int[] first, int[] second, BoardScene scene, Coords at) {
        int id = VulkanScene.id(scene, at);
        int count = first.length / 3;
        int changed = 0;
        for (int p = 0; p < count; p++) {
            if (first[count + p] == id && first[p] != second[p]) { changed++; }
        }
        return changed;
    }

    private static int visible(int[] clear, int[] lit, BoardScene scene, Coords source) {
        int count = clear.length / 3;
        if (!Arrays.equals(clear, count, clear.length, lit, count, lit.length)) {
            throw new AssertionError("A light changed geometry or picking");
        }
        int warm = 0;
        for (int p = 0; p < count; p++) {
            int id = clear[p + count];
            if (id == 0 || id > scene.tiles().size() || (lit[p] & 255) <= (clear[p] & 255)) { continue; }
            int distance = scene.tiles().get(id - 1).coords().distance(source);
            if (distance == 1) { warm++; }
            if (distance > 3) { throw new AssertionError("Spill from a hidden hex at " + id); }
        }
        return warm;
    }

    private static int[] sample(VulkanBoardSession view, VulkanBuffer readback, BoardScene s,
          BoardFieldOfView.Hex crust, BoardFieldOfView.Hex fire) {
        var cells = new BoardFieldOfView.Hex[s.tiles().size()];
        Arrays.fill(cells, BoardFieldOfView.Hex.VISIBLE);
        cells[VulkanScene.id(s, CRUST) - 1] = crust;
        cells[VulkanScene.id(s, FIRE) - 1] = fire;
        var mask = new BoardFieldOfView(s.width(), s.height(), List.of(cells), 0, 0, true, false, false);
        var changed = new BoardScene(s.boardId(), s.width(), s.height(), s.tiles(), s.units(), s.plannedPath(),
              s.selectedId(), s.phase(), s.commands(), s.light(), s.firingLines(), s.rangeBorders(), s.markers(),
              s.tactical(), s.rangeLabels(), mask);
        if (!view.board().units(changed, new UnitPlayback())) { throw new AssertionError("Unexpected terrain rebuild"); }
        return sample(view, readback);
    }

    private static int[] sample(VulkanBoardSession view, VulkanBuffer readback) {
        var target = view.target();
        var pixels = VulkanBoardPreview.render(view.board(), target, view.commands(), readback, 0);
        var data = new int[3 * target.width() * target.height()];
        pixels.order(ByteOrder.nativeOrder()).asIntBuffer().get(data);
        return data;
    }
}
