/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.util.List;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import megamek.server.SmokeCloud;
import org.junit.jupiter.api.Test;

class BoardFireSmokeTest {
    @Test
    void screenPresenceUsesTheChaffVolumeIncludingLegacyZeroWithoutChangingSmokeOrRules() {
        for (int level : new int[] { 0, 1, 3 }) {
            Hex hex = new Hex(0);
            hex.addTerrain(new Terrain(Terrains.SCREEN, level));
            var screen = BoardFireSmoke.capture(hex);
            assertTrue(screen.present());
            assertTrue(screen.screen());
            assertEquals(3, screen.palette());
            assertEquals(new BoardFireSmoke(0, SmokeCloud.SMOKE_CHAFF_LIGHT).density(), screen.density());
            assertEquals(0, screen.flame());
            assertEquals(level, hex.terrainLevel(Terrains.SCREEN), "Capturing a screen never alters its rules");

            hex.addTerrain(new Terrain(Terrains.SMOKE, SmokeCloud.SMOKE_HEAVY));
            var combined = BoardFireSmoke.capture(hex);
            assertTrue(combined.screen());
            assertEquals(SmokeCloud.SMOKE_HEAVY, combined.smoke());
            assertEquals(new BoardFireSmoke(0, SmokeCloud.SMOKE_HEAVY).density(), combined.density());
            hex.removeTerrain(Terrains.SMOKE);
            assertEquals(screen, BoardFireSmoke.capture(hex));
            hex.removeTerrain(Terrains.SCREEN);
            assertEquals(BoardFireSmoke.NONE, BoardFireSmoke.capture(hex));
        }
    }

    @Test
    void captureKeepsSpecialSmokeTypesAndAllInfernoTypesDistinctFromNormalFire() {
        assertFalse(BoardFireSmoke.capture(new Hex(0)).present());
        for (int fire = 1; fire <= 4; fire++) {
            for (int smoke = 1; smoke <= 6; smoke++) {
                Hex hex = new Hex(0);
                hex.addTerrain(new Terrain(Terrains.FIRE, fire));
                hex.addTerrain(new Terrain(Terrains.SMOKE, smoke));
                var effect = BoardFireSmoke.capture(hex);
                assertEquals(fire, effect.fire());
                assertEquals(smoke, effect.smoke());
                assertTrue(effect.present());
                assertEquals(fire == Terrains.FIRE_LVL_NORMAL ? 1 : 1.25f, effect.flame());
            }
        }
        assertTrue(new BoardFireSmoke(0, SmokeCloud.SMOKE_HEAVY).density()
              > new BoardFireSmoke(0, SmokeCloud.SMOKE_LIGHT).density());
        assertTrue(new BoardFireSmoke(0, SmokeCloud.SMOKE_LI_HEAVY).density()
              > new BoardFireSmoke(0, SmokeCloud.SMOKE_LI_LIGHT).density());
        assertEquals(1, new BoardFireSmoke(0, SmokeCloud.SMOKE_GREEN).palette());
        assertEquals(3, new BoardFireSmoke(0, SmokeCloud.SMOKE_CHAFF_LIGHT).palette());
    }

    @Test
    void nativeCapturePreservesGroundAndEffectsAcrossTacticalRepaintingAndRemoval() throws Exception {
        try (var fixture = GpuBoardFixture.create()) {
            SwingUtilities.invokeAndWait(() -> {
                Coords coords = new Coords(0, 16);
                for (int type : new int[] { Terrains.PAVEMENT, Terrains.SNOW, Terrains.SAND, Terrains.MUD, Terrains.WOODS }) {
                    Hex hex = new Hex(2);
                    hex.addTerrain(new Terrain(type, 1));
                    fixture.game.getBoard().setHex(coords, hex);
                    fixture.source.refresh();
                    var plain = fixture.source.takeFrame().scene().tile(coords);
                    hex = hex.duplicate();
                    hex.addTerrain(new Terrain(Terrains.FIRE, Terrains.FIRE_LVL_INFERNO));
                    hex.addTerrain(new Terrain(Terrains.SMOKE, SmokeCloud.SMOKE_HEAVY));
                    fixture.game.getBoard().setHex(coords, hex);
                    fixture.source.refresh();
                    var burning = fixture.source.takeFrame().scene().tile(coords);
                    assertEquals(plain.surface(), burning.surface());
                    assertEquals(new BoardFireSmoke(2, 2), burning.fireSmoke());
                    assertFalse(BoardPlumes.sameSources(List.of(plain), List.of(burning)));
                    fixture.source.setVisibleArea(new Rectangle(0, 15, 2, 2));
                    fixture.source.refresh();
                    assertEquals(burning.fireSmoke(), fixture.source.takeFrame().scene().tile(coords).fireSmoke());
                    fixture.source.setVisibleArea(new Rectangle(4, 4, 2, 2));
                    fixture.source.refresh();
                    assertEquals(burning.fireSmoke(), fixture.source.takeFrame().scene().tile(coords).fireSmoke());
                    hex = hex.duplicate();
                    hex.removeTerrain(Terrains.FIRE);
                    hex.removeTerrain(Terrains.SMOKE);
                    fixture.game.getBoard().setHex(coords, hex);
                    fixture.source.refresh();
                    assertEquals(BoardFireSmoke.NONE, fixture.source.takeFrame().scene().tile(coords).fireSmoke());
                }
            });
        }
    }

    @Test
    void nativeScreenCaptureReplacesItsSpriteAndRetainsEnhancedGround() throws Exception {
        try (var fixture = GpuBoardFixture.create()) {
            SwingUtilities.invokeAndWait(() -> {
                Coords coords = new Coords(0, 16);
                Hex hex = new Hex(0);
                fixture.game.getBoard().setHex(coords, hex);
                fixture.source.refresh();
                var plain = fixture.source.takeFrame().scene().tile(coords);
                for (int level : new int[] { 0, 1 }) {
                    hex.addTerrain(new Terrain(Terrains.SCREEN, level));
                    fixture.game.getBoard().setHex(coords, hex.duplicate());
                    fixture.source.refresh();
                    var screened = fixture.source.takeFrame().scene().tile(coords);
                    assertTrue(screened.fireSmoke().screen());
                    assertTrue(screened.fireSmoke().present());
                    assertEquals(level, fixture.game.getBoard().getHex(coords).terrainLevel(Terrains.SCREEN));
                }
            });
        }
    }

    @Test
    void windUsesBoardTravelBearingIntegratesChangesAndStopsWhenPaused() {
        var east = new BoardPlumes.Motion();
        var west = new BoardPlumes.Motion();
        for (int i = 0; i < 30; i++) {
            east.advance(wind(1, 90), .1f);
            west.advance(wind(1, 270), .1f);
        }
        assertTrue(east.wind.x > .99 && west.wind.x < -.99);
        assertEquals(256, east.offset.x + west.offset.x, .001f);
        assertEquals(east.offset.z, west.offset.z);
        Vector3 before = east.offset.cpy();
        east.advance(wind(1, 270), 0);
        assertEquals(before, east.offset, "Changing wind while paused cannot move the field");
        assertTrue(east.wind.x > .99);
        east.advance(wind(1, 270), .01f);
        assertTrue(east.wind.x > 0 && east.wind.x < 1, "Bending turns smoothly, without teleporting the plume");
        var calm = new BoardPlumes.Motion();
        calm.advance(BoardAtmosphere.Effects.NONE, .1f);
        assertEquals(0, calm.offset.x);
        assertEquals(0, calm.offset.y);
        assertTrue(calm.offset.z > 0, "Buoyancy still animates in calm weather");
    }

    @Test
    void flamesTurnBeforeTheUpperSmokeAndBothSettleWhenTheWindDrops() {
        var motion = new BoardPlumes.Motion();
        motion.advance(wind(1, 90), 0);
        assertTrue(motion.drift.x > motion.wind.x, "Cooler smoke travels farther downwind");
        var aloft = motion.drift.cpy();
        motion.advance(wind(1, 270), 0);
        assertEquals(aloft, motion.drift, "Pausing holds the old column through a wind change");
        motion.advance(wind(1, 270), .1f);
        motion.advance(wind(1, 270), .1f);
        assertTrue(motion.wind.x < 0 && motion.drift.x > 0, "The change reaches the flames first");
        for (int i = 0; i < 30; i++) { motion.advance(wind(1, 270), .1f); }
        assertTrue(motion.drift.x < motion.wind.x && motion.wind.x < 0);
        for (int i = 0; i < 40; i++) { motion.advance(BoardAtmosphere.Effects.NONE, .1f); }
        assertTrue(motion.wind.isZero(.01f) && motion.drift.isZero(.01f));
    }

    @Test
    void persistentSmokeFollowsTheBoardGustButFreezesWithPlayback() {
        var smoke = new BoardPlumes.Motion();
        var weather = wind(.6f, 90);
        var gust = BoardWind.sample(weather, 2, new Vector3());
        smoke.advance(weather, .1f, 2);
        assertEquals(gust.x * gust.z, smoke.wind.x, .00001f);
        assertEquals(gust.y * gust.z, smoke.wind.y, .00001f);
        var velocity = smoke.wind.cpy();
        var offset = smoke.offset.cpy();
        smoke.advance(weather, 0, 7);
        assertEquals(velocity, smoke.wind);
        assertEquals(offset, smoke.offset);
        smoke.advance(weather, .1f, 7);
        assertFalse(velocity.epsilonEquals(smoke.wind, .00001f));
    }

    @Test
    void overlappingPlumesKeepTheirPausedWindThroughDepthSorting() {
        GdxNativesLoader.load();
        var effects = new GpuExplosionEffects();
        var first = new Object();
        effects.begin();
        effects.setWind(wind(.6f, 90), 2);
        effects.source(first, 1);
        var east = effects.downwind(new Vector3(), 1);
        assertTrue(east.x > 0);

        effects.begin();
        effects.setWind(wind(.6f, 270), 7);
        effects.source(new Object(), 1);
        assertTrue(effects.downwind(new Vector3(), 1).x < 0);
        effects.add(new Vector3(0, 0, -2), 1, .5f, 0, 1, 1);
        effects.source(first, 1);
        assertEquals(east, effects.downwind(new Vector3(), 1));
        effects.add(new Vector3(0, 0, -5), 1, .5f, 0, 1, 2);

        // Vulkan packs each volume's wind in the sixth vec4, farthest volume first.
        float[] packed = new float[2 * GpuExplosionEffects.STRIDE];
        assertEquals(2, effects.pack(new OrthographicCamera(64, 64), packed));
        assertTrue(packed[20] > 0);
        assertTrue(packed[GpuExplosionEffects.STRIDE + 20] < 0);
    }

    @Test
    void smokeDriftsOverItsOwnLifetimeAndReplaysAcrossPausesAndFrameRates() {
        GdxNativesLoader.load();
        var effects = new GpuExplosionEffects();
        var event = new Object();
        var first = plume(effects, event, 2, 1);
        var shortPuff = effects.downwind(new Vector3(), 1);
        for (int i = 1; i <= 120; i++) { plume(effects, event, 2 + i / 60f, 1 + i / 60f); }
        var later = plume(effects, event, 4, 3);
        var laterPuff = effects.downwind(new Vector3(), 1);
        assertFalse(shortPuff.epsilonEquals(laterPuff, .001f), "Later puffs should encounter different gusts");
        assertFalse(first[21] == later[21] || first[22] == later[22], "Both bearing and strength should vary");

        var path = new BoardWind.Motion();
        var gust = new Vector3();
        var prevailing = wind(.6f, 90).windVector(new Vector3());
        path.update(prevailing, 1, gust);
        var birth = path.travel.cpy();
        path.update(prevailing, 3, gust);
        var puffBirth = path.travel.cpy();
        path.update(prevailing, 4, gust);
        assertEquals(gust.y, later[21]);
        assertEquals(gust.z, later[22]);
        assertEquals((path.travel.x - birth.x) / 3 * .35f, later[0], .00001f);
        assertEquals((path.travel.y - puffBirth.y) * BoardGeometry.height() * .8f, laterPuff.y, .00001f);

        assertArrayEquals(later, plume(effects, event, 21, 3));
        assertEquals(laterPuff, effects.downwind(new Vector3(), 1));
        var resumed = plume(effects, event, 22, 4);
        effects.clear();
        assertArrayEquals(resumed, plume(effects, event, 5, 4), "A direct replay skips the same pause");
    }

    private static float[] plume(GpuExplosionEffects effects, Object event, float boardSeconds, float seconds) {
        effects.begin();
        effects.setWind(wind(.6f, 90), boardSeconds);
        effects.playbackSource(event, seconds / GpuArtilleryBlast.SECONDS_PER_PLAYBACK);
        effects.add(new Vector3(0, 0, -5), 1, .5f, 0, 1, 1);
        float[] packed = new float[GpuExplosionEffects.STRIDE];
        assertEquals(1, effects.pack(new OrthographicCamera(64, 64), packed));
        return packed;
    }

    @Test
    void allThreeLodsUseHysteresis() {
        assertEquals(0, BoardPlumes.lod(160, 2));
        assertEquals(0, BoardPlumes.lod(76, 0));
        assertEquals(1, BoardPlumes.lod(70, 0));
        assertEquals(1, BoardPlumes.lod(85, 1));
        assertEquals(2, BoardPlumes.lod(15, 1));
        assertEquals(2, BoardPlumes.lod(25, 2));
        assertEquals(1, BoardPlumes.lod(30, 2));
    }

    static BoardAtmosphere.Effects wind(float strength, float direction) {
        return new BoardAtmosphere.Effects(0, 0, 0, 0, 0, strength, direction);
    }
}
