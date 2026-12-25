/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

class TreeLodTest {
    @Test
    void fastZoomCompletesADissolveInEitherDirection() {
        var clock = new TreeLod.ZoomClock();
        assertEquals(1, clock.update(1, 120));
        clock.update(1.02f, 100);
        assertEquals(1 + TreeLod.DISSOLVE, clock.update(1.04f, 80), .00001f);
        assertEquals(1 + 2 * TreeLod.DISSOLVE, clock.update(1.06f, 120), .00001f);
        assertEquals(1.1f + 2 * TreeLod.DISSOLVE, clock.update(1.16f, 120), .00001f);
    }

    @Test
    void slowZoomFrozenTimeRewindAndPerspectiveFollowSceneTime() {
        var clock = new TreeLod.ZoomClock();
        assertEquals(1, clock.update(1, 100));
        assertEquals(1.2f, clock.update(1.2f, 95));
        assertEquals(1.2f, clock.update(1.2f, 60));
        assertTrue(clock.update(1.22f, 100) > 1.22f);
        assertEquals(.5f, clock.update(.5f, 200));
        assertTrue(clock.update(.51f, 100) > .51f);
        assertEquals(.52f, clock.update(.52f, 0));
        assertEquals(0, clock.update(0, 200));
    }

    @Test
    void treeLevelDoesNotDependOnRotationOrMirroring() {
        var local = new BoundingBox(new Vector3(-9, -7, 0), new Vector3(11, 13, 12));
        // 40 x 40 x 36 projects to a 67 px diagonal. The world box at 45 degrees would imply 88 px.
        for (float angle : new float[] { 0, 45, 90 }) {
            for (float mirror : new float[] { 1, -1 }) {
                var pose = new Matrix4().setToTranslation(12000, 300, 20).rotate(Vector3.Z, angle)
                      .scale(2, 2 * mirror, 3);
                float diameter = TreeLod.diameter(local, pose);
                assertEquals(Vector3.len(40, 40, 36), diameter, .001f);
                assertEquals(1, TreeLod.level(diameter, 0));
            }
        }
    }

    @Test
    void retainsCloseDetailAndCanSkipLevelsWhenOverviewToggles() {
        assertEquals(0, TreeLod.level(360, 3));
        assertEquals(1, TreeLod.level(60, 0));
        assertEquals(2, TreeLod.level(30, 0));
        assertEquals(3, TreeLod.level(10, 0));
        // Below 4 px a tree draws nothing: the ground takes the crowns' colour.
        assertEquals(TreeLod.LEVELS - 1, TreeLod.level(0, 0));
        assertEquals("birch-snow-lod3", TreeLod.asset("birch-snow", 3));
        assertEquals("birch-snow-lod0", TreeLod.asset("birch-snow", 0));
    }

    @Test
    void tinyPlacedObjectsStayVisibleThroughSmallZoomChangesAndInPerspective() {
        float width = BoardGeometry.width();
        assertFalse(TreeLod.hideSmall(11 / width, false, false));
        assertTrue(TreeLod.hideSmall(9 / width, false, false));
        assertTrue(TreeLod.hideSmall(12 / width, false, true));
        assertFalse(TreeLod.hideSmall(14 / width, false, true));
        assertFalse(TreeLod.hideSmall(9 / width, true, true));
    }

    @Test
    void smallZoomOscillationsDoNotRebuildMeshesAtEitherBoundary() {
        for (float pixels : new float[] { 74, 80, 86, 80 }) {
            assertEquals(0, TreeLod.level(pixels, 0));
            assertEquals(1, TreeLod.level(pixels, 1));
        }
        for (float pixels : new float[] { 44, 48, 52, 48 }) {
            assertEquals(1, TreeLod.level(pixels, 1));
            assertEquals(2, TreeLod.level(pixels, 2));
        }
        for (float pixels : new float[] { 22, 24, 26, 24 }) {
            assertEquals(2, TreeLod.level(pixels, 2));
            assertEquals(3, TreeLod.level(pixels, 3));
        }
        assertEquals(1, TreeLod.level(71, 0));
        assertEquals(0, TreeLod.level(89, 1));
        assertEquals(3, TreeLod.level(21, 2));
        assertEquals(2, TreeLod.level(27, 3));
    }

    @Test
    void broadleafCrownsUseSimplerSpraysWithoutMovingTheDistantSwitches() {
        for (String name : new String[] { "tree", "tree-broad-snow", "tree-volcano-spire", "birch", "willow-arching" }) {
            var thresholds = TreeLod.pixels("vegetation/" + name);
            assertEquals(0, TreeLod.level(thresholds, 177, 1));
            assertEquals(1, TreeLod.level(thresholds, 160, 1));
            assertEquals(0, TreeLod.level(thresholds, 160, 0));
            assertEquals(1, TreeLod.level(thresholds, 143, 0));
            assertEquals(2, TreeLod.level(thresholds, 43, 1));
            assertEquals(1, TreeLod.level(thresholds, 53, 2));
            assertEquals(2, TreeLod.level(thresholds, 22, 2));
            assertEquals(3, TreeLod.level(thresholds, 21, 2));
            assertEquals(2, TreeLod.level(thresholds, 27, 3));
        }
        for (String name : new String[] { "pine", "pine-tall-snow", "tree-dead", "palm", "cactus" }) {
            var thresholds = TreeLod.pixels("vegetation/" + name);
            assertEquals(0, TreeLod.level(thresholds, 90, 1));
            assertEquals(1, TreeLod.level(thresholds, 60, 2));
        }
    }

    @Test
    void buildingsAndEffectsKeepThreeLevels() {
        assertEquals(1, TreeLod.level(TreeLod.PROPS, 50, 0));
        assertEquals(2, TreeLod.level(TreeLod.PROPS, 10, 0));
        assertEquals(1, TreeLod.level(TreeLod.PROPS, 27, 2));
    }

    @Test
    void aGiantSwitchesAtFiveHexesOfItsSide() {
        // 16 pixels a hex is .19 a unit: the 1,108-unit HPG's whole side would still be 213 pixels.
        assertEquals(0, TreeLod.prop(1108, .25f, 0, false));
        assertEquals(1, TreeLod.prop(1108, .16f, 0, false));
        // The same scale leaves a smaller building as it was.
        assertEquals(0, TreeLod.prop(300, .25f, 0, false));
        assertEquals(1, TreeLod.prop(150, .45f, 0, false));
    }

    @Test
    void placedMastsCountHeightAndBenchesUseTheirWorldDiagonal() {
        float limit = TreeLod.SMALL_OBJECT * BoardGeometry.width();
        var mast = new BoundingBox(Vector3.Zero, new Vector3(4, 5, 2 * limit));
        assertEquals(5, TreeLod.propSide(mast, false));
        assertEquals(2 * limit, TreeLod.propSide(mast, true));
        assertFalse(TreeLod.small(mast));
        var bench = new BoundingBox(Vector3.Zero, new Vector3(.6f * limit, .4f * limit, .2f * limit));
        assertTrue(TreeLod.small(bench));
        var crate = new BoundingBox(Vector3.Zero, new Vector3(.6f * limit, .6f * limit, .6f * limit));
        assertFalse(TreeLod.small(crate));
    }

    @Test
    void onlyASmallObjectTakesAFourthLevel() {
        // A 10-unit bench at half a pixel a unit is 5 pixels long.
        assertEquals(3, TreeLod.prop(10, .5f, 0, true));
        assertEquals(2, TreeLod.prop(10, .5f, 0, false));
        // Back to its third level only past the fourth's threshold and its tenth: 8.8 pixels.
        assertEquals(3, TreeLod.prop(10, .85f, 3, true));
        assertEquals(2, TreeLod.prop(10, .9f, 3, true));
    }
}
