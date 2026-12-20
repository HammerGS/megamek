/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.board.CubeCoords;
import megamek.common.enums.BuildingType;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.IBuilding;
import megamek.common.units.MobileStructure;
import org.junit.jupiter.api.Test;

/**
 * A mobile structure's hex draws its body where the rules put it (BuildingElevation#roof) and what it moves on under it:
 * the hex's building feature stands for its roof, so the body's foot is that roof less the structure's height there.
 */
class BoardFeaturesMobileTest {
    private static final Coords AT = new Coords(4, 4);

    private static MobileStructure mobile(EntityMovementMode motive, int facing) {
        var unit = new MobileStructure(BuildingType.MEDIUM, IBuilding.STANDARD);
        unit.configureConstruction(BuildingType.MEDIUM, IBuilding.STANDARD, 3, 40, 0,
              List.of(CubeCoords.ZERO, new CubeCoords(1, 0, -1)));
        unit.setMovementMode(motive);
        unit.setFacing(facing);
        unit.setPosition(AT);
        return unit;
    }

    /** The building feature BoardFeatures#capture gives a hex whose building's roof stands {@code roof} levels up. */
    private static List<BoardScene.Feature> building(int roof) {
        return List.of(new BoardScene.Feature("buildings/standard/building-medium", 0, 0, 0, 1, roof, 0,
              BoardScene.FeatureKind.BUILDING));
    }

    private static void assertFeature(String asset, float height, float elevation, BoardScene.Feature feature) {
        assertEquals(asset, feature.asset());
        assertEquals(height, feature.height(), 1e-6, asset);
        assertEquals(elevation, feature.elevation(), 1e-6, asset);
    }

    @Test
    void trackedBodyStandsOnItsTwoLevelUndercarriageTurnedToItsFacing() {
        var features = BoardFeatures.structure(building(5), mobile(EntityMovementMode.TRACKED, 2), AT, new Hex(0));
        assertEquals(2, features.size());
        assertFeature(BoardFeatures.MOBILE_STRUCTURE, 3, 2, features.get(0));
        assertFeature(BoardFeatures.MOBILE_TRACKS, 2, 0, features.get(1));
        assertEquals(-120, features.get(1).rotation(), 1e-6);
    }

    @Test
    void airborneBodyFliesOverItsJetsAndLandedOneStandsOnTheGround() {
        var flying = BoardFeatures.structure(building(7), mobile(EntityMovementMode.VTOL, 0), AT, new Hex(0));
        assertFeature(BoardFeatures.MOBILE_STRUCTURE, 3, 4, flying.get(0));
        assertFeature(BoardFeatures.MOBILE_JETS, 1, 3, flying.get(1));
        var landed = BoardFeatures.structure(building(3), mobile(EntityMovementMode.VTOL, 0), AT, new Hex(0));
        assertEquals(1, landed.size());
        assertFeature(BoardFeatures.MOBILE_STRUCTURE, 3, 0, landed.getFirst());
    }

    @Test
    void vesselsHullStandsHalfUnderTheSurfaceOverTheBedWithNothingUnderIt() {
        // Three levels afloat: two under the surface (TO:AUE), so its roof stands one level up; the bed lies 4 down.
        var features = BoardFeatures.structure(building(1), mobile(EntityMovementMode.NAVAL, 0), AT, new Hex(0, "water:4", ""));
        assertEquals(1, features.size());
        assertFeature(BoardFeatures.MOBILE_STRUCTURE, 3, 2, features.getFirst());
    }

    @Test
    void otherBuildingsKeepTheirFeatures() {
        var features = building(3);
        assertSame(features, BoardFeatures.structure(features, null, AT, new Hex(0)));
    }
}
