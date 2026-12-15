/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.GdxNativesLoader;
import org.junit.jupiter.api.Test;

class GpuLavaMotionTest {
    @Test
    void aPocketSwellsBeforeItsBurstAndSettlesAfterTheBeadsLand() {
        GdxNativesLoader.load();
        var lava = new BoardLiquid(BoardLiquid.Kind.MAGMA, "", 0);
        var scene = BoardScenes.scene(at -> BoardScenes.newTile(at, 0, 0, false, 0,
              BoardScene.Surface.ROCK, List.of(), List.of(), lava, null));
        var at = BoardScenes.CENTER;
        var surface = new BoardSurface(scene, scene.tile(at));
        var motion = new GpuLavaMotion();
        motion.register(at);
        motion.seedGas(surface, new GpuWaterShader.Pools(scene, Map.of(), Map.of(at, surface), true));
        motion.install(scene, List.of());
        var camera = new OrthographicCamera(90, 90);
        camera.position.set(BoardGeometry.center(at, 0)).add(0, 0, 50);
        camera.update();
        var geysers = new GpuGeysers();
        var wind = new BoardWind.Motion().trail();
        boolean quiet = false, rising = false, burst = false, settled = false;
        for (int tick = 0; tick < 1200; tick++) {
            float seconds = tick / 30f;
            motion.update(seconds);
            var batch = geysers.collect(camera, seconds, seconds, 9.81f, wind);
            motion.spatter(geysers, camera);
            assertTrue(batch.size() <= 37);
            int index = 4 * (int) motion.pulses.first();
            if (index == 0) {
                if (batch.size() == 0) {
                    quiet = true;
                    if (burst) { settled = true; }
                }
            } else {
                float lift = motion.pulses.items[index + 4];
                if (quiet && lift > .3f && batch.size() == 0) { rising = true; }
                if (rising && lift < 0 && batch.size() > 0) {
                    assertTrue(motion.pulses.items[index + 5] > 0);
                    assertTrue(motion.pulses.items[index + 6] > 0);
                    var snapshot = motion.pulses.toArray();
                    motion.update(seconds + 10);
                    motion.update(seconds);
                    assertArrayEquals(snapshot, motion.pulses.toArray());
                    burst = true;
                }
            }
        }
        assertTrue(settled, "A dome must rise, give way to a glowing crater and then settle");
    }

    @Test
    void localPressureTracksTheStreamAndDoesNotReachTheLip() {
        var low = BoardScenes.CENTER;
        var other = low.translated(3);
        var high = low.translated(2);
        var lava = new BoardLiquid(BoardLiquid.Kind.MAGMA, "", 0);
        var scene = BoardScenes.scene(at -> BoardScenes.newTile(at, at.equals(high) ? 4 : 0, 0, false, 0,
              BoardScene.Surface.ROCK, List.of(), List.of(), lava, null));
        var p = BoardGeometry.center(low, 0).lerp(BoardGeometry.center(other, 0), .5f);
        p.lerp(BoardGeometry.center(high, 0), .30f);
        p.z = BoardGeometry.waterZ(scene.tile(low));
        var edge = new GpuWaterfall.Landing[] {
              new GpuWaterfall.Landing(p.cpy().sub(BoardRelief.metres(1), 0, 0), -.25f, 2, .32f),
              new GpuWaterfall.Landing(p.cpy().add(BoardRelief.metres(1), 0, 0), 0, 2, .32f)
        };
        var vent = new GpuGeysers.Emitter(p, 1, 0, false, true,
              p.cpy().add(0, -3, 4 * BoardGeometry.level()), edge);
        var motion = new GpuLavaMotion();
        int left = motion.register(low);
        int right = motion.register(other);
        int above = motion.register(high);
        motion.install(scene, List.of(vent));
        boolean loaded = false, empty = false, decaying = false;
        var hit = new Vector3();
        for (int tick = 0; tick < 400; tick++) {
            float seconds = tick / 30f;
            float load = GpuWaterfall.Landing.sample(edge, .5f, seconds, hit);
            motion.update(seconds);
            float[] data = motion.pulses.items;
            assertEquals(0, data[above]);
            int a = 4 * (int) data[left];
            int b = 4 * (int) data[right];
            if (a == 0) {
                assertTrue(load < .002f);
                assertEquals(0, b);
                empty = true;
                continue;
            }
            assertTrue(b > 0);
            for (int i = 0; i < 8; i++) { assertEquals(data[a + i], data[b + i]); }
            assertEquals(hit.x, data[a]);
            assertEquals(hit.y, data[a + 1]);
            assertTrue(data[a + 4] <= 0 && data[a + 5] >= 0);
            if (load > .1f) {
                assertTrue(data[a + 4] < 0 && data[a + 6] > 0);
                loaded = true;
            }
            decaying |= load == 0 && data[a + 5] > 0 && data[a + 7] > 0;
            var snapshot = motion.pulses.toArray();
            motion.update(seconds + 5);
            motion.update(seconds);
            assertArrayEquals(snapshot, motion.pulses.toArray());
        }
        assertTrue(loaded && decaying && empty, "A split must leave a decaying rim and then a quiet gap");
    }
}
