/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Check the rendered air column against the visible lake surface, independently of riverbed depth. */
final class VulkanWeatherCheck {
    private static final Coords CENTER = new Coords(4, 4);
    private static final int WIDTH = 640;
    private static final int HEIGHT = 480;
    private static final int COUNT = WIDTH * HEIGHT;

    private VulkanWeatherCheck() { }

    static void verify(String device) throws IOException {
        var lakes = List.of(reservoir(16), reservoir(20)).iterator();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var lake = lakes.next();
            camera.setIsometric(false);
            camera.fit(lake);
            camera.center(BoardGeometry.center(CENTER, 12));
            return new VulkanScene.Load(lake, camera, BoardAtmosphere.DEFAULTS).build();
        }, false, false, null, view -> {
            try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                var clear = frame(view, readback, BoardAtmosphere.DEFAULTS, 0);
                var inverse = new Matrix4();
                VulkanCamera.pixelToWorld(inverse, view.board().projection(), WIDTH, HEIGHT);
                float depth = Float.intBitsToFloat(clear[2 * COUNT + COUNT / 2 + WIDTH / 2]);
                float z = new Vector3(WIDTH / 2f + .5f, HEIGHT / 2f + .5f, depth).prj(inverse).z;
                float water = BoardGeometry.waterZ(view.board().scene().tile(CENTER));
                if (Math.abs(z - water) > 1 || !Float.isFinite(z)) {
                    throw new AssertionError("Expected surface at " + water + ", found " + z);
                }
                for (boolean sand : new boolean[] { true, false }) {
                    String name = sand ? "Sand" : "Fog";
                    var effects = new BoardAtmosphere.Effects(0, 0, 0, sand ? 1 : 0, 0, 0, 0);
                    int[] low = null;
                    for (int height : new int[] { 1, 2, 8 }) {
                        var settings = new BoardAtmosphere.Settings(13, 0, sand ? 0 : 1, height, 0, 0, effects);
                        var pixels = frame(view, readback, settings, 0);
                        checkGeometry(clear, pixels);
                        if (height == 1) {
                            low = pixels;
                        } else if (changed(low, pixels) != (height == 8)) {
                            throw new AssertionError(name + " crossed waterline incorrectly at height " + height);
                        }
                    }
                }
                for (int kind = 0; kind < 3; kind++) {
                    var effects = new BoardAtmosphere.Effects(kind == 0 ? 1 : 0, kind == 1 ? 1 : 0,
                          kind == 2 ? 1 : 0, 0, 0, .5f, 45);
                    var weather = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, effects);
                    var first = frame(view, readback, weather, 0);
                    var later = frame(view, readback, weather, .2f);
                    checkGeometry(clear, first);
                    checkGeometry(clear, later);
                    if (Arrays.equals(first, later)) { throw new AssertionError("Missing precipitation " + kind); }
                }
                if (!Arrays.equals(clear, frame(view, readback, BoardAtmosphere.DEFAULTS, 0))) {
                    throw new AssertionError("Clear weather did not restore scene");
                }
                System.out.printf("Verified fog, sand, precipitation and surface depth at z=%.2f%n", z);
            }
            return lakes.hasNext();
        });
    }

    private static int[] frame(VulkanBoardSession view, VulkanBuffer readback, BoardAtmosphere.Settings settings,
          float seconds) {
        view.board().atmosphere(settings);
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, seconds, 0);
        var result = new int[3 * COUNT];
        pixels.order(ByteOrder.nativeOrder()).asIntBuffer().get(result);
        return result;
    }

    private static boolean changed(int[] a, int[] b) {
        for (int y = HEIGHT / 2 - 16; y < HEIGHT / 2 + 16; y++) {
            int i = y * WIDTH + WIDTH / 2 - 16;
            if (!Arrays.equals(a, i, i + 32, b, i, i + 32)) { return true; }
        }
        return false;
    }

    private static void checkGeometry(int[] a, int[] b) {
        if (!Arrays.equals(a, COUNT, a.length, b, COUNT, b.length)) {
            throw new AssertionError("Weather changed picking or depth");
        }
    }

    private static BoardScene reservoir(int depth) {
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < 9; x++) {
            for (int y = 0; y < 9; y++) {
                var at = new Coords(x, y);
                int distance = at.distance(CENTER);
                var ground = BoardScene.Tile.Ground.plain(distance <= 3 ? 12 : 0, distance <= 2 ? depth : -1,
                      BoardScene.Surface.SAND);
                tiles.add(new BoardScene.Tile(at, ground, List.of(), BoardScene.Cover.NONE, false, false,
                      List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        return new BoardScene(0, 9, 9, tiles, List.of(), List.of(), -1, "", List.of());
    }
}
