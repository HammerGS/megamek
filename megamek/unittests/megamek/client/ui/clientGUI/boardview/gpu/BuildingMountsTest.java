/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.CubeCoords;
import megamek.common.board.HexAppearance;
import megamek.common.board.TilesetScenery;
import megamek.common.enums.BuildingType;
import megamek.common.equipment.WeaponMounted;
import megamek.common.units.BuildingEntity;
import megamek.common.units.IBuilding;
import megamek.common.weapons.lasers.innerSphere.medium.ISLaserMedium;
import megamek.server.totalWarfare.TWGameManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class BuildingMountsTest {
    private static final String CASTLE = "buildings/standard/building-castle-brian";
    private static final String MOBILE = BoardFeatures.MOBILE_STRUCTURE;

    @BeforeAll
    static void natives() { GdxNativesLoader.load(); }

    @Test
    void deployedCastleUsesItsArmouredKitWithoutAWeightOverride() {
        var hex = new Hex(0, "building:4:6;bldg_class:4;bldg_elev:2;bldg_cf:100", "");
        assertEquals(CASTLE, TilesetScenery.genericBuilding(hex));
    }

    @Test
    void singleHexBunkerSharesItsHexWithoutItsGunsMovingOrGrowing() throws Exception {
        var board = Board.createEmptyBoard(10, 10);
        try (var fixture = GpuBoardFixture.create(board)) {
            var at = fixture.entity.getPosition();
            var fort = new BuildingEntity(BuildingType.HARDENED, IBuilding.CASTLE_BRIAN);
            fort.configureConstruction(BuildingType.HARDENED, IBuilding.CASTLE_BRIAN, 3, 100, 0, List.of(CubeCoords.ZERO));
            fort.getDesign().setBaseLevel(-1);
            fort.setId(2);
            fort.setOwner(fixture.player);
            fort.setPosition(at);
            fort.setFacing(0);
            fort.setDeployed(true);
            var wall = new WeaponMounted(fort, new ISLaserMedium());
            fort.addEquipment(wall, fort.getLocationsAt(at).get(1), false);
            wall.setFacing(0);
            var turret = new WeaponMounted(fort, new ISLaserMedium());
            fort.addEquipment(turret, fort.getLocationsAt(at).getLast(), false);
            turret.setMekTurretMounted(true);
            SwingUtilities.invokeAndWait(() -> {
                fixture.game.addEntity(fort, false);
                fort.updateBuildingEntityHexes(0, mock(TWGameManager.class));
                board.setHex(at, board.getHex(at));
                fixture.source.refresh();
            });
            var scene = fixture.source.takeFrame().scene();
            var unit = scene.units().stream().filter(u -> u.id() == fort.getId()).findFirst().orElseThrow();
            assertEquals(-1, unit.part());
            assertEquals(2, unit.location().elevation(), .001f, "One of the bunker’s three levels is underground");
            assertEquals(1, UnitScreenScale.growth(unit, 2));
            assertTrue(UnitPlacement.stackOffsets(scene, ignored -> false).isEmpty());
            var hull = unit.model().state().structure().building().hull();
            assertEquals(2, hull.height());
            assertEquals(GeneratedKit.turretDeck(CASTLE), hull.asset());
            assertEquals(hull.asset(), KitDoors.building(scene.tile(at)).asset());
            var models = GpuUnitModels.cpu();
            try {
                var model = models.get(unit.model(), unit.id());
                var pose = new GpuUnitInstance(model).pose();
                model.place(pose, Vector3.Z, Vector3.Zero, 0, unit);
                pose.calculateTransforms();
                var frame = pose.joint("wall-0-1-0").world(new Matrix4()).getTranslation(new Vector3());
                assertEquals(-1.5f * BoardGeometry.level(), frame.z, .001f);
                assertEquals(0, frame.x, .001f);
                assertTrue(frame.y > 25 * BoardGeometry.hexScale() && frame.y < BoardGeometry.height() / 2, frame.toString());
                assertNotNull(pose.joint("roof"));
            } finally {
                models.dispose();
            }
        }
    }

    private static int[] neighbours(int mask) {
        int[] reach = new int[6];
        for (int d = 0; d < 6; d++) { if ((mask & 1 << d) != 0) { reach[d] = 2; } }
        return reach;
    }

    private static BuildingMounts mounts(String asset, int facing, float rotation, float scale, int[] reach, boolean stepped) {
        var hull = new BuildingMounts.Hull(asset, scale, rotation, facing, 2, 7, Arrays.stream(reach).boxed().toList(), stepped);
        return new BuildingMounts(new UnitModelState.Building(2, Map.of(0, new UnitModelState.Wall(0, 0)), false, hull));
    }

    @Test
    void roofTurretMovesTowardWhereItsHullLeavesRoom() {
        for (var asset : new String[] { CASTLE, MOBILE }) {
            for (int mask : new int[] { 0, 63 }) {
                assertArrayEquals(new float[2], mounts(asset, 0, 0, 1, neighbours(mask), false).roofSpot(), .001f);
            }
            // Joined only to the south-east and south, like an outside hex of a seven-hex structure.
            var outer = mounts(asset, 0, 0, 1, neighbours(12), false).roofSpot();
            assertTrue(outer[0] > 2 && outer[1] < -2, asset + " " + Arrays.toString(outer));
        }
    }

    @Test
    void everyExposedSideOfEveryFootprintHoldsItsCasematesAgainstTheSkin() {
        for (var asset : new String[] { CASTLE, TilesetScenery.footprint(CASTLE, HexAppearance.Footprint.SQUARE), MOBILE }) {
            for (int mask = 0; mask < 64; mask++) {
                checkWalls(asset, mask % 6, 0, 1, neighbours(mask), false, 0, 3);
            }
        }
    }

    @Test
    void cornersOfATriangularBunkerCarryCrowdedRowsInAllFacings() {
        for (int facing = 0; facing < 6; facing++) {
            checkWalls(CASTLE, facing, 0, 1, neighbours(6), false, 1, 5);
        }
    }

    @Test
    void rotationFootprintScaleAndUnequalHeightsChangeTheAvailableWalls() {
        checkWalls(CASTLE, 2, 17, .8f, neighbours(0), false, 1, 2);
        checkWalls(CASTLE + "@exoskeleton", 2, 0, 1, neighbours(8), false, 1, 1);
        for (boolean stepped : new boolean[] { false, true }) {
            checkWalls(CASTLE, 0, 0, 1, new int[] { 1, 0, 0, 0, 0, 0 }, stepped, 1, 3);
            checkWalls(CASTLE, 3, 0, 1, new int[] { 1, 2, 0, 0, 0, 0 }, stepped, 1, 2);
            checkWalls(MOBILE, 5, 0, 1, new int[] { 0, 1, 0, 2, 0, 0 }, stepped, 1, 2);
        }
    }

    /** Transform the mount back to the board and measure the gap to the rendered model from outside each shield. */
    private static void checkWalls(String asset, int facing, float rotation, float scale, int[] reach, boolean stepped,
          int floor, int count) {
        var mounts = mounts(asset, facing, rotation, scale, reach, stepped);
        var kit = GpuBuilding.kit(asset, scale);
        var triangles = new ArrayList<Vector3>();
        for (var piece : ConnectedKit.placements(kit, 0, 2, reach, 0, 7, stepped)) {
            if (piece.level() == floor && !piece.role().startsWith("roof")) {
                triangles.addAll(ConnectedKit.triangles(kit, 0, piece));
            }
        }
        triangles.forEach(p -> p.rotate(Vector3.Z, rotation));
        for (int d = 0; d < 6; d++) {
            if (reach[d] > floor) { continue; }
            var wall = new UnitModelState.Wall(Math.floorMod(d - facing, 6), floor);
            var seats = mounts.seats(wall, count);
            assertEquals(count, seats.size());
            assertEquals(count, seats.stream().distinct().count());
            for (var seat : seats) {
                String where = asset + " " + Arrays.toString(reach) + " side " + d + " " + seat;
                assertTrue(seat.width() > 0, where);
                var normal = new Vector3(Vector3.Y).rotate(Vector3.Z, -seat.angle() - 60 * facing);
                assertTrue(normal.dot(new Vector3(Vector3.Y).rotate(Vector3.Z, -60 * d)) > 0, where);
                var at = new Vector3(seat.x(), seat.y(), (floor + .5f) * GpuBuilding.LEVEL_HEIGHT)
                      .rotate(Vector3.Z, -60 * facing);
                // A frame can touch just one side of a recessed window. Check a small patch at its centre.
                var ray = new Ray(at.mulAdd(normal, 2), normal.scl(-1));
                float nearest = BoardGeometry.meshDistance(ray, triangles);
                for (float delta : new float[] { -.025f, .025f }) {
                    ray.origin.set(at).add(normal.y * delta, -normal.x * delta, delta);
                    nearest = Math.min(nearest, BoardGeometry.meshDistance(ray, triangles));
                }
                assertEquals(2, nearest, .1f, where);
            }
        }
    }
}
