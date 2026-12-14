/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardFlag;
import org.junit.jupiter.api.Test;

class BoardFlagClothTest {
    @Test void frontAndBackSharePositionsAndUvsButReverseNormalsAndWinding() {
        var cloth = new BoardFlagCloth();
        int face = (BoardFlagCloth.COLUMNS + 1) * (BoardFlagCloth.ROWS + 1);
        float[] vertices = cloth.vertices();
        assertEquals(face * 2 * 8, vertices.length);
        assertEquals(BoardFlag.WIDTH, vertices[BoardFlagCloth.COLUMNS * 8]);
        assertEquals(BoardFlag.HEIGHT, vertices[2]);
        short[] indices = BoardFlagCloth.indices();
        assertEquals(BoardFlagCloth.COLUMNS * BoardFlagCloth.ROWS * 12, indices.length);
        for (int i = 0, back = indices.length / 2; i < indices.length / 2; i += 3, back += 3) {
            assertEquals(face + indices[i], indices[back]);
            assertEquals(face + indices[i + 1], indices[back + 2]);
            assertEquals(face + indices[i + 2], indices[back + 1]);
        }
        assertTrue(cloth.update(new Matrix4(), 1, new Vector3(0, 1, .8f), false, List.of(), BoardFlagCloth.NO_GROUND));
        assertSame(vertices, cloth.vertices());
        for (int i = 0, back = face * 8; i < face * 8; i++, back++) {
            boolean normal = i % 8 >= 3 && i % 8 < 6;
            assertEquals(normal ? -vertices[i] : vertices[i], vertices[back]);
        }
    }

    @Test void aPausedGustRetainsThePoseAndChangingTheWindInPlaceRevisesIt() {
        var cloth = new BoardFlagCloth();
        var pose = new Matrix4().translate(5, 4, 30).rotate(Vector3.Y, 21).scale(-2, 1, .5f);
        var prevailing = new Vector3(0, -1, .8f);
        var breeze = BoardWind.sample(prevailing, 0, new Vector3());
        assertEquals(0, cloth.revision());
        assertTrue(cloth.update(pose, 0, breeze, false, List.of(), BoardFlagCloth.NO_GROUND));
        var before = cloth.vertices().clone();
        assertFalse(cloth.update(pose, 0, breeze, false, List.of(), BoardFlagCloth.NO_GROUND));
        assertEquals(1, cloth.revision());
        assertArrayEquals(before, cloth.vertices());
        BoardWind.sample(prevailing, 7, breeze);
        assertTrue(cloth.update(pose, 0, breeze, false, List.of(), BoardFlagCloth.NO_GROUND));
        assertEquals(2, cloth.revision());
        assertFalse(Arrays.equals(before, cloth.vertices()));
    }

    @Test void aLightHeadwindStartsFromTheRestingFoldsWithoutFlippingTheSheet() {
        var cloth = new BoardFlagCloth();
        var pose = new Matrix4();
        var breeze = new Vector3(1, 0, 0);
        assertTrue(cloth.update(pose, 0, breeze, false, List.of(), BoardFlagCloth.NO_GROUND));
        var rest = cloth.vertices().clone();
        breeze.set(-1, 0, 0);
        assertFalse(cloth.update(pose, 3, breeze, false, List.of(), BoardFlagCloth.NO_GROUND));
        assertEquals(1, cloth.revision());
        breeze.z = .0001f;
        assertTrue(cloth.update(pose, 3, breeze, false, List.of(), BoardFlagCloth.NO_GROUND));
        for (int at = 0; at < rest.length; at += 8) {
            for (int axis = 0; axis < 3; axis++) {
                assertEquals(rest[at + axis], cloth.vertices()[at + axis], .005f);
            }
        }
        assertTrue(cloth.update(pose, 4, breeze, false, List.of(), BoardFlagCloth.NO_GROUND));
        breeze.z = 0;
        assertTrue(cloth.update(pose, 4, breeze, false, List.of(), BoardFlagCloth.NO_GROUND));
        assertArrayEquals(rest, cloth.vertices());
    }

    @Test void vacuumIgnoresGustsButReactsToAMovingObstacle() {
        var cloth = new BoardFlagCloth();
        var pose = new Matrix4();
        var wall = new BoundingBox(new Vector3(30, -20, -20), new Vector3(31, 20, 20));
        var obstacles = List.of(wall);
        assertTrue(cloth.update(pose, 0, Vector3.Zero, true, obstacles, BoardFlagCloth.NO_GROUND));
        assertFalse(cloth.update(pose, 2, new Vector3(0, 1, 1), true, obstacles, BoardFlagCloth.NO_GROUND));
        wall.set(new Vector3(2, -20, -20), new Vector3(3, 20, 20));
        assertTrue(cloth.update(pose, 2, Vector3.Zero, true, obstacles, BoardFlagCloth.NO_GROUND));
        assertEquals(2, cloth.revision());
        for (int at = 0; at < cloth.vertices().length; at += 8) { assertTrue(cloth.vertices()[at] < 2); }
    }

    @Test void groundSamplingFollowsTerrainRevisionsAndPlacementChanges() {
        var cloth = new BoardFlagCloth();
        var pose = new Matrix4().translate(3, 5, 6);
        var original = cloth.ground(pose, 1, point -> 0);
        assertSame(original, cloth.ground(pose, 1, point -> fail("Resampled unchanged ground")));
        var raised = cloth.ground(pose, 2, point -> 3);
        assertNotSame(original, raised);
        assertEquals(3, raised.top());
        pose.translate(1, 0, 0);
        assertNotSame(raised, cloth.ground(pose, 2, point -> 3));
    }

    @Test void paletteAndPatternAreAvailableWithoutAGraphicsContext() {
        GdxNativesLoader.load();
        var design = BoardFlag.DEFAULT.with("pattern", "horizontal-2");
        var image = BoardFlagCloth.paint(design, new BoardDecoration.Colours(List.of("#00ff00", "#0000ff")));
        try {
            assertEquals(0x00ff00ff, image.getPixel(0, 0));
            assertEquals(0x0000ffff, image.getPixel(0, image.getHeight() - 1));
        } finally { image.dispose(); }
    }
}
