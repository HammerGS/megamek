/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.megamek.render.FloatArray;
import org.megamek.render.math.Matrix4;

class GpuTreeInstancesTest {
    /** The placed object's drawn transform, as the terrain builds it. */
    private static Matrix4 transform(BoardDecoration object) {
        var feature = new BoardScene.Feature(object.asset(), 0, 0, (float) object.rotation(), (float) object.scale(), 1, 0,
              BoardScene.FeatureKind.PROP, 0, false, object);
        return BoardFeatures.decorationTransform(new Coords(3, 4), feature, 17);
    }

    private static boolean placeable(BoardDecoration object) {
        return GpuTreeInstances.placeable(transform(object));
    }

    private static boolean instanceable(BoardDecoration object) {
        return GpuTreeInstances.instanceable(transform(object));
    }

    private static BoardDecoration object(double rotation, boolean mirror, double rotationX, double rotationY) {
        return new BoardDecoration("id", "prop", "scenery/parks/picnic-table", null, .2, -.1, rotation, mirror, 1.7,
              BoardDecoration.Placement.ground(), 0, false, rotationX, rotationY);
    }

    @Test
    void instancesHoldTurnedAndScaledObjectsButNotTiltsMirrorsOrUnevenFootprints() {
        assertTrue(placeable(object(0, false, 0, 0)));
        assertTrue(placeable(object(137, false, 0, 0)));
        assertTrue(placeable(object(-90, false, 0, 0).withStretch(new BoardDecoration.Stretch(1.4, 1.4, 3))),
              "A taller object with an even footprint keeps its vertical scale");
        assertFalse(placeable(object(30, true, 0, 0)), "A stand's species keep the counter-clockwise front face");
        assertFalse(placeable(object(30, false, 12, 0)));
        assertFalse(placeable(object(30, false, 0, -5)));
        assertFalse(placeable(object(30, false, 0, 0).withStretch(new BoardDecoration.Stretch(2, 1, 1))),
              "One horizontal scale per instance");
    }

    /** An object part's instance also holds a mirror image (its batch flips the front face), still no tilt or shear. */
    @Test
    void objectInstancesAlsoHoldMirrorImages() {
        for (double rotation : new double[] { 0, 30, 137, -90 }) {
            assertTrue(instanceable(object(rotation, true, 0, 0)), "Mirrored at " + rotation);
            assertTrue(instanceable(object(rotation, false, 0, 0)), "Unmirrored at " + rotation);
            assertTrue(GpuTreeInstances.mirrored(transform(object(rotation, true, 0, 0))));
            assertFalse(GpuTreeInstances.mirrored(transform(object(rotation, false, 0, 0))));
        }
        assertTrue(instanceable(object(30, true, 0, 0).withStretch(new BoardDecoration.Stretch(1.4, 1.4, 3))));
        assertFalse(instanceable(object(30, true, 12, 0)), "A tilted mirror image");
        assertFalse(instanceable(object(30, true, 0, 0).withStretch(new BoardDecoration.Stretch(2, 1, 1))));
    }

    private static final float DURATION = .25f;

    /** A tree one world unit across: 100 pixels a unit take level 0, 60 level 1. */
    private static GpuTreeInstances.Stand stand(float pixelsPerUnit, float now, float duration) {
        var stand = new GpuTreeInstances.Stand();
        stand.add("tree", 1, new float[INSTANCE_FLOATS], 0);
        assertEquals(0, stand.detail(pixelsPerUnit, now, duration), "A new tree takes its level at once");
        return stand;
    }

    /** Each tree's dissolve in a level's run: 0 at rest, else when it began, negative at the level it leaves. */
    private static float[] dissolves(GpuTreeInstances.Stand stand, int level) {
        FloatArray run = stand.levels("tree")[level];
        float[] result = new float[run.size / INSTANCE_FLOATS];
        for (int i = 0; i < result.length; i++) { result[i] = run.get(i * INSTANCE_FLOATS + 7); }
        return result;
    }

    @Test
    void aHiddenTreeInvalidatesThePreviousDrawListOnlyOnce() {
        var stand = stand(10, 1, 0);
        int before = stand.runs;
        assertEquals(INSTANCE_FLOATS, stand.levels("tree")[TreeLod.IMPOSTOR].size);
        stand.detail(2, 1, 0);
        assertEquals(0, stand.levels("tree")[TreeLod.IMPOSTOR].size);
        assertTrue(stand.runs > before);
        int hidden = stand.runs;
        stand.detail(2, 1, 0);
        assertEquals(hidden, stand.runs);
        stand.detail(10, 1, 0);
        assertEquals(INSTANCE_FLOATS, stand.levels("tree")[TreeLod.IMPOSTOR].size);
        assertTrue(stand.runs > hidden);
    }

    @Test
    void mirroredPlacementKeepsTheVerticalScaleAndReservesTheDissolveLane() {
        var compact = new FloatArray();
        GpuTreeInstances.append(compact, new Matrix4().setToTranslation(1, 2, 3).scale(2, -2, 3));
        assertArrayEquals(new float[] { 1, 2, 3, -2, 1, 0, 3, 0 }, compact.toArray());
    }

    @Test
    void aTreeDrawsAtBothLevelsWhileItDissolvesThenAtItsNewOne() {
        var stand = stand(100, 1, DURATION);
        assertArrayEquals(new float[] { 0 }, dissolves(stand, 0));
        assertEquals(1.25f, stand.detail(60, 1, DURATION));
        assertArrayEquals(new float[] { -1 }, dissolves(stand, 0));
        assertArrayEquals(new float[] { 1 }, dissolves(stand, 1));
        int before = stand.runs;
        assertEquals(1.25f, stand.detail(61, 1.2f, DURATION), "Still dissolving");
        assertEquals(before, stand.runs, "A held transition needs no new upload during a zoom");
        assertArrayEquals(new float[] { -1 }, dissolves(stand, 0));
        assertEquals(0, stand.detail(60, 1.25f, DURATION));
        assertArrayEquals(new float[0], dissolves(stand, 0));
        assertArrayEquals(new float[] { 0 }, dissolves(stand, 1));
    }

    @Test
    void packedTreesKeepTheirPickingIdsWhenSortedAndDissolvingInBothDirections() {
        var stand = new GpuTreeInstances.Stand();
        float[] records = new float[2 * INSTANCE_FLOATS];
        records[13] = 17;
        records[INSTANCE_FLOATS + 13] = 42;
        stand.add("tree", .9f, records, 0);
        stand.add("tree", 1, records, INSTANCE_FLOATS);
        records[13] = records[INSTANCE_FLOATS + 13] = 0;

        stand.detail(100, 1, DURATION);
        assertPackedTree(stand.levels("tree")[0], 0, 42, 0);
        assertPackedTree(stand.levels("tree")[0], 1, 17, 0);

        // Only the smaller tree changes level. Reverse the zoom before its first dissolve ends.
        stand.detail(75, 2, DURATION);
        assertPackedTree(stand.levels("tree")[0], 0, 42, 0);
        assertPackedTree(stand.levels("tree")[0], 1, 17, -2);
        assertPackedTree(stand.levels("tree")[1], 0, 17, 2);
        stand.detail(100, 2.1f, DURATION);
        stand.detail(100, 2.25f, DURATION);
        assertPackedTree(stand.levels("tree")[0], 1, 17, 2.25f);
        assertPackedTree(stand.levels("tree")[1], 0, 17, -2.25f);

        assertEquals(0, stand.detail(100, 2.5f, DURATION));
        assertEquals(0, stand.levels("tree")[1].size);
        assertPackedTree(stand.levels("tree")[0], 0, 42, 0);
        assertPackedTree(stand.levels("tree")[0], 1, 17, 0);
    }

    @Test
    void denseStandsMatchIndividualTreeLevelsThroughZoomReversals() {
        for (String species : new String[] { "vegetation/pine", "vegetation/tree", "scatter/bush" }) {
            var stand = new GpuTreeInstances.Stand();
            float[] record = new float[INSTANCE_FLOATS];
            int[] levels = new int[128];
            for (int i = 1; i <= levels.length; i++) {
                record[13] = i;
                stand.add(species, i / 64f, record, 0);
            }
            for (int step = 1; step < 240; step++) {
                float scale = 120 - Math.abs(120 - step);
                stand.detail(scale, step, 0);
                int[] counts = new int[TreeLod.LEVELS];
                var runs = stand.levels(species);
                for (int i = levels.length; i > 0; i--) {
                    int level = TreeLod.level(TreeLod.pixels(species), i / 64f * scale, levels[i - 1]);
                    levels[i - 1] = level;
                    assertPackedTree(runs[level], counts[level]++, i, 0);
                }
                for (int level = 0; level < counts.length; level++) {
                    assertEquals(counts[level] * INSTANCE_FLOATS, runs[level].size);
                }
            }
        }
    }

    @Test
    void replayStartsWithFreshLevelsEvenInsideTheHysteresisBand() {
        var stand = new GpuTreeInstances.Stand();
        stand.add("tree", 1, new float[INSTANCE_FLOATS], 0);
        stand.detail(100, 1, DURATION);
        stand.detail(64, 2, DURATION);
        stand.resetLevels();
        stand.detail(80, 0, 0);
        assertArrayEquals(new float[] { 0 }, dissolves(stand, 0));
        assertEquals(0, stand.levels("tree")[1].size);
    }

    private static void assertPackedTree(FloatArray run, int index, float owner, float began) {
        assertEquals(owner, run.get(index * INSTANCE_FLOATS + 13));
        assertEquals(began, run.get(index * INSTANCE_FLOATS + 7));
    }

    @Test
    void lastBushRemainsVisibleThroughItsDissolveAndReturnsAtItsOwnThreshold() {
        var stand = new GpuTreeInstances.Stand();
        String bush = "scatter/bush";
        stand.add(bush, 1, new float[INSTANCE_FLOATS], 0);
        stand.detail(3, 1, DURATION);
        assertTrue(stand.levels(bush)[2].size > 0);
        assertEquals(1 + DURATION, stand.detail(2, 1, DURATION));
        assertTrue(stand.levels(bush)[2].size > 0, "The outgoing far mesh still has pixels to draw");
        stand.detail(2, 1 + DURATION, DURATION);
        assertEquals(0, stand.levels(bush)[2].size);
        stand.detail(2.6f, 2, DURATION);
        assertEquals(0, stand.levels(bush)[2].size, "Wheel jitter inside the hysteresis band keeps the bush hidden");
        stand.detail(2.8f, 3, DURATION);
        assertEquals(INSTANCE_FLOATS, stand.levels(bush)[2].size);
    }

    @Test
    void aDissolvingTreeHoldsItsLevelUntilItsDissolveEnds() {
        var stand = stand(100, 1, DURATION);
        stand.detail(60, 1, DURATION);
        // Back toward level 0 while 40 % into level 1: no change until the dissolve ends, then a dissolve back.
        assertEquals(1.25f, stand.detail(100, 1.1f, DURATION));
        assertArrayEquals(new float[] { -1 }, dissolves(stand, 0));
        assertArrayEquals(new float[] { 1 }, dissolves(stand, 1));
        assertEquals(1.5f, stand.detail(100, 1.25f, DURATION));
        assertArrayEquals(new float[] { 1.25f }, dissolves(stand, 0));
        assertArrayEquals(new float[] { -1.25f }, dissolves(stand, 1));
    }

    /** A larger tree never takes a coarser level than a smaller one, so it waits for a smaller one that holds. */
    @Test
    void largerTreesWaitForASmallerOneThatHolds() {
        var stand = new GpuTreeInstances.Stand();
        stand.add("tree", 1, new float[INSTANCE_FLOATS], 0);
        stand.add("tree", .9f, new float[INSTANCE_FLOATS], 0);
        stand.detail(100, 1, DURATION);
        // 75 pixels a unit: the smaller tree (67.5 px) leaves level 0, the larger (75 px) stays.
        stand.detail(75, 1, DURATION);
        assertArrayEquals(new float[] { 0, -1 }, dissolves(stand, 0));
        assertArrayEquals(new float[] { 1 }, dissolves(stand, 1));
        // 40 pixels a unit asks level 2 of both; the smaller holds level 1, so the larger goes no further than level 1.
        stand.detail(40, 1.1f, DURATION);
        assertArrayEquals(new float[] { -1.1f, -1 }, dissolves(stand, 0));
        assertArrayEquals(new float[] { 1.1f, 1 }, dissolves(stand, 1));
        assertArrayEquals(new float[0], dissolves(stand, 2));
    }

    /** A cut (TreeLod#cut) is a new view: the tree takes its level at once, and the dissolve it was in ends. */
    @Test
    void acrossACutATreeSwitchesAtOnce() {
        var stand = stand(100, 1, DURATION);
        stand.detail(60, 1, DURATION);
        assertArrayEquals(new float[] { 1 }, dissolves(stand, 1));
        // A third of the scale in one step: 20 pixels, the impostor's level.
        assertEquals(0, stand.detail(20, 1.1f, DURATION));
        assertArrayEquals(new float[0], dissolves(stand, 0));
        assertArrayEquals(new float[0], dissolves(stand, 1));
        assertArrayEquals(new float[] { 0 }, dissolves(stand, 3));
        // Half the scale is the widest step between two levels: still a zoom, which dissolves.
        var glide = stand(100, 1, DURATION);
        assertEquals(1.25f, glide.detail(50, 1, DURATION));
    }

    @Test
    void withoutADurationATreeSwitchesAtOnce() {
        var stand = stand(100, 1, 0);
        assertEquals(0, stand.detail(60, 1, 0));
        assertArrayEquals(new float[0], dissolves(stand, 0));
        assertArrayEquals(new float[] { 0 }, dissolves(stand, 1));
    }
}
