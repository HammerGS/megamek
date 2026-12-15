/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.Hex;
import megamek.common.board.BoardSceneryLayouts;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;

class GpuGeysersTest {
    @Test
    void followsInstalledAssetStateAndItsGroundTransform() {
        Matrix4 transform = new Matrix4().setToTranslation(120, -90, 18).scale(2, 2, 2);
        var active = GpuGeysers.emitter("scenery/geysers/water-erupting", transform, .84f);
        assertNotNull(active);
        assertTrue(active.active());
        assertFalse(active.magma());
        assertEquals(new Vector3(120, -90, 19.68f), active.origin());
        assertEquals(2, active.scale());
        var dormant = GpuGeysers.emitter("scenery/geysers/water-dormant", transform, .84f);
        assertFalse(dormant.active());
        assertEquals(active.origin(), dormant.origin());
        var magma = GpuGeysers.emitter("scenery/geysers/magma", transform, 1.85f);
        assertTrue(magma.magma());
        assertFalse(magma.active());
        assertTrue(magma.origin().epsilonEquals(120, -90, 21.7f, 1e-4f), "The vent height places it");
        // Each geyser has a second look, the same state.
        assertTrue(GpuGeysers.emitter("scenery/geysers/water-erupting-b", transform, .84f).active());
        assertTrue(GpuGeysers.emitter("scenery/geysers/magma-b", transform, 1.85f).magma());
        assertNull(GpuGeysers.emitter("scenery/fluff/pool", transform, 0));
    }

    @Test
    void eachHexPaintsTheApronOfTheLookItShows() {
        for (String key : List.of("geyser_magma", "geyser_water_off", "geyser_water_on")) {
            var layout = BoardSceneryLayouts.layout("scenery/saxarba/misc/" + key);
            Set<Boolean> looks = new HashSet<>();
            for (int x = 0; x < 8; x++) {
                var features = BoardFeatures.features(layout, new Coords(x, 3), new Hex());
                String model = features.stream().filter(f -> f.decoration() == null).findFirst().orElseThrow().asset();
                String apron = features.stream().filter(f -> f.decoration() != null).findFirst().orElseThrow()
                      .decoration().asset();
                assertEquals(model.endsWith("-b"), apron.endsWith("-b"), key + " at x " + x);
                looks.add(model.endsWith("-b"));
            }
            assertEquals(2, looks.size(), "Both looks occur");
        }
    }

    @Test
    void onlyMoltenDescentsAndVentsThrowSpatter() {
        GdxNativesLoader.load();
        var scene = GpuMagmaSmokeTest.scene(false);
        List<GpuGeysers.Emitter> impacts = new ArrayList<>();
        for (int x : new int[] { 2, 6 }) {
            for (int y : new int[] { 1, 4 }) {
                var surface = new BoardSurface(scene, scene.tile(new Coords(x, y)));
                GpuGeysers.addLava(impacts, scene, surface);
            }
        }
        assertTrue(impacts.isEmpty(), "Neither solid crust nor a level pool launches spatter");
        var grade = new BoardSurface(scene, scene.tile(new Coords(6, 2)));
        GpuGeysers.addLava(impacts, scene, grade);
        assertFalse(impacts.isEmpty());
        var small = impacts.getFirst();
        assertEquals(grade.waterHeight(small.origin().x, small.origin().y), small.origin().z, .001f);
        impacts.clear();
        var fall = new BoardSurface(scene, scene.tile(new Coords(6, 3)));
        GpuGeysers.addLava(impacts, scene, fall);
        var streams = GpuWaterfall.streams(fall, fall.waterfalls.getFirst());
        assertTrue(streams.size() > 1);
        for (int i = 0; i < streams.size(); i++) {
            var columns = streams.get(i).columns();
            Vector3[] middle = columns[columns.length / 2];
            assertEquals(middle[1], impacts.get(i).inlet());
            assertEquals(middle[middle.length - 1], impacts.get(i).origin(), "Splash must follow its own stream");
            var edge = impacts.get(i).landings();
            assertEquals(columns.length, edge.length);
            for (int j = 0; j < edge.length; j++) {
                assertEquals(columns[j][middle.length - 1], edge[j].point());
            }
            if (i > 0) {
                var previous = impacts.get(i - 1).landings();
                assertEquals(previous[previous.length - 1], edge[0], "Both sides of a split must agree at impact");
            }
        }
        var impact = impacts.getFirst();
        assertTrue(impact.magma() && impact.scale() > small.scale());
        assertTrue(impact.inlet().z > impact.origin().z);
        assertTrue(impact.origin().z < BoardGeometry.waterZ(fall.tile));

        var camera = new OrthographicCamera(60, 60);
        camera.position.set(impact.origin()).add(0, 0, 50);
        camera.update();
        var geysers = new GpuGeysers();
        geysers.add(List.of(impact), camera);
        var wind = new BoardWind.Motion().trail();
        boolean ribbons = false, clots = false;
        int least = 96, most = 0;
        for (int frame = 0; frame < 180; frame++) {
            float time = frame / 30f;
            var spray = geysers.collect(camera, 0, time, 9.81f, wind);
            least = Math.min(least, spray.size());
            most = Math.max(most, spray.size());
            assertTrue(spray.size() <= 96);
            for (int i = 0; i < spray.size() * 32; i += 8) {
                float kind = spray.vertices()[i + 5];
                ribbons |= kind >= 500 && kind < 600;
                clots |= kind >= 600 && kind < 700;
            }
            float[] before = spray.vertices().clone();
            assertArrayEquals(before, geysers.collect(camera, 7, time, 2, wind).vertices(),
                  "Changing gravity cannot move the burst until the magma clock advances");
        }
        assertTrue(ribbons && clots && least > 0 && most > least * 2, "Low splashes continue between bursts");
        assertEquals(0, geysers.collect(camera, 7, 1, 0, wind).size());
        geysers.begin();
        var pose = new Matrix4().setToTranslation(impact.origin());
        var vent = GpuGeysers.emitter("scenery/geysers/magma", pose, 0);
        geysers.add(List.of(vent), camera);
        int steam = geysers.collect(camera, 7, 0, 0, wind).size();
        assertTrue(steam > 0);
        int peak = 0;
        for (int frame = 0; frame < 180; frame++) {
            peak = Math.max(peak, geysers.collect(camera, 7, frame / 30f, 9.81f, wind).size());
        }
        assertTrue(peak > steam && peak <= 96, "Magma vents retain steam and share the same bounded spray batch");
    }

    @Test
    void splashRootsFollowTheArrivingSurgeAcrossThePool() {
        GdxNativesLoader.load();
        // An even, thin strip with two seconds of travel. The passing surge wets the left end
        // first, crosses the middle, then leaves only the right end feeding the spray.
        var edge = new GpuWaterfall.Landing[] {
              new GpuWaterfall.Landing(new Vector3(-6, 0, 0), -.25f, 2, .32f),
              new GpuWaterfall.Landing(new Vector3(6, 0, 0), 0, 2, .32f)
        };
        var emitter = new GpuGeysers.Emitter(new Vector3(), BoardRelief.metres(.25f), .35f, false, true,
              new Vector3(0, -3, 40), edge);
        var camera = new OrthographicCamera(60, 60);
        camera.position.set(0, 0, 50);
        camera.update();
        var geysers = new GpuGeysers();
        geysers.add(List.of(emitter), camera);
        var wind = new BoardWind.Motion().trail();
        int[] launches = new int[3];
        float[] times = { 1.25f, 2.73f, 3.65f };
        for (int window = 0; window < times.length; window++) {
            for (int frame = 0; frame < 12; frame++) {
                var spray = geysers.collect(camera, 0, times[window] + frame / 60f, 9.81f, wind);
                float[] vertices = spray.vertices();
                for (int at = 0; at < spray.size() * 32; at += 32) {
                    float kind = vertices[at + 5];
                    // Only young splash ribbons still start at the actual contact. Exclude incoming clots.
                    if (kind < 500 || kind >= 585 || kind - (int) kind > .16f) { continue; }
                    launches[window]++;
                    float x = .5f * (vertices[at] + vertices[at + 8]);
                    if (window == 0) { assertTrue(x < 2, "The right edge is still dry"); }
                    if (window == 1) { assertTrue(x > 0, "The left edge has drained"); }
                }
            }
        }
        assertTrue(launches[0] > 0 && launches[1] > 0, "The splash must cross the footprint");
        assertEquals(0, launches[2], "A fully open gap stops new launches");
    }

    @Test
    void moltenClotsSettleOnTheRockAndCoolOnTheMagmaClock() {
        GdxNativesLoader.load();
        var strip = new GpuWaterfall.Landing[] {
              new GpuWaterfall.Landing(new Vector3(-1, 0, 0), 0, 1, 1.8f),
              new GpuWaterfall.Landing(new Vector3(1, 0, 0), 1, 1, 1.8f)
        };
        var source = new GpuGeysers.Emitter(new Vector3(), 1, .31f, false, true, new Vector3(0, -3, 60), strip);
        var camera = new OrthographicCamera(60, 60);
        camera.position.set(0, 0, 50);
        camera.update();
        var geysers = new GpuGeysers();
        geysers.add(List.of(source), camera);
        var wall = new BoardSurface.Face(new Vector3(4, -2, .5f), new Vector3(4, 2, .5f),
              new Vector3(4, 0, 4), BoardSurface.Finish.WALL);
        var bed = new BoardSurface.Face(new Vector3(1, -2, -1), new Vector3(1, 2, -1),
              new Vector3(3, 0, -1), BoardSurface.Finish.BED);
        geysers.catchSpatter(source, List.of(wall, bed));
        var wind = new BoardWind.Motion().trail();
        var spots = new Vector3[10];
        var ages = new float[spots.length];
        int cooling = 0;
        for (int frame = 0; frame < 2; frame++) {
            float seconds = 1 + .1f * frame;
            var batch = geysers.collect(camera, seconds, seconds, 9.81f, wind);
            assertTrue(batch.size() <= 96);
            float[] v = batch.vertices();
            for (int p = 0; p < batch.size() * 32; p += 32) {
                float effect = v[p + 5];
                if (effect < 700) { continue; }
                var center = new Vector3(v[p], v[p + 1], v[p + 2])
                      .add(v[p + 16], v[p + 17], v[p + 18]).scl(.5f);
                assertEquals(4 - BoardDecals.paintLift(), center.x, .001f);
                assertTrue(center.z > .5f && center.z < 4);
                int spot = (int) effect - 700;
                if (spots[spot] != null) {
                    assertTrue(center.epsilonEquals(spots[spot], .001f));
                    assertTrue(effect > ages[spot], "Cooling continues without sliding along the wall");
                    cooling++;
                }
                spots[spot] = center;
                ages[spot] = effect;
            }
            float[] paused = v.clone();
            assertArrayEquals(paused, geysers.collect(camera, 27, seconds, 2, wind).vertices());
        }
        assertTrue(cooling > 0);
    }

    @Test
    void dropletsAdvanceOnTheSharedClockAndStayWithinTheCullingEnvelope() {
        var source = GpuGeysers.emitter("scenery/geysers/water-erupting", new Matrix4(), .84f);
        var geysers = new GpuGeysers();
        var motion = new BoardWind.Motion();
        var breeze = new Vector3();
        var sample = new Vector3();
        var tail = new Vector3();
        motion.update(Vector3.Zero, .5f, breeze);
        var wind = motion.trail();
        geysers.droplet(source, 4, .5f, 9.8f, wind, sample, tail);
        var first = sample.cpy();
        geysers.droplet(source, 4, .5f, 9.8f, wind, sample, tail);
        assertEquals(first, sample);
        motion.update(Vector3.Zero, .9f, breeze);
        geysers.droplet(source, 4, .9f, 9.8f, wind, sample, tail);
        assertNotEquals(first, sample);
        var east = new Vector3(1, 0, 1);
        for (int frame = 0; frame < 120; frame++) {
            float seconds = 1 + frame * .071f;
            motion.update(east, seconds, breeze);
            for (float gravity : new float[] { .05f, .16f, 1, 4 }) {
                for (int drop = 0; drop < 40; drop++) {
                    geysers.droplet(source, drop, seconds, gravity * BoardAtmosphere.STANDARD_GRAVITY, wind, sample, tail);
                    assertTrue(sample.z >= source.origin().z && sample.z <= source.origin().z + 34.001f);
                    assertTrue(Math.abs(sample.x) < 20 && Math.abs(sample.y) < 20);
                    assertTrue(tail.dst2(sample) <= 9, "A streak must not connect consecutive flights");
                }
            }
        }
    }

    @Test
    void boilingContactUsesWindHistoryAndDisappearsInVacuum() {
        GdxNativesLoader.load();
        var camera = new OrthographicCamera(200, 200);
        camera.position.set(0, 0, 50);
        camera.update();
        var geysers = new GpuGeysers();
        var wind = new BoardWind.Motion();
        var breeze = new Vector3();
        var sources = List.of(new Vector3(2, 4, 0));
        wind.update(new Vector3(1, 0, 1), 7, breeze);
        var batch = geysers.collect(camera, 7, 7, 9.81f, wind.trail());
        geysers.steam(camera, sources, 7, 0, wind.trail());
        assertEquals(0, batch.size());
        geysers.steam(camera, sources, 7, 1, wind.trail());
        assertTrue(batch.size() > 0 && batch.size() <= 8);
        var before = batch.vertices().clone();
        batch.begin();
        wind.update(new Vector3(-1, 0, 1), 7, breeze);
        geysers.steam(camera, sources, 7, 1, wind.trail());
        assertArrayEquals(before, batch.vertices(), .0001f, "A gust cannot teleport the plume");
        batch.begin();
        geysers.steam(camera, sources, 7, 1, new BoardWind.Motion().trail());
        float dx = 0;
        for (int i = 0; i < batch.size() * 32; i += 32) { dx += before[i] - batch.vertices()[i]; }
        assertTrue(dx > BoardRelief.metres(2), "Steam moves with the prevailing wind");
        geysers.dispose();
    }

    @Test
    void changingWindDoesNotMoveExistingSteamJetOrSprayAtTheInstantOfTheTurn() {
        GdxNativesLoader.load();
        var camera = new OrthographicCamera(200, 200);
        camera.position.set(0, 0, 50);
        camera.update();
        var geysers = new GpuGeysers();
        geysers.add(List.of(GpuGeysers.emitter("scenery/geysers/water-erupting", new Matrix4(), .84f)), camera);
        var motion = new BoardWind.Motion();
        var breeze = new Vector3();
        motion.update(new Vector3(1, 0, .8f), 5, breeze);
        var spray = geysers.collect(camera, 5, 5, 9.8f, motion.trail());
        assertTrue(spray.size() > 25);
        float[] before = spray.vertices().clone();
        motion.update(Vector3.Zero, 5, breeze);
        assertArrayEquals(before, geysers.collect(camera, 5, 5, 9.8f, motion.trail()).vertices(), .0001f);
        var calm = new BoardWind.Motion();
        calm.update(Vector3.Zero, 5, breeze);
        var still = geysers.collect(camera, 5, 5, 9.8f, calm.trail());
        boolean steam = false, jet = false, drops = false;
        for (int i = 0; i < still.size() * 32; i += 8) {
            if (Math.abs(before[i] - still.vertices()[i]) < .01f) { continue; }
            int kind = (int) still.vertices()[i + 5];
            steam |= kind >= 200 && kind < 300;
            jet |= kind >= 100 && kind < 200;
            drops |= kind >= 300 && kind < 400;
        }
        assertTrue(steam && jet && drops, "Each layer must retain its own downwind travel");
    }
}
