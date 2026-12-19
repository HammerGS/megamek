/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.PerspectiveCamera;
import com.badlogic.gdx.math.Frustum;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.GdxNativesLoader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CameraTest {
    private static final float WIDTH = 1707, HEIGHT = 960;

    /** libGDX's cameras build their frustum in native code. */
    @BeforeAll
    static void natives() { GdxNativesLoader.load(); }

    /** The board's scenes were tuned and captured through libGDX's cameras: the same pose gives the same numbers. */
    @Test
    void anOrthographicCameraDerivesWhatLibGdxsDid() {
        var random = new Random(7);
        for (int pose = 0; pose < 200; pose++) {
            var reference = new OrthographicCamera();
            var camera = Camera.orthographic();
            reference.zoom = camera.zoom = .05f + 4 * random.nextFloat();
            reference.near = camera.near = random.nextFloat() * 10;
            reference.far = camera.far = 2000 + random.nextFloat() * 50_000;
            place(random, reference, camera);
            assertSameView(reference, camera, "orthographic pose " + pose);
        }
    }

    @Test
    void aPerspectiveCameraDerivesWhatLibGdxsDid() {
        var random = new Random(11);
        for (int pose = 0; pose < 200; pose++) {
            var reference = new PerspectiveCamera();
            var camera = Camera.perspective();
            reference.fieldOfView = camera.fieldOfView = 10 + 80 * random.nextFloat();
            reference.near = camera.near = .1f + random.nextFloat() * 10;
            reference.far = camera.far = 2000 + random.nextFloat() * 50_000;
            place(random, reference, camera);
            assertSameView(reference, camera, "perspective pose " + pose);
        }
    }

    /** Looking straight along the up vector is the case a naive look-at breaks on. */
    @Test
    void lookingAlongTheUpVectorKeepsAUsableUp() {
        for (float sign : new float[] { 1, -1 }) {
            var reference = new OrthographicCamera();
            var camera = Camera.orthographic();
            reference.lookAt(0, sign * 40, 0);
            camera.lookAt(0, sign * 40, 0);
            assertEquals(reference.direction, camera.direction);
            assertEquals(reference.up, camera.up);
            assertEquals(0, camera.direction.dot(camera.up), 1e-6f);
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

    /** OpenGL's batches read a copy: it has to hold the camera as it stands at each hand-over, frustum included. */
    @Test
    void theOpenGlTwinHoldsTheCameraAsItStandsAtEachHandOver() {
        var camera = Camera.perspective(50, WIDTH, HEIGHT);
        camera.position.set(10, 20, 30);
        camera.lookAt(0, 0, 0);
        camera.update();
        var twin = GdxCamera.of(camera);
        assertSame(camera, GdxCamera.source(twin));
        assertArrayEquals(camera.combined.val, twin.combined.val);
        assertArrayEquals(camera.invProjectionView.val, twin.invProjectionView.val);
        assertSamePlanes(camera.frustum, twin.frustum, "first hand-over");

        camera.position.set(-40, 5, 12);
        camera.far = 900;
        camera.update();
        assertSame(twin, GdxCamera.of(camera));
        assertEquals(camera.position, twin.position);
        assertEquals(900, twin.far);
        assertArrayEquals(camera.combined.val, twin.combined.val);
        assertSamePlanes(camera.frustum, twin.frustum, "second hand-over");
    }

    private static void place(Random random, com.badlogic.gdx.graphics.Camera reference, Camera camera) {
        reference.viewportWidth = camera.viewportWidth = WIDTH;
        reference.viewportHeight = camera.viewportHeight = HEIGHT;
        var eye = new Vector3(random.nextFloat() * 20_000 - 10_000, random.nextFloat() * 20_000 - 10_000,
              random.nextFloat() * 9000 + 50);
        var target = new Vector3(random.nextFloat() * 2000, random.nextFloat() * 2000, random.nextFloat() * 100);
        reference.up.set(0, 0, 1);
        camera.up.set(0, 0, 1);
        reference.position.set(eye);
        camera.position.set(eye);
        reference.lookAt(target);
        camera.lookAt(target);
        reference.update();
        camera.update();
    }

    private static void assertSameView(com.badlogic.gdx.graphics.Camera reference, Camera camera, String pose) {
        assertEquals(reference.direction, camera.direction, pose);
        assertEquals(reference.up, camera.up, pose);
        assertArrayEquals(reference.projection.val, camera.projection.val, pose);
        assertArrayEquals(reference.view.val, camera.view.val, pose);
        assertArrayEquals(reference.combined.val, camera.combined.val, pose);
        assertArrayEquals(reference.invProjectionView.val, camera.invProjectionView.val, pose);
        assertSamePlanes(reference.frustum, camera.frustum, pose);
        var point = new Vector3(120, 340, 18);
        assertEquals(reference.project(new Vector3(point), 0, 0, WIDTH, HEIGHT),
              camera.project(new Vector3(point), 0, 0, WIDTH, HEIGHT), pose);
    }

    private static void assertSamePlanes(Frustum expected, Frustum actual, String pose) {
        for (int i = 0; i < expected.planes.length; i++) {
            assertEquals(expected.planes[i].normal, actual.planes[i].normal, pose + " plane " + i);
            assertEquals(expected.planes[i].d, actual.planes[i].d, pose + " plane " + i);
        }
        for (int i = 0; i < expected.planePoints.length; i++) {
            assertEquals(expected.planePoints[i], actual.planePoints[i], pose + " corner " + i);
        }
    }
}
