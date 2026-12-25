/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

/** Fragment contacts over open water and beyond the edge of the board. */
class MeepleDebrisTest {
    private static final float STOREY = 18, FRAME = 1 / 60f;

    /** A three-storey block, 40 by 30, in twelve pieces: two by two per storey. */
    private record Block(UnitPose instance, UnitPose.Joint pieces, List<List<Vector3>> supports, List<Vector3> rests) { }

    @Test
    void fragmentsCrossOpenWaterBeforeLandingOnTheBed() {
        for (int depth : new int[] { 2, -1 }) {
            var scene = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Surface.SAND, 0, depth, 0));
            var block = block();
            block.instance().transform.setToTranslation(BoardGeometry.center(BoardScenes.CENTER, 1));
            var debris = new MeepleDebris(block.instance(), block.pieces(), block.supports(), null, 5);
            var ground = MeepleDebris.surface(() -> scene, ignored -> null);
            MeepleDebris.WaterEntry first = null;
            for (int frame = 0; frame < 120 && first == null; frame++) {
                debris.advance(FRAME, ground, 1);
                first = debris.waterEntry(scene, debris.seconds());
                assertNull(debris.waterEntry(scene, debris.seconds()));
            }
            assertEquals(depth > 0, first != null);
            if (first != null) {
                assertEquals(BoardGeometry.waterZ(scene.tile(BoardScenes.CENTER)), first.origin().z);
                assertTrue(first.start() > 0 && first.start() <= debris.seconds());
            }
        }
    }

    @Test
    void piecesThrownPastTheBoardsEdgeFallAwayBelowIt() {
        // The board ends just east of the block; a hit from the west throws its pieces that way.
        float edge = 24;
        var block = block();
        var debris = new MeepleDebris(block.instance(), block.pieces(), block.supports(), new Vector3(400, 0, 0), 5);
        run(debris, 6, (x, y, from, own) -> x > edge ? Float.NaN : 0);
        assertTrue(debris.settled(), "Every piece comes to rest or is gone");
        int gone = 0;
        block.instance().calculateTransforms();
        var settled = centers(block);
        for (int index = 0; index < settled.size(); index++) {
            // A piece may hang over the edge by less than its half; farther out nothing holds it.
            if (settled.get(index).x < edge + 12) { continue; }
            gone++;
            assertTrue(settled.get(index).z < -1, "Past the edge a piece falls below the ground: " + settled.get(index));
            assertTrue(lowest(block, index) > settled.get(index).z - .1f, "and has shrunk away");
        }
        assertTrue(gone > 0, "The hit throws pieces past the edge");
    }

    private static Block block() {
        List<List<Vector3>> supports = new ArrayList<>();
        List<Vector3> rests = new ArrayList<>();
        for (int storey = 0; storey < 3; storey++) {
            for (int x = 0; x < 2; x++) {
                for (int y = 0; y < 2; y++) {
                    var min = new Vector3(-20 + x * 20, -15 + y * 15, storey * STOREY);
                    supports.add(box(min, new Vector3(min).add(20, 15, STOREY)));
                    rests.add(new Vector3(min).add(10, 7.5f, STOREY / 2));
                }
            }
        }
        return instance(supports, rests);
    }

    private static Block instance(List<List<Vector3>> supports, List<Vector3> rests) {
        var model = new UnitPose();
        var root = new UnitPose.Joint("rubble");
        model.roots.add(root);
        for (int index = 0; index < supports.size(); index++) {
            var piece = new UnitPose.Joint(MeepleShatter.PIECE + index);
            root.addChild(piece);
        }
        var instance = new UnitPose(model);
        return new Block(instance, instance.roots.getFirst(), supports, rests);
    }

    /** Points on the box's surface a quarter of its size apart, as MeepleShatter samples a piece's. */
    private static List<Vector3> box(Vector3 min, Vector3 max) {
        List<Vector3> points = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    if (x % 4 != 0 && y % 4 != 0 && z % 4 != 0) { continue; }
                    points.add(new Vector3(min.x + (max.x - min.x) * x / 4, min.y + (max.y - min.y) * y / 4,
                          min.z + (max.z - min.z) * z / 4));
                }
            }
        }
        return points;
    }

    private static void run(MeepleDebris debris, float seconds, MeepleDebris.Ground ground) {
        for (float elapsed = 0; elapsed < seconds; elapsed += FRAME) { debris.advance(FRAME, ground, 1); }
        debris.pose();
    }

    private static List<Vector3> centers(Block block) {
        List<Vector3> result = new ArrayList<>();
        int index = 0;
        for (UnitPose.Joint piece : block.pieces().children) {
            result.add(new Vector3(block.rests().get(index++)).mul(piece.globalTransform));
        }
        return result;
    }

    private static float lowest(Block block, int index) {
        float lowest = Float.POSITIVE_INFINITY;
        var transform = block.pieces().children.get(index).globalTransform;
        for (Vector3 point : block.supports().get(index)) { lowest = Math.min(lowest, new Vector3(point).mul(transform).z); }
        return lowest;
    }
}
