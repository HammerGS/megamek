/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import org.junit.jupiter.api.Test;

class BoardShadowTest {
    private static final int SIZE = 2048;

    @Test
    void nearShadowGridIsStableAcrossSmallZoomChanges() {
        for (int resolution : new int[] { 1024, 2304, 4608, 8192 }) {
            for (float side = 1; side <= 8192; side *= 1.05f) {
                float fitted = ShadowGrid.ladderExtent(side, resolution);
                assertTrue(ShadowGrid.keepsTexel(fitted, side * 1.05f));
                assertTrue(ShadowGrid.keepsTexel(fitted, side * .95f));
                assertFalse(ShadowGrid.keepsTexel(fitted, side * 1.25f));
                assertFalse(ShadowGrid.keepsTexel(fitted, side * .75f));
            }
        }
    }

    @Test
    void closeupsRetainDetailAndOffscreenCastersOnLargeBoards() {
        var board = new BoardCamera();
        board.resize(1000, 700);
        board.zoom(.2f);
        var focus = new Vector3(900, -800, 0);
        board.center(focus);
        for (boolean perspective : new boolean[] { false, true }) {
            board.setPerspective(perspective);
            for (var sun : new Vector3[] { Vector3.Z, new Vector3(2, 1, .1f).nor() }) {
                var wide = new VulkanCamera();
                var near = new VulkanCamera();
                float texel = 0;
                for (float span : new float[] { 4096, 60000 }) {
                    wide.light(Vector3.Zero, span, sun);
                    float[] crop = new float[8];
                    assertTrue(near.fitShadow(board, wide, SIZE, false, crop));
                    assertEquals(1, crop[3]);
                    if (texel > 0) { assertEquals(texel, near.lightSpan() / SIZE, .0001f); }
                    texel = near.lightSpan() / SIZE;
                    assertTrue(texel < .5f);
                    for (float height : new float[] { -30, 0, 120 }) {
                        var receiver = focus.cpy().add(60, 70, height);
                        var caster = receiver.cpy().mulAdd(sun, 600);
                        Vector3 a = projected(near, receiver);
                        Vector3 b = projected(near, caster);
                        assertInside(near, receiver);
                        assertInside(near, caster);
                        assertEquals(a.x, b.x, .0001f);
                        assertEquals(a.y, b.y, .0001f);
                        assertTrue(b.z < a.z);
                        Vector3 full = projected(wide, receiver);
                        assertEquals(full.x * crop[2] + crop[0], a.x, .0001f);
                        assertEquals(full.y * crop[2] + crop[1], a.y, .0001f);
                        assertEquals(full.z, a.z, .0001f, "The crop must retain the full caster depth range");
                    }
                }
            }
        }
    }

    @Test
    void smallPansAndZoomsRetainTheMapWhileTheBlendFollowsTheFocus() {
        var board = new BoardCamera();
        board.resize(1200, 800);
        board.center(Vector3.Zero);
        var wide = new VulkanCamera();
        wide.light(Vector3.Zero, 60000, Vector3.Z);
        var near = new VulkanCamera();
        float[] crop = new float[8];
        assertTrue(near.fitShadow(board, wide, SIZE, false, crop));
        float side = near.lightSpan();
        float[] original = near.camera.clone();
        board.zoom(.95f);
        board.center(new Vector3(side * .05f, 0, 0));
        assertFalse(near.fitShadow(board, wide, SIZE, false, crop));
        assertArrayEquals(original, near.camera);
        assertEquals(.1f, crop[4], .0001f);
        assertEquals(0, crop[0]);
        board.center(new Vector3(side * .3f, 0, 0));
        assertTrue(near.fitShadow(board, wide, SIZE, false, crop));
        assertInside(near, board.focus);
        assertEquals(0, crop[4] + crop[0], 1f / SIZE);
        assertEquals(Math.rint(crop[0] * SIZE / 2), crop[0] * SIZE / 2);
        board.zoom(.5f);
        assertTrue(near.fitShadow(board, wide, SIZE, false, crop));
        assertTrue(near.lightSpan() < .55f * side);
        assertTrue(near.fitShadow(board, wide, SIZE, true, crop));
        assertTrue(near.lightSpan() < .28f * side);
    }

    @Test
    void nearMapFadesOutWhenTheWideMapAlreadyHasEnoughDetail() {
        var board = new BoardCamera();
        board.resize(1000, 700);
        var wide = new VulkanCamera();
        float required = SIZE * ShadowGrid.NEAR_PIXELS * board.camera.zoom;
        wide.light(Vector3.Zero, required * 1.5f, new Vector3(1, 1, 1));
        var near = new VulkanCamera();
        float[] crop = new float[8];
        assertTrue(near.fitShadow(board, wide, SIZE, false, crop));
        assertEquals(.5f, crop[3], .0001f);
        board.zoom(2);
        assertFalse(near.fitShadow(board, wide, SIZE, false, crop));
        assertEquals(0, crop[3]);
        assertEquals(0, crop[2]);
        board.zoom(.25f);
        assertTrue(near.fitShadow(board, wide, SIZE, false, crop));
        assertEquals(1, crop[3]);
    }

    @Test
    void flightCropFollowsTheEyeInsteadOfTheSavedOrbitPivot() {
        var board = new BoardCamera();
        board.resize(1200, 800);
        board.setFirstPerson(true);
        board.camera.position.set(5000, -8000, 200);
        board.camera.direction.set(1, 0, 0);
        board.camera.up.set(Vector3.Z);
        board.camera.update();
        var wide = new VulkanCamera();
        wide.light(Vector3.Zero, 60000, Vector3.Z);
        var near = new VulkanCamera();
        assertTrue(near.fitShadow(board, wide, SIZE, false, new float[8]));
        var front = board.camera.position.cpy().mulAdd(board.camera.direction, 3 * BoardGeometry.width());
        assertInside(near, front);
        assertTrue(Math.abs(projected(near, board.focus).x) > 1);
    }

    @Test
    void dirtyShadowAreaCoversProjectedCornersAtEveryLightAngle() {
        var wide = new VulkanCamera();
        var box = new BoundingBox(new Vector3(-330, -200, -50), new Vector3(240, 306, 200));
        var area = new Rectangle();
        for (float hour = 0; hour < 24; hour += .25f) {
            var light = BoardAtmosphere.lighting(new BoardAtmosphere.Settings(hour, 0, 0,
                  BoardAtmosphere.STANDARD_GROUND_LAYER_HEIGHT, 0, 0));
            wide.light(Vector3.Zero, 8192, light.direction().cpy().scl(-1));
            wide.shadowArea(box, SIZE, area);
            assertTrue(area.width < SIZE / 4 && area.height < SIZE / 4);
            for (int i = 0; i < 8; i++) {
                var point = new Vector3((i & 1) == 0 ? box.min.x : box.max.x, (i & 2) == 0 ? box.min.y : box.max.y,
                      (i & 4) == 0 ? box.min.z : box.max.z);
                assertInside(wide, point);
                var clip = projected(wide, point);
                assertTrue(area.contains((1 + clip.x) * SIZE / 2, (1 - clip.y) * SIZE / 2));
            }
        }
        wide.light(Vector3.Zero, 8192, Vector3.Z);
        box.min.x += 20000;
        box.max.x += 20000;
        wide.shadowArea(box, SIZE, area);
        assertTrue(area.isEmpty());
    }

    /** The push block stores the light projection as three rows following the view, eye and LOD clock. */
    private static Vector3 projected(VulkanCamera light, Vector3 p) {
        var m = light.camera;
        return new Vector3(p.dot(m[20], m[21], m[22]) + m[23],
              p.dot(m[24], m[25], m[26]) + m[27], p.dot(m[28], m[29], m[30]) + m[31]);
    }

    private static void assertInside(VulkanCamera light, Vector3 p) {
        Vector3 clip = projected(light, p);
        assertTrue(Math.abs(clip.x) <= 1 && Math.abs(clip.y) <= 1 && Math.abs(clip.z) <= 1);
        var planes = light.lightPlanes;
        for (int i = 0; i < 16; i += 4) {
            assertTrue(p.dot(planes[i], planes[i + 1], planes[i + 2]) + planes[i + 3] >= 0,
                  "CPU and instance culling must agree on visible casters");
        }
    }
}
