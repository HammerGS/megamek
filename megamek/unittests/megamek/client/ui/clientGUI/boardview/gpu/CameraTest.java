/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Vector3;

class CameraTest {
    private static final float WIDTH = 1707, HEIGHT = 960;

    @Test
    void orthographicAndPerspectivePosesProjectAtTheExpectedScaleAndDepth() {
        var random = new Random(7);
        for (Camera camera : new Camera[] { Camera.orthographic(), Camera.perspective() }) {
            camera.viewportWidth = WIDTH;
            camera.viewportHeight = HEIGHT;
            for (int pose = 0; pose < 200; pose++) {
                camera.zoom = .05f + 4 * random.nextFloat();
                camera.fieldOfView = 10 + 80 * random.nextFloat();
                camera.near = .1f + random.nextFloat() * 10;
                camera.far = 2000 + random.nextFloat() * 50_000;
                camera.position.set(random.nextFloat() * 20_000 - 10_000, random.nextFloat() * 20_000 - 10_000,
                      random.nextFloat() * 9000 + 50);
                camera.up.set(0, 0, 1);
                camera.lookAt(random.nextFloat() * 2000, random.nextFloat() * 2000, random.nextFloat() * 100);
                camera.update();
                float depth = camera.far / 3;
                float units = camera.perspective
                      ? (float) (2 * depth * Math.tan(Math.toRadians(camera.fieldOfView / 2)) / HEIGHT)
                      : camera.zoom;
                var right = camera.direction.cpy().crs(camera.up).nor();
                var point = camera.position.cpy().mulAdd(camera.direction, depth)
                      .mulAdd(right, WIDTH * units / 4).mulAdd(camera.up, -HEIGHT * units / 8);
                var screen = camera.project(point, 10, 20, WIDTH, HEIGHT);
                float expected = (depth - camera.near) / (camera.far - camera.near);
                if (camera.perspective) { expected *= camera.far / depth; }
                assertEquals(10 + WIDTH * .75f, screen.x, .15f);
                assertEquals(20 + HEIGHT * .375f, screen.y, .15f);
                assertEquals(expected, screen.z, .00001f);
            }
        }
    }

    /** Looking straight along the up vector is the case a naive look-at breaks on. */
    @Test
    void lookingAlongTheUpVectorKeepsAUsableUp() {
        for (float sign : new float[] { 1, -1 }) {
            var camera = Camera.orthographic();
            camera.lookAt(0, sign * 40, 0);
            assertEquals(sign, camera.direction.y, 1e-6f);
            assertEquals(sign, camera.up.z, 1e-6f);
            assertEquals(0, camera.direction.dot(camera.up), 1e-6f);
        }
    }

    @Test
    void reducedResolutionOnlyAffectsTheRenderingCamerasDetailLevel() {
        var nativeView = Camera.orthographic(800, 600);
        nativeView.zoom = .5f;
        var point = new Vector3(5, 0, -150);
        var bounds = new BoundingBox(new Vector3(0, 0, -180), point);
        for (boolean perspective : new boolean[] { false, true }) {
            var view = new BoardProjectionCamera();
            view.viewportWidth = 800;
            view.viewportHeight = 600;
            view.zoom = .5f;
            view.perspective = perspective;
            view.fieldOfView = 90;
            view.far = 300;
            view.update();
            assertEquals(2, BoardCamera.pixelsPerUnit(view, point), .0001f);
            view.sceneScale = .5f;
            assertEquals(1, BoardCamera.pixelsPerUnit(view), .0001f);
            assertEquals(1, BoardCamera.pixelsPerUnit(view, point), .0001f);
            assertEquals(1, BoardCamera.pixelsPerUnit(view, bounds), .0001f);
            assertEquals(410, BoardCamera.project(view, point).x, .0001f);
            assertEquals(2, BoardCamera.pixelsPerUnit(nativeView, point), .0001f);
        }
    }

    @Test
    void aPickRayPassesThroughThePointProjectedThere() {
        var random = new Random(3);
        for (Camera camera : new Camera[] { Camera.orthographic(), Camera.perspective() }) {
            camera.viewportWidth = WIDTH;
            camera.viewportHeight = HEIGHT;
            camera.zoom = .5f;
            camera.near = 1;
            camera.far = 5000;
            camera.up.set(0, 0, 1);
            camera.position.set(300, -900, 700);
            camera.lookAt(280, 40, 0);
            camera.update();
            for (int sample = 0; sample < 50; sample++) {
                var world = new Vector3(random.nextFloat() * 400 + 80, random.nextFloat() * 300 - 100,
                      random.nextFloat() * 60);
                var screen = camera.project(new Vector3(world), 0, 0, WIDTH, HEIGHT);
                var ray = camera.pickRay(screen.x, screen.y, WIDTH, HEIGHT);
                var along = new Vector3(world).sub(ray.origin);
                float miss = along.mulAdd(ray.direction, -along.dot(ray.direction)).len();
                assertEquals(0, miss, .25f, "The ray misses the point it was projected from");
            }
            // The viewport's y runs up: a point higher in the world, straight above the look-at point, lands higher.
            float low = camera.project(new Vector3(280, 40, 0), 0, 0, WIDTH, HEIGHT).y;
            float high = camera.project(new Vector3(280, 40, 50), 0, 0, WIDTH, HEIGHT).y;
            assertTrue(high > low);
        }
    }

    @Test
    void updatingTheViewKeepsCornerRaysAndInwardFacingPlanesInSync() {
        for (Camera camera : new Camera[] { Camera.orthographic(), Camera.perspective() }) {
            camera.viewportWidth = WIDTH;
            camera.viewportHeight = HEIGHT;
            camera.near = 10;
            camera.far = 1500;
            for (int pose = 0; pose < 2; pose++) {
                camera.position.set(20 + 100 * pose, -50, 300);
                camera.lookAt(0, 0, 0);
                camera.update();
                for (var plane : camera.frustum.planes) {
                    assertTrue(plane.distance(Vector3.Zero) > 0);
                    assertEquals(1, plane.normal.len(), .0001f);
                }
                var corners = camera.frustum.planePoints;
                for (int i = 0; i < 8; i++) {
                    Vector3 clip = corners[i].cpy().prj(camera.combined);
                    assertEquals(i % 4 == 0 || i % 4 == 3 ? -1 : 1, clip.x, .0001f);
                    assertEquals(i % 4 < 2 ? -1 : 1, clip.y, .0001f);
                    assertEquals(i < 4 ? -1 : 1, clip.z, .0001f);
                }
            }
        }
    }
}
