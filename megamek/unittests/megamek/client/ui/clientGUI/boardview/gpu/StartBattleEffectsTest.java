/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** A battle's fires are found by colour, and its beams are the long straight lines among its bright patches. */
class StartBattleEffectsTest {
    private static final int WIDTH = 400;
    private static final int HEIGHT = 200;
    private static final int CYAN = 0xFFB0E0FF;

    @Test
    void orangeBrightPixelsAreFireButSkyArmourAndSmokeAreNot() {
        assertTrue(StartBattleEffects.fireLight(0xFFFFC040) > 0.5f, "a yellow muzzle flash");
        assertTrue(StartBattleEffects.fireLight(0xFFFFA020) > 0.5f, "an orange explosion");
        assertEquals(0, StartBattleEffects.fireLight(0xFF60A0E0), 1e-6f, "blue sky");
        assertEquals(0, StartBattleEffects.fireLight(0xFFA04020), 1e-6f, "red armour");
        assertEquals(0, StartBattleEffects.fireLight(0xFFC0C0C0), 1e-6f, "grey smoke");
    }

    @Test
    void aBeamIsBrighterThanWhatIsAroundItAndNotWarm() {
        assertTrue(StartBattleEffects.beamLight(CYAN, 0.3f) > 0.5f, "a cyan beam over smoke");
        assertTrue(StartBattleEffects.beamLight(0xFFF8FEFC, 0.3f) > 0.5f, "a beam's white-hot core");
        assertEquals(0, StartBattleEffects.beamLight(CYAN, 0.01f), 1e-6f, "the open sky, as bright as around it");
        assertEquals(0, StartBattleEffects.beamLight(0xFFFFC040, 0.3f), 1e-6f, "a tracer is fire, not a beam");
    }

    @Test
    void aLongWarmGreyEdgeIsNotABeam() {
        int[] rgb = new int[WIDTH * HEIGHT];
        float[] light = new float[WIDTH * HEIGHT];
        for (int x = 100; x < 300; x++) {
            light[100 * WIDTH + x] = 1;
            rgb[100 * WIDTH + x] = 0xFFCAC9C1;
        }
        assertTrue(StartBattleEffects.beams(light, rgb, WIDTH, HEIGHT).isEmpty(), "a lit gun barrel");
    }

    @Test
    void aLongStraightLineIsABeamFiredFromInsideThePicture() {
        int[] rgb = new int[WIDTH * HEIGHT];
        float[] light = new float[WIDTH * HEIGHT];
        // A slanting beam running off the right edge, one pixel wide as it steps along
        for (int x = 100; x < WIDTH; x++) {
            int y = 150 - (x - 100) / 4;
            light[y * WIDTH + x] = 1;
            rgb[y * WIDTH + x] = CYAN;
        }
        List<StartBattleEffects.Beam> beams = StartBattleEffects.beams(light, rgb, WIDTH, HEIGHT);
        assertEquals(1, beams.size());
        StartBattleEffects.Beam beam = beams.get(0);
        assertEquals(100.5 / WIDTH, beam.muzzleU(), 0.01, "the muzzle is the end inside the picture");
        assertEquals(150.5 / HEIGHT, beam.muzzleV(), 0.02);
        assertEquals(1, beam.endU(), 0.01, "the far end is at the edge");
        assertTrue(beam.colour()[2] > beam.colour()[0], "the glow keeps the beam's blue");
    }

    @Test
    void aBeamWhollyInsideThePictureFiresFromItsMuzzleFlash() {
        int[] rgb = new int[WIDTH * HEIGHT];
        float[] light = new float[WIDTH * HEIGHT];
        for (int x = 100; x < 300; x++) {
            light[100 * WIDTH + x] = 1;
            rgb[100 * WIDTH + x] = CYAN;
        }
        // A flash around the right end
        for (int y = 95; y <= 105; y++) {
            for (int x = 295; x <= 305; x++) {
                if (light[y * WIDTH + x] == 0) {
                    rgb[y * WIDTH + x] = 0xFFFFFFFF;
                }
            }
        }
        List<StartBattleEffects.Beam> beams = StartBattleEffects.beams(light, rgb, WIDTH, HEIGHT);
        assertEquals(1, beams.size());
        assertEquals(299.5 / WIDTH, beams.get(0).muzzleU(), 0.01, "the muzzle is the lit end");
    }

    @Test
    void blobsShortStreaksAndCurvesAreNotBeams() {
        int[] rgb = new int[WIDTH * HEIGHT];
        float[] light = new float[WIDTH * HEIGHT];
        for (int y = 20; y < 60; y++) {
            for (int x = 20; x < 60; x++) {
                light[y * WIDTH + x] = 1;
            }
        }
        for (int x = 200; x < 220; x++) {
            light[30 * WIDTH + x] = 1;
        }
        for (int x = 100; x < 300; x++) {
            int y = 150 + (int) Math.round(30 * Math.sin((x - 100) / 30.0));
            light[y * WIDTH + x] = 1;
        }
        assertTrue(StartBattleEffects.beams(light, rgb, WIDTH, HEIGHT).isEmpty());
    }

    @Test
    void onlyTheLongestBeamsAreKept() {
        int[] rgb = new int[WIDTH * HEIGHT];
        float[] light = new float[WIDTH * HEIGHT];
        for (int row = 0; row < StartBattleEffects.MAX_BEAMS + 2; row++) {
            int y = 10 + row * 20;
            for (int x = 10; x < 60 + row * 10; x++) {
                light[y * WIDTH + x] = 1;
                rgb[y * WIDTH + x] = CYAN;
            }
        }
        List<StartBattleEffects.Beam> beams = StartBattleEffects.beams(light, rgb, WIDTH, HEIGHT);
        assertEquals(StartBattleEffects.MAX_BEAMS, beams.size());
        assertTrue(beams.get(0).length() > beams.get(beams.size() - 1).length(), "longest first");
    }

    @Test
    void eachFireIsNumberedOnce() {
        float[] glow = new float[WIDTH * HEIGHT];
        for (int y = 20; y < 40; y++) {
            for (int x = 20; x < 40; x++) {
                glow[y * WIDTH + x] = 0.5f;
                glow[y * WIDTH + x + 200] = 0.5f;
            }
        }
        int[] fires = StartBattleEffects.fires(glow, WIDTH, HEIGHT);
        int first = fires[30 * WIDTH + 30];
        int second = fires[30 * WIDTH + 230];
        assertTrue(first > 0 && second > 0);
        assertNotEquals(first, second);
        assertEquals(0, fires[100 * WIDTH + 100]);
    }

    @Test
    void eachFireBurstsFromItsOwnCore() {
        float[] glow = { 0, 0.2f, 0.4f, 0.1f, 0, 0.9f, 0.3f };
        int[] fires = { 0, 1, 1, 1, 0, 2, 2 };
        float[] cores = StartBattleEffects.cores(glow, fires);
        assertEquals(0, cores[0], 1e-6f);
        assertEquals(1, cores[2], 1e-6f, "the hottest point of the first fire");
        assertEquals(0.25f, cores[3], 1e-6f);
        assertEquals(1, cores[5], 1e-6f, "the second fire's core, though brighter than the first");
        assertEquals(1 / 3f, cores[6], 1e-6f);
    }

    @Test
    void theArtIsSearchedAtHalfSizeUpToACap() {
        assertEquals(960, StartBattleEffects.detectSize(1920, 1920));
        assertEquals(540, StartBattleEffects.detectSize(1080, 1920));
        assertEquals(1280, StartBattleEffects.detectSize(3840, 3840));
        assertEquals(720, StartBattleEffects.detectSize(2160, 3840));
    }
}
