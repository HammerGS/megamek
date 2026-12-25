/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

class BoardWindTest {
    private static BoardAtmosphere.Effects wind(float strength, float degrees) {
        return new BoardAtmosphere.Effects(1, 0, 0, 0, 0, strength, degrees);
    }

    @Test
    void particlesRetainTheirPathThroughATurnAndEventuallySettle() {
        var air = new Vector3();
        var east = new Vector3(1, 0, .8f);
        var west = new Vector3(-1, 0, .8f);
        var path = new BoardWind.Motion();
        path.update(east, 3, air);
        var birth = path.travel.cpy();
        var trail = path.trail();
        path.update(east, 6, air);
        var drift = trail.travel(3, new Vector2());
        assertEquals(path.travel.cpy().sub(birth), drift);
        assertTrue(drift.x > 1);
        path.update(west, 6, air);
        assertEquals(drift, trail.travel(3, new Vector2()));
        path.update(west, 6.01f, air);
        assertTrue(drift.dst(trail.travel(3.01f, new Vector2())) < .012f);
        assertEquals(Vector2.Zero, trail.travel(0, new Vector2()));
        path.update(west, 11, air);
        assertTrue(trail.travel(4.2f, new Vector2()).x < -1);
        path.update(Vector3.Zero, 11, air);
        path.update(Vector3.Zero, 25, air);
        assertEquals(Vector2.Zero, trail.travel(14, new Vector2()));
    }

    @Test
    void particlePathIgnoresFrameRateAndRewindsForCaptures() {
        var wind = new Vector3(.6f, .8f, 1);
        var air = new Vector3();
        var motion = new BoardWind.Motion();
        motion.update(wind, 0, air);
        var trail = motion.trail();
        for (int i = 1; i <= 480; i++) { motion.update(wind, i / 60f, air); }
        var drift = trail.travel(3.75f, new Vector2());
        motion.update(wind, 123, air);
        motion.update(wind, 8, air);
        assertEquals(drift, trail.travel(3.75f, new Vector2()));
        var single = new BoardWind.Motion();
        single.update(wind, 8, air);
        assertEquals(drift, single.trail().travel(3.75f, new Vector2()));
    }

    @Test
    void flagsFollowTheSameTravellingFrontAsVegetation() {
        var east = new Vector3(1, 0, .6f);
        float phase = BoardWind.flagPhase(new Matrix4(), east, .4f);
        var downstream = new Matrix4().translate(BoardRelief.metres(10), 0, 0);
        assertEquals(phase - 1.3f, BoardWind.flagPhase(downstream, east, .4f), .00001f);
        assertEquals(phase, BoardWind.flagPhase(downstream, east, 1.7f), .00001f);
        downstream.translate(0, BoardRelief.metres(30), 8);
        assertEquals(phase, BoardWind.flagPhase(downstream, east, 1.7f), .00001f);
    }

    @Test
    void crownMotionExcludesRigidAndDeadPlants() {
        assertTrue(BoardWind.sways("vegetation/tree"));
        assertTrue(BoardWind.sways("vegetation/pine-tall"));
        assertFalse(BoardWind.sways("vegetation/tree-dead-split"));
        assertFalse(BoardWind.sways("vegetation/cactus-old"));
        assertFalse(BoardWind.sways("vegetation/tree-dead-snow"));
        assertFalse(BoardWind.sways("fungus/scatter-spores"));
        assertFalse(BoardWind.sways("mars/antler-crown"));
        assertFalse(BoardWind.sways("crystal/cover-fan"));
        assertFalse(BoardWind.sways("scatter/rock"));
        assertFalse(BoardWind.sways("scatter/stone-block-0"));
        assertFalse(BoardWind.sways("scatter/stone-boulder-1"));
    }

    @Test
    void fieldShrubsAndCapturedBushesSwayInDryAndGreenBiomes() {
        for (var surface : new BoardScene.Surface[] { BoardScene.Surface.DIRT, BoardScene.Surface.GRASS }) {
            for (int variant = 0; variant < BoardScatter.BUSHES / 2; variant++) {
                var asset = BoardScatter.bushAsset(surface, variant);
                assertTrue(BoardWind.sways(asset), asset);
            }
        }
        assertTrue(BoardWind.sways(BoardScatter.plantAsset(BoardScene.Surface.DESERT)));
        assertTrue(BoardWind.sways(BoardScatter.plantAsset(BoardScene.Surface.TROPICAL)));
    }

    @Test
    void gustsVeerBothWaysAndStayWithinTheScenarioBearingAndStrengthRange() {
        var air = new Vector3();
        for (float strength : new float[] { 0, .01f, .5f, .99f, 1 }) {
            var path = new BoardWind.Motion();
            var effects = wind(strength, 359);
            var mean = effects.windVector(new Vector3());
            float min = 1, max = 0, left = 0, right = 0;
            for (int i = 0; i < 36000; i++) {
                path.update(mean, i * .1f, air);
                if (strength == 0) {
                    assertEquals(mean, air);
                    assertTrue(path.travel.isZero());
                    continue;
                }
                assertTrue(air.z > 0 && air.z <= BoardWind.peak(strength));
                assertEquals(1, air.x * air.x + air.y * air.y, .000001);
                assertTrue(air.x * mean.x + air.y * mean.y > Math.cos(Math.toRadians(20)));
                float turn = air.x * mean.y - air.y * mean.x;
                left = Math.min(left, turn);
                right = Math.max(right, turn);
                min = Math.min(min, air.z);
                max = Math.max(max, air.z);
            }
            if (strength > 0) {
                assertTrue(left < -.1f && right > .1f && max - min > strength * .1f);
            }
            assertTrue(mean.epsilonEquals(BoardWind.sample(effects, 3600, air), 1e-6f));
            assertEquals(mean, BoardWind.sample(effects, 0, air));
        }
    }

    @Test
    void precipitationFollowsTheIntegralOfTheWindAtAnyFrameRate() {
        var volume = new GpuWeatherParticles.Volume();
        for (float direction : new float[] { 0, 90, 217, 359 }) {
            var effects = wind(.64f, direction);
            for (float t : new float[] { 3, 12, 20 }) {
                var air = BoardWind.sample(effects, t, new Vector3());
                var expected = new Vector2(air.x, air.y).scl(air.z * 5);
                volume.wind(effects, t - .01f);
                var start = volume.travel.cpy();
                volume.wind(effects, t + .01f);
                assertTrue(volume.travel.cpy().sub(start).scl(50).epsilonEquals(expected, .001f));
                volume.wind(effects, t);
                assertEquals(expected, volume.velocity);
            }
        }
    }

    @Test
    void changingTheWindDoesNotTeleportExistingDropsOrMoveAPausedFrame() {
        var volume = new GpuWeatherParticles.Volume();
        volume.wind(wind(.8f, 45), 692);
        var position = volume.travel.cpy();
        var reversed = wind(.6f, 225);
        volume.wind(reversed, 692);
        assertTrue(position.epsilonEquals(volume.travel, .001f));
        assertTrue(volume.velocity.x < 0 && volume.velocity.y < 0);
        var replay = volume.travel.cpy();
        volume.wind(reversed, 692);
        assertEquals(replay, volume.travel);
        volume.wind(reversed, 692.02f);
        assertTrue(volume.travel.cpy().sub(replay).epsilonEquals(volume.velocity.cpy().scl(.02f), .001f));
    }

    @Test
    void surfaceDriftFollowsPrecipitationThroughTurnsCalmAndReplay() {
        var path = new BoardWind.Motion();
        var volume = new GpuWeatherParticles.Volume();
        var air = new Vector3();
        var mean = new Vector3();
        var east = wind(.67f, 90);
        var west = wind(1, 270);
        var calm = wind(0, 0);
        for (var effects : new BoardAtmosphere.Effects[] { east, west, calm }) {
            var before = path.travel.cpy();
            path.update(effects.windVector(mean), 170, air);
            if (effects != east) { assertTrue(path.travel.epsilonEquals(before, .0001f)); }
            volume.wind(effects, 170);
            assertTrue(volume.travel.epsilonEquals(path.travel.cpy().scl(5), .0001f));
        }
        var stationary = path.travel.cpy();
        path.update(calm.windVector(mean), 800, air);
        assertEquals(stationary, path.travel);
        path.update(west.windVector(mean), 800, air);
        path.update(mean, 804, air);
        assertTrue(path.travel.x < stationary.x);
        var replay = path.travel.cpy();
        path.update(mean, 812, air);
        path.update(mean, 804, air);
        assertEquals(replay, path.travel);
    }

    @Test
    void skyGroundAndShortWavesFollowTheSameTurnWithoutRotatingTheSwell() {
        var effects = wind(.6f, 32);
        var mean = effects.windVector(new Vector3());
        var air = BoardWind.sample(effects, 2, new Vector3());
        var clouds = new BoardClouds.Motion();
        var ground = new GpuAtmosphere.GroundMotion();
        clouds.advance(effects, .04f, 2);
        ground.advance(effects, .04f, 0, 2);
        var direction = new Vector2(air.x, air.y);
        assertTrue(direction.epsilonEquals(ground.sand.cpy().nor(), 1e-5f));
        assertTrue(direction.epsilonEquals(ground.fog.cpy().nor(), 1e-5f));
        assertTrue(direction.epsilonEquals(new Vector2(clouds.offset.x, clouds.offset.y).nor(), 1e-5f));

        var gust = new GpuOcean.Gust();
        gust.update(mean, 0);
        assertEquals(new Vector2(1, 0), gust.slope);
        gust.update(mean, 2);
        assertTrue(gust.slope.y < 0 && gust.slope.len() > 1);
        assertEquals(effects.windVector(new Vector3()), mean);
        gust.update(wind(0, 32).windVector(new Vector3()), 2);
        assertEquals(new Vector2(1, 0), gust.slope);
    }
}
