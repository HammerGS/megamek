/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.badlogic.gdx.math.Vector3;
import megamek.common.Hex;
import megamek.common.ResolvedAttack;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.RailRoute;
import megamek.common.units.Entity;
import megamek.common.units.Targetable;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import megamek.common.units.UnitLocation;
import megamek.common.weapons.handlers.AreaEffectHelper.FuelAirStrength;
import org.junit.jupiter.api.Test;

class BoardScorchTest {
    static final Coords AT = new Coords(3, 3), FAR = new Coords(0, 0);
    /** Where the shells of the blast tests land, two rings clear of every edge of their board. */
    private static final Coords TARGET = new Coords(4, 4), SECOND_TARGET = new Coords(6, 5);

    @Test
    void authoredScorchClearsANeighbourAndErasingItRestoresTheCapturedProps() throws Exception {
        var board = board();
        var source = BoardScenes.scene(board);
        var at = AT.translated(2);
        board.getHex(at).setAppearance(Map.of("scorch", new HexAppearance("scorch/charred", null, null, null)));
        var marked = BoardScenes.replace(source, BoardScenes.scene(board).tile(at));
        var dressing = new GpuGroundDamage.Dressing();
        var cleared = dressing.apply(marked, null);
        assertTrue(cleared.tile(AT).features().isEmpty());
        assertTrue(cleared.tile(AT).footing().objects().isEmpty());
        assertSame(source.tile(FAR), cleared.tile(FAR));
        assertSame(cleared.tiles(), dressing.apply(marked, null).tiles());
        assertSame(source, dressing.apply(source, null));
    }

    @Test
    void aLargeScorchUpdatesBothDirectoryPagesOnlyOnce() {
        var damage = new GpuGroundDamage();
        try {
            damage.update(BoardScenes.sandScene(100, 0, Map.of(), Map.of(), false), 256);
            damage.write(false, (layer, bytes) -> { });
            // Centre the blast on the first cell of the second page. The row above it is on the first.
            int page = GpuGroundDamage.TILE_SIZE * GpuGroundDamage.TILE_SIZE;
            int columns = damage.tileColumns();
            float cell = damage.tileWorldSize();
            var centre = new Vector3((page % columns + .5f) * cell, -(page / columns + .5f) * cell, 0);
            var blast = new GpuGroundDamage.Scorch(centre, 4 * cell, 1.5f * cell);
            damage.scorch(blast);
            assertEquals(2, damage.dirtyLayers());
            damage.write(false, (layer, bytes) -> {
                int index = layer == 0 ? page - columns : 0;
                assertEquals(0x0000FF00, bytes.getInt(index * 4));
            });
            damage.scorch(blast);
            assertEquals(0, damage.dirtyLayers());
        } finally {
            damage.dispose();
        }
    }

    @Test
    void aLaterScorchReusesClearedTilesAndRetainsTheirFootingUntilBoardReset() throws Exception {
        var source = BoardScenes.scene(board());
        var dressing = new GpuGroundDamage.Dressing();
        var damage = new GpuGroundDamage();
        try {
            damage.update(source, 256);
            assertSame(source, dressing.apply(source, damage));
            var blast = new GpuGroundDamage.Scorch(BoardGeometry.center(AT, 0), BoardGeometry.width() * .7f, 0);
            damage.scorch(blast);
            var first = dressing.apply(source, damage);
            assertTrue(first.tile(AT).features().isEmpty());
            assertSame(source.tile(AT).footing(), first.tile(AT).footing());
            assertSame(source.tile(FAR), first.tile(FAR));
            damage.scorch(blast);
            assertSame(first.tiles(), dressing.apply(source, damage).tiles());
            var forecast = dressing.forecast();
            damage.scorch(new GpuGroundDamage.Scorch(BoardGeometry.center(FAR, 0), BoardGeometry.width(), 0));
            var later = forecast.apply(source, damage);
            assertSame(first.tile(AT), later.tile(AT));
            assertTrue(later.tile(FAR).features().isEmpty());
            assertFalse(first.tile(FAR).features().isEmpty());
            assertEquals(later.tiles(), dressing.apply(source, damage).tiles());
        } finally {
            damage.dispose();
        }
        assertSame(source, dressing.apply(source, damage));
    }

    /**
     * A Long Tom's debris lands in its 18 ring hexes over a third of a second and its marks are painted a few a frame.
     * Every change of the presented tiles is a terrain the board must rebuild and install with the playback held, so
     * the whole blast area clears in one, with the shell's crater. Water takes no mark and keeps its dressing.
     */
    @Test
    void aShellClearsItsBlastAreaInOneTerrainChange() {
        var lake = new Coords(4, 2);
        var source = BoardScenes.scene(
              at -> BoardScenes.tile(at, BoardScene.Surface.GRASS, 0, at.equals(lake) ? 1 : -1, 0));
        var attack = longTom(source, TARGET, false);
        var ground = levelGround();
        var damage = new GpuGroundDamage();
        var dressing = new GpuGroundDamage.Dressing();
        var blasts = new GpuArtilleryBlast();
        try {
            damage.update(source, 256);
            var shown = dressing.apply(source, damage).tiles();
            int changes = 0;
            blasts.detonate(BoardGeometry.center(TARGET, 0), attack.event.result().shot(), attack, 5);
            damage.impact(source, crater(attack, TARGET), at -> ground);
            for (int frame = 0; frame < 120; frame++) {
                damage.paint();
                var next = dressing.apply(source, damage).tiles();
                if (next != shown) { changes++; }
                shown = next;
                blasts.advance(1 / 60f);
                blasts.groundMarks(mark -> damage.impact(source, mark, at -> ground));
            }
            assertFalse(damage.pending());
            assertEquals(18, damage.marks(), "The crater and a mark in each of the 17 ring hexes of land are painted");
            assertEquals(1, changes);
            var cleared = BoardScenes.scene(at -> at.distance(TARGET) <= 2 && !at.equals(lake)
                  ? source.tile(at).withoutGroundCover(false) : source.tile(at));
            assertEquals(cleared.tiles(), shown, "The target hex and the land of its two rings, and no other hex");
        } finally {
            damage.dispose();
        }
    }

    /**
     * The terrain without the dressing that shells landing together clear is prepared while they fly, and nothing of
     * it shows: not even as the first of them marks its crater. It shows once the last of them has landed, tile for
     * tile as prepared, so the board installs it once instead of holding the playback to build it for each shell.
     */
    @Test
    void shellsThatLandTogetherClearATerrainPreparedDuringTheirFlight() {
        var source = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Surface.GRASS, 0, -1, 0));
        var first = longTom(source, TARGET, true);
        var second = longTom(source, SECOND_TARGET, true);
        second.delay = first.terrainSeconds() + .05f - second.contactSeconds;
        var flying = List.of(first, second);
        var damage = new GpuGroundDamage();
        var dressing = new GpuGroundDamage.Dressing();
        try {
            damage.update(source, 256);
            assertSame(source.tiles(), dressing.apply(source, damage).tiles());
            damage.await(source, List.of(longTom(source, TARGET, false)), FuelAirStrength.FULL);
            assertTrue(damage.incoming().isEmpty(), "A round the server did not place has no blast area to prepare");

            damage.await(source, flying, FuelAirStrength.FULL);
            assertEquals(source.tiles().stream().filter(tile -> tile.coords().distance(TARGET) <= 2
                  || tile.coords().distance(SECOND_TARGET) <= 2).count(), damage.incoming().size());
            var forecast = dressing.forecast();
            var prepared = forecast.apply(source, damage, damage.incoming()).tiles();
            assertTrue(prepared.get(source.tiles().indexOf(source.tile(SECOND_TARGET))).barren());
            damage.await(source, flying, FuelAirStrength.FULL);
            assertSame(prepared, forecast.apply(source, damage, damage.incoming()).tiles(), "The same on every frame");

            first.seconds = first.contactSeconds;
            second.seconds = first.seconds + first.delay - second.delay;
            damage.impact(source, crater(first, TARGET), at -> levelGround());
            damage.await(source, flying, FuelAirStrength.FULL);
            assertFalse(forecast.released(damage));
            assertSame(source.tiles(), dressing.apply(source, damage).tiles(), "The first crater clears nothing");

            second.seconds = second.contactSeconds;
            damage.await(source, flying, FuelAirStrength.FULL);
            assertTrue(forecast.released(damage));
            assertSame(prepared, forecast.apply(source, damage).tiles());
            damage.impact(source, crater(second, SECOND_TARGET), at -> levelGround());
            assertSame(prepared, forecast.apply(source, damage).tiles(), "Their marks clear nothing more");
            assertTrue(damage.incoming().isEmpty());
        } finally {
            damage.dispose();
        }
    }

    /**
     * A volley's shell that lands well before its last clears its blast area as it lands, on the terrain shown then.
     * The last one clears its own with the terrain the volley changes, as one that thins the woods it lands in: both
     * show together as that change is due.
     */
    @Test
    void aShellClearsAsItLandsAndTheLastWithTheTerrainItsVolleyChanges() {
        var source = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Surface.GRASS, 0, -1, 0));
        var changed = BoardScenes.replace(source, BoardScenes.tile(SECOND_TARGET, BoardScene.Surface.DIRT, 0, -1, 0));
        var first = longTom(source, TARGET, true);
        var second = longTom(source, SECOND_TARGET, true);
        second.delay = first.terrainSeconds() + 1 - second.contactSeconds;
        var flying = List.of(first, second);
        var damage = new GpuGroundDamage();
        var dressing = new GpuGroundDamage.Dressing();
        try {
            damage.update(source, 256);
            dressing.apply(source, damage);
            damage.await(changed, flying, FuelAirStrength.FULL);
            assertEquals(19, damage.incoming().size());
            assertFalse(damage.incomingLast(), "The volley changes its terrain later");
            var forecast = dressing.forecast();
            var prepared = forecast.apply(source, damage, damage.incoming()).tiles();

            first.seconds = first.contactSeconds;
            damage.await(changed, flying, FuelAirStrength.FULL);
            assertTrue(forecast.captured(source) && forecast.released(damage));
            assertSame(prepared, forecast.apply(source, damage).tiles());
            assertTrue(damage.incomingLast());
            var last = forecast.forecast();
            var both = last.apply(changed, damage, damage.incoming()).tiles();
            assertFalse(last.released(damage));

            second.seconds = second.contactSeconds;
            damage.await(changed, List.of(), FuelAirStrength.FULL);
            assertTrue(last.captured(changed) && last.released(damage));
            assertSame(both, last.apply(changed, damage).tiles());
            assertTrue(both.get(changed.tiles().indexOf(changed.tile(SECOND_TARGET))).barren());
        } finally {
            damage.dispose();
        }
    }

    /** A shell the queue drops in flight, as when its unit's sighting is lost, never lands: it clears nothing. */
    @Test
    void aShellDroppedInFlightClearsNothing() {
        var source = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Surface.GRASS, 0, -1, 0));
        var attack = longTom(source, TARGET, true);
        var damage = new GpuGroundDamage();
        var dressing = new GpuGroundDamage.Dressing();
        try {
            damage.update(source, 256);
            damage.await(source, List.of(attack), FuelAirStrength.FULL);
            assertFalse(damage.incoming().isEmpty());
            attack.seconds = attack.contactSeconds / 2;
            damage.await(source, List.of(), FuelAirStrength.FULL);
            assertTrue(damage.incoming().isEmpty());
            assertSame(source.tiles(), dressing.apply(source, damage).tiles());
        } finally {
            damage.dispose();
        }
    }

    /** Level ground under the whole board. */
    private static BoardTacticalGeometry.Surface levelGround() {
        float reach = BoardGeometry.height() * 40;
        var ground = List.of(new BoardSurface.Face(new Vector3(-reach, -reach, 0), new Vector3(reach, -reach, 0),
              new Vector3(0, reach, 0), BoardSurface.Finish.TOP));
        return new BoardTacticalGeometry.Surface(ground, List.of(), ground, List.of(), List.of(), List.of());
    }

    /** A Long Tom shell onto {@code target}, {@code placed} there by the server or only aimed at it. */
    private static UnitAttack longTom(BoardScene scene, Coords target, boolean placed) {
        var landing = new UnitLocation(Entity.NONE, target, 0, 0, 0);
        var profile = new ResolvedAttack.Shot("", Set.of("M_STANDARD"), true, false, 1, 0, true, null, null,
              placed ? landing : null, true, 25, false, false, false, null, 25);
        var gun = new BoardScene.Unit(1, -1, "Gun", new BoardScene.Waypoint(FAR, 0, 0), null, false, null, 2, false);
        var event = new ResolvedAttack(UUID.randomUUID(), ResolvedAttack.Kind.SHOT, new UnitLocation(1, FAR, 0, 0, 0),
              landing, Targetable.TYPE_HEX_ARTILLERY, 0, "ISLongTom", 4, true, null, profile);
        var attack = new UnitAttack(new BoardScene.Combat(event, gun, null, new BoardScene.Waypoint(target, 0, 0)));
        attack.landscape = ray -> {
            float distance = ray.direction.z >= 0 ? -1 : -ray.origin.z / ray.direction.z;
            var tile = distance < 0 ? null : BoardGeometry.tile(scene, ray.origin.x + ray.direction.x * distance,
                  ray.origin.y + ray.direction.y * distance);
            return tile == null ? null : new BoardGeometry.Hit(tile.coords(), distance * distance);
        };
        return attack;
    }

    /** The shell's own crater, where it landed. */
    private static GpuGroundDamage.Impact crater(UnitAttack attack, Coords target) {
        var point = BoardGeometry.center(target, 0);
        return new GpuGroundDamage.Impact(attack, "crater", point.cpy().add(0, 0, 100), point, "bullet",
              attack.event.result().shot());
    }

    @Test
    void anInterruptedTileUploadCanRetryTheSameRgbaSamples() throws Exception {
        var damage = new GpuGroundDamage();
        try {
            damage.update(BoardScenes.scene(board()), 256);
            damage.write(false, (layer, bytes) -> assertEquals(0, bytes.getInt(0)));
            var tile = damage.surfaceTile();
            GpuGroundDamage.blend(tile, 2, 1, 0x80402010, 1);
            damage.changed(tile);
            int offset = (GpuGroundDamage.TILE_SIZE + 2) * 4;
            assertThrows(IllegalStateException.class, () -> damage.write(false, (layer, bytes) -> {
                assertTrue(bytes.isReadOnly());
                assertEquals(tile.layer(), layer);
                assertEquals(0x80402010, bytes.position(offset).getInt());
                throw new IllegalStateException("Transfer interrupted");
            }));
            assertEquals(1, damage.dirtyLayers());
            damage.write(false, (layer, bytes) -> {
                assertEquals(0, bytes.position());
                assertEquals(0x80402010, bytes.getInt(offset));
            });
            assertEquals(0, damage.dirtyLayers());
        } finally {
            damage.dispose();
        }
    }

    @Test
    void scorchRemovesTrafficLightsAndEveryProjectionOfAllDecalKinds() throws Exception {
        var source = BoardScenes.scene(board());
        var tile = source.tile(AT);
        assertTrue(tile.features().stream().anyMatch(f -> f.asset().equals("scenery/road/traffic-signal-gantry")));
        var before = BoardDecals.index(source);
        assertTrue(before.values().stream().filter(stamps -> stamps.stream().anyMatch(s -> s.owner().equals(AT))).count() > 1,
              "The parking decal must spill beyond its owning hex");
        var burned = tile.withoutGroundCover(false);
        assertTrue(burned.features().isEmpty(), "Traffic controls, placed props, decals and scatter all go");
        var shown = BoardScenes.replace(source, burned);
        var after = BoardDecals.update(source, shown, before);
        assertEquals(BoardDecals.index(shown), after, "Incremental decal removal matches a fresh load");
        assertTrue(after.values().stream().flatMap(List::stream).noneMatch(s -> s.owner().equals(AT)));
        assertTrue(after.values().stream().flatMap(List::stream).anyMatch(s -> s.owner().equals(FAR)));
        assertSame(source.tile(FAR), shown.tile(FAR));
        assertFalse(tile.features().isEmpty(), "The captured game scene stays immutable");
        assertSame(burned, burned.withoutGroundCover(false));
    }

    @Test
    void scorchKeepsSurvivingGameTerrainAndStructures() {
        var kept = new ArrayList<BoardScene.Feature>();
        for (var kind : List.of(BoardScene.FeatureKind.TREE, BoardScene.FeatureKind.BUILDING,
              BoardScene.FeatureKind.INDUSTRIAL, BoardScene.FeatureKind.FUEL_TANK, BoardScene.FeatureKind.LIMB,
              BoardScene.FeatureKind.BOULDER, BoardScene.FeatureKind.ROUGH, BoardScene.FeatureKind.SCENERY,
              BoardScene.FeatureKind.METAL, BoardScene.FeatureKind.SHAFT)) {
            kept.add(new BoardScene.Feature(kind.name(), 0, 0, 0, 1, 1, 0, kind));
        }
        kept.add(new BoardScene.Feature("bridge", 0, 0, 0, 1, 1, 2));
        for (var kind : RailRoute.Kind.values()) {
            var route = object(kind.name(), "prop", kind.asset, 1);
            kept.add(new BoardScene.Feature(route.asset(), 0, 0, 0, 1, 1, 0, BoardScene.FeatureKind.PROP, 0, false, route));
        }
        var building = object("building", "prop", "building", 1);
        kept.add(new BoardScene.Feature(building.asset(), 0, 0, 0, 1, 2, 0,
              BoardScene.FeatureKind.BUILDING, 0, false, building));
        var features = new ArrayList<>(kept);
        features.add(new BoardScene.Feature("scatter-rock", 0, 0, 0, 1, 1, 0, BoardScene.FeatureKind.SCATTER));
        features.add(new BoardScene.Feature("scenery/road/traffic-signal", 0, 0, 0, 1, 1, 0));
        var pixels = new BoardScene.Pixels(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB));
        var tile = BoardScenes.newTile(AT, 0, -1, false, 27, BoardScene.Surface.GRASS,
              features, List.of(), BoardLiquid.NONE, pixels, BoardRoad.Kind.PAVED, BoardFireSmoke.NONE,
              BoardScene.Biome.NONE, false, false, 0, false, BoardSurfaceBlend.solid(BoardScene.Surface.GRASS),
              false, pixels);
        var burned = tile.withoutGroundCover(false);
        assertEquals(kept, burned.features());
        assertSame(pixels, burned.tileset());
        assertSame(pixels, burned.tilesetScenery(), "Classic terrain sprites such as rubble still represent game terrain");
        assertEquals(tile.roadExits(), burned.roadExits());
        assertTrue(burned.barren());
    }

    static Board board() {
        Board board = Board.createEmptyBoard(7, 7);
        board.setNativeFormat(true);
        Hex junction = board.getHex(AT);
        junction.addTerrain(new Terrain(Terrains.ROAD, 1, true, 27));
        junction.setAppearance(Map.of("road", HexAppearance.withTrafficControl(null, HexAppearance.TrafficControl.GANTRY)));
        for (int direction : new int[] { 0, 1, 3, 4 }) {
            board.getHex(AT.translated(direction)).addTerrain(new Terrain(Terrains.ROAD, 1, true, 1 << (direction + 3) % 6));
        }
        for (Coords at : List.of(AT, FAR)) {
            board.getHex(at).setDecorations(List.of(
                  object("parking-" + at, "decal", "decal/car-park/straight-4", 3),
                  object("emblem-" + at, "decal", "decal/emblems/capellan-confederation", 1),
                  object("damage-" + at, "decal", "decal/damage/cleared-rubble-gravel", 1),
                  object("barrier-" + at, "prop", "scenery/vehicles/parking-barrier", 1)));
        }
        return board;
    }

    private static BoardDecoration object(String id, String kind, String asset, double scale) {
        return new BoardDecoration(id, kind, asset, null, 0, 0, 0, false, scale,
              BoardDecoration.Placement.ground(), 0, false);
    }
}
